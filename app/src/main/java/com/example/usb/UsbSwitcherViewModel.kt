package com.example.usb

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.update.GitHubRepoConfig
import com.example.update.GitHubUpdateOutcome
import com.example.update.UpdateUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UsbSwitcherViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.example.usb.ACTION_USB_PERMISSION"
    }

    private val appContext: Context = application.applicationContext
    private val usbManager: UsbManager? =
        appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val logIdGen = AtomicLong(0L)
    private val timeFormatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var pendingActionAfterPermission: (() -> Unit)? = null
    private var reenumerationTimeoutJob: Job? = null

    private val _uiState = MutableStateFlow(
        UsbSwitcherUiState(
            isUsbHostSupported = appContext.packageManager.hasSystemFeature(
                PackageManager.FEATURE_USB_HOST,
            ),
            customHexInput = ScsiBotProtocol.DEFAULT_PRESETS.first().hexPayload,
            secondaryHexInput = ScsiBotProtocol.DEFAULT_PRESETS.first().secondaryHexPayload,
            updateState = UpdateUiState(
                autoCheckEnabled = GitHubRepoConfig.isAutoCheckEnabled(appContext),
            ),
        ),
    )
    val uiState: StateFlow<UsbSwitcherUiState> = _uiState.asStateFlow()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val device = IntentCompat.getParcelableExtra(
                intent,
                UsbManager.EXTRA_DEVICE,
                UsbDevice::class.java,
            )

            when (action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val devLabel = device?.let { formatVidPid(it.vendorId, it.productId) } ?: "unknown"
                    if (granted) {
                        appendLog(
                            LogLevel.SUCCESS,
                            "USB permission GRANTED for $devLabel",
                            device?.deviceName,
                        )
                        refreshDevices(silent = true)
                        val pending = pendingActionAfterPermission
                        pendingActionAfterPermission = null
                        if (pending != null) {
                            pending.invoke()
                        } else {
                            _uiState.update { it.copy(phase = SwitchPhase.Idle) }
                        }
                    } else {
                        pendingActionAfterPermission = null
                        appendLog(
                            LogLevel.ERROR,
                            "USB permission DENIED for $devLabel",
                            "User declined the Android USB permission dialog.",
                        )
                        _uiState.update {
                            it.copy(
                                phase = SwitchPhase.Failed(
                                    message = "USB permission denied for $devLabel",
                                    detail = "Grant USB Host permission when prompted so the app can claim interface 0.",
                                ),
                            )
                        }
                    }
                }

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (device != null) {
                        val summary = device.toSummary(usbManager?.hasPermission(device) == true)
                        val ifaceInfo = summary.interfaces.joinToString("\n") { intf ->
                            "if${intf.id}: class/sub/proto = ${intf.tripleHex()}, endpoints=${intf.endpoints.size}"
                        }
                        appendLog(
                            if (summary.isWifiTarget) LogLevel.SUCCESS else LogLevel.INFO,
                            "USB ATTACHED: ${summary.vidPidHex()} (${summary.productName ?: "USB Device"})",
                            "path=${summary.deviceName}\n$ifaceInfo",
                        )
                        _uiState.update {
                            it.copy(
                                lastAttachedVidPid = summary.vidPidHex(),
                                mt7601uProbeResult = if (summary.isWifiTarget) null else it.mt7601uProbeResult,
                            )
                        }
                        refreshDevices(silent = true)

                        if (summary.isWifiTarget) {
                            reenumerationTimeoutJob?.cancel()
                            appendLog(
                                LogLevel.SUCCESS,
                                "MT7601U 148F:7601 attached! Ready for Step 2 (endpoint enumeration + ASIC/MAC register read).",
                                "Tap 'Read MT7601U Endpoints & Registers' to inspect Interface 0.",
                            )
                            _uiState.update {
                                it.copy(phase = SwitchPhase.SwitchedToWifi(summary))
                            }
                        } else if (summary.isMassStorageTarget && _uiState.value.phase !is SwitchPhase.Switching) {
                            _uiState.update { it.copy(phase = SwitchPhase.Idle) }
                        }
                    } else {
                        appendLog(LogLevel.INFO, "USB ATTACHED broadcast received (no EXTRA_DEVICE)")
                        refreshDevices(silent = true)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (device != null) {
                        val vidPid = formatVidPid(device.vendorId, device.productId)
                        appendLog(
                            LogLevel.WARN,
                            "USB DETACHED: $vidPid (${device.productName ?: "USB Device"})",
                            "path=${device.deviceName}",
                        )
                        val isWifiDetached = device.vendorId == UsbTargetConstants.TARGET_VID &&
                            device.productId == UsbTargetConstants.TARGET_WIFI_PID
                        _uiState.update {
                            it.copy(
                                lastDetachedVidPid = vidPid,
                                mt7601uProbeResult = if (isWifiDetached) null else it.mt7601uProbeResult,
                            )
                        }
                        refreshDevices(silent = true)

                        if (device.vendorId == UsbTargetConstants.TARGET_VID &&
                            device.productId == UsbTargetConstants.TARGET_MASS_STORAGE_PID
                        ) {
                            val currentPhase = _uiState.value.phase
                            if (currentPhase is SwitchPhase.Switching || currentPhase is SwitchPhase.AwaitingReenumeration) {
                                appendLog(
                                    LogLevel.STEP,
                                    "148F:2878 detached — waiting for re-enumeration as 148F:7601...",
                                )
                                startReenumerationWatcher()
                            } else if (currentPhase is SwitchPhase.Failed) {
                                appendLog(
                                    LogLevel.STEP,
                                    "148F:2878 detached right after command — checking for 148F:7601 re-enumeration...",
                                )
                                startReenumerationWatcher()
                            }
                        }
                    } else {
                        appendLog(LogLevel.WARN, "USB DETACHED broadcast received")
                        refreshDevices(silent = true)
                    }
                }
            }
        }
    }

    init {
        registerUsbReceiver()
        appendLog(
            LogLevel.INFO,
            "USB Switcher v${BuildConfig.VERSION_NAME} initialized (no root)",
            "Step 1: 148F:2878 -> 148F:7601 | Step 2: MT7601U 0xFF endpoints & ASIC/MAC register read",
        )
        if (!_uiState.value.isUsbHostSupported) {
            appendLog(
                LogLevel.WARN,
                "FEATURE_USB_HOST is not advertised by PackageManager",
                "USB Host calls will still be attempted if UsbManager is available.",
            )
        }
        refreshDevices(silent = false)

        if (_uiState.value.updateState.autoCheckEnabled) {
            checkForAppUpdates(manual = false)
        }
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            appContext,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    fun onUsbIntentReceived(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val device = IntentCompat.getParcelableExtra(
                intent,
                UsbManager.EXTRA_DEVICE,
                UsbDevice::class.java,
            )
            if (device != null) {
                appendLog(
                    LogLevel.INFO,
                    "Activity received USB_DEVICE_ATTACHED: ${formatVidPid(device.vendorId, device.productId)}",
                    device.deviceName,
                )
            }
            refreshDevices(silent = false)
        }
    }

    fun refreshDevices(silent: Boolean = false) {
        val manager = usbManager
        if (manager == null) {
            appendLog(LogLevel.ERROR, "UsbManager system service unavailable")
            return
        }

        val devices = manager.deviceList.values
            .sortedBy { it.deviceName }
            .map { dev -> dev.toSummary(manager.hasPermission(dev)) }

        val massStorageTarget = devices.firstOrNull { it.isMassStorageTarget }
        val wifiTarget = devices.firstOrNull { it.isWifiTarget }

        _uiState.update { current ->
            val updatedPhase = when {
                wifiTarget != null && current.phase is SwitchPhase.Mt7601uInspected -> current.phase
                wifiTarget != null && current.phase is SwitchPhase.InspectingMt7601u -> current.phase
                wifiTarget != null -> SwitchPhase.SwitchedToWifi(wifiTarget)
                (current.phase is SwitchPhase.SwitchedToWifi ||
                    current.phase is SwitchPhase.Mt7601uInspected) && wifiTarget == null -> SwitchPhase.Idle
                else -> current.phase
            }
            current.copy(
                connectedDevices = devices,
                targetMassStorageDevice = massStorageTarget,
                targetWifiDevice = wifiTarget,
                mt7601uProbeResult = if (wifiTarget == null) null else current.mt7601uProbeResult,
                phase = updatedPhase,
            )
        }

        if (!silent) {
            if (devices.isEmpty()) {
                appendLog(
                    LogLevel.INFO,
                    "USB scan: 0 devices connected",
                    "Plug in 148F:2878 or 148F:7601 via USB OTG.",
                )
            } else {
                val summaryLines = devices.joinToString("\n") { d ->
                    "• ${d.vidPidHex()} (${d.productName ?: "Unknown"}) perm=${d.hasPermission} path=${d.deviceName}"
                }
                appendLog(
                    LogLevel.INFO,
                    "USB scan: ${devices.size} device(s) found",
                    summaryLines,
                )
            }
        }
    }

    // ==================== STEP 2: MT7601U (148F:7601) INSPECTION & REGISTER READ ====================

    fun inspectMt7601uAndReadRegisters() {
        val manager = usbManager
        if (manager == null) {
            failSwitch("UsbManager unavailable", null)
            return
        }

        appendLog(LogLevel.STEP, "Step 2.1: Detecting MT7601U device (148F:7601)...")
        val device = findTargetWifiUsbDevice()
        if (device == null) {
            failSwitch(
                message = "MT7601U (148F:7601) not found",
                detail = "Connected USB devices: ${manager.deviceList.size}. Switch 148F:2878 first or plug in 148F:7601.",
            )
            return
        }

        appendLog(
            LogLevel.INFO,
            "Detected 148F:7601 at ${device.deviceName}",
            "Product=${device.productName ?: "N/A"}, Manufacturer=${device.manufacturerName ?: "N/A"}, Interfaces=${device.interfaceCount}",
        )

        if (!manager.hasPermission(device)) {
            appendLog(LogLevel.STEP, "Step 2.1b: Requesting USB Host permission for 148F:7601...")
            requestDevicePermission(device) {
                inspectMt7601uAndReadRegisters()
            }
            return
        }

        appendLog(LogLevel.INFO, "USB permission granted for 148F:7601")
        executeMt7601uProbe(manager, device)
    }

    private fun executeMt7601uProbe(manager: UsbManager, device: UsbDevice) {
        val summary = device.toSummary(true)
        _uiState.update { it.copy(phase = SwitchPhase.InspectingMt7601u(summary)) }

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                var connection: UsbDeviceConnection? = null
                var claimedInterface: UsbInterface? = null

                try {
                    if (device.interfaceCount == 0) {
                        failSwitch("148F:7601 reports 0 USB interfaces", null)
                        return@withContext
                    }

                    val intf0 = device.getInterface(0)
                    val isVendorClass = intf0.interfaceClass == Mt7601uProtocol.VENDOR_INTERFACE_CLASS
                    appendLog(
                        if (isVendorClass) LogLevel.INFO else LogLevel.WARN,
                        "Interface 0: class=0x%02X sub=0x%02X proto=0x%02X (%s)".format(
                            intf0.interfaceClass,
                            intf0.interfaceSubclass,
                            intf0.interfaceProtocol,
                            if (isVendorClass) "Vendor-Specific 0xFF" else "Unexpected class",
                        ),
                        "Endpoint count = ${intf0.endpointCount} (expected ${Mt7601uProtocol.EXPECTED_ENDPOINT_COUNT})",
                    )

                    appendLog(LogLevel.STEP, "Step 2.2: Opening 148F:7601 and calling claimInterface(0, force=true)...")
                    connection = manager.openDevice(device)
                    if (connection == null) {
                        failSwitch(
                            message = "openDevice() returned null for 148F:7601",
                            detail = "Permission may have been revoked or device disconnected.",
                        )
                        return@withContext
                    }
                    appendLog(LogLevel.INFO, "openDevice() succeeded (fd=${connection.fileDescriptor})")

                    val claimed = connection.claimInterface(intf0, true)
                    if (!claimed) {
                        failSwitch(
                            message = "claimInterface(interface 0, force=true) returned false",
                            detail = "Could not claim vendor-specific interface 0.",
                        )
                        return@withContext
                    }
                    claimedInterface = intf0
                    appendLog(LogLevel.SUCCESS, "claimInterface(interface 0, force=true) -> true")

                    // List all endpoints on Interface 0
                    val endpoints = (0 until intf0.endpointCount).map { idx ->
                        val ep = intf0.getEndpoint(idx)
                        UsbEndpointSummary(
                            address = ep.address,
                            direction = ep.direction,
                            type = ep.type,
                            maxPacketSize = ep.maxPacketSize,
                        )
                    }

                    val endpointLines = endpoints.mapIndexed { idx, ep ->
                        "EP[$idx]: addr=${ep.addressHex()} · dir=${ep.directionLabel()} · type=${ep.typeLabel()} · maxPacket=${ep.maxPacketSize}B"
                    }.joinToString("\n")

                    appendLog(
                        if (endpoints.size == Mt7601uProtocol.EXPECTED_ENDPOINT_COUNT) LogLevel.SUCCESS else LogLevel.WARN,
                        "Interface 0 Endpoints (${endpoints.size} total):",
                        endpointLines.ifBlank { "No endpoints reported" },
                    )

                    // Step 2.3: Read MT_ASIC_VERSION (0x0000) and MT_MAC_CSR0 (0x1000)
                    // Reference: drivers/net/wireless/mediatek/mt7601u/usb.c (__mt7601u_rr & mt7601u_vendor_request)
                    appendLog(
                        LogLevel.STEP,
                        "Step 2.3: Reading MT7601U registers via vendor control request (mt7601u_rr)",
                        "bmRequestType=0xC0 (DIR_IN|VENDOR|DEVICE), bRequest=0x07 (MT_VEND_MULTI_READ), wValue=0x0000, len=4",
                    )

                    val asicRead = readMt7601uRegister(
                        connection = connection,
                        registerName = "MT_ASIC_VERSION",
                        offset = Mt7601uProtocol.MT_ASIC_VERSION,
                    )
                    val macRead = readMt7601uRegister(
                        connection = connection,
                        registerName = "MT_MAC_CSR0",
                        offset = Mt7601uProtocol.MT_MAC_CSR0,
                    )

                    val probeResult = Mt7601uProbeResult(
                        interfaceClass = intf0.interfaceClass,
                        interfaceSubclass = intf0.interfaceSubclass,
                        interfaceProtocol = intf0.interfaceProtocol,
                        endpoints = endpoints,
                        asicRead = asicRead,
                        macRead = macRead,
                    )

                    val updatedSummary = device.toSummary(true)
                    if (asicRead.error == null && macRead.error == null) {
                        val asicMatchNote = if (probeResult.isMt7601uAsicMatch) {
                            "Chip ID matches MT7601U (upper 16 bits == 0x7601)"
                        } else {
                            "Note: upper 16 bits != 0x7601 (got ${asicRead.valueHex()})"
                        }
                        appendLog(
                            LogLevel.SUCCESS,
                            "MT7601U register read complete — ASIC=${asicRead.valueHex()}, MAC=${macRead.valueHex()}",
                            "$asicMatchNote\nFirmware not loaded; no WiFi stack code executed.",
                        )
                        _uiState.update {
                            it.copy(
                                targetWifiDevice = updatedSummary,
                                mt7601uProbeResult = probeResult,
                                phase = SwitchPhase.Mt7601uInspected(updatedSummary, probeResult),
                            )
                        }
                    } else {
                        val errSummary = listOfNotNull(asicRead.error, macRead.error).joinToString(" | ")
                        _uiState.update {
                            it.copy(
                                targetWifiDevice = updatedSummary,
                                mt7601uProbeResult = probeResult,
                            )
                        }
                        failSwitch(
                            message = "Failed reading MT7601U registers",
                            detail = errSummary,
                        )
                    }
                } catch (e: Exception) {
                    failSwitch(
                        message = "MT7601U inspection exception: ${e.message ?: e::class.java.simpleName}",
                        detail = e.stackTraceToString().take(400),
                    )
                } finally {
                    if (connection != null && claimedInterface != null) {
                        val released = runCatching { connection.releaseInterface(claimedInterface) }.getOrNull()
                        appendLog(LogLevel.INFO, "releaseInterface(0) -> $released")
                    }
                    if (connection != null) {
                        runCatching { connection.close() }
                        appendLog(LogLevel.INFO, "UsbDeviceConnection closed")
                    }
                }
            }
        }
    }

    private fun readMt7601uRegister(
        connection: UsbDeviceConnection,
        registerName: String,
        offset: Int,
    ): Mt7601uRegisterRead {
        val buf = ByteArray(Mt7601uProtocol.MT_VEND_BUF_SIZE)
        appendLog(
            LogLevel.TX,
            "controlTransfer IN: $registerName (wIndex=0x%04X)".format(offset),
            "bmRequestType=0x%02X, bRequest=0x%02X (MT_VEND_MULTI_READ), wValue=0x0000, wIndex=0x%04X, len=%d".format(
                Mt7601uProtocol.BM_REQUEST_TYPE_VENDOR_IN,
                Mt7601uProtocol.MT_VEND_MULTI_READ,
                offset,
                Mt7601uProtocol.MT_VEND_BUF_SIZE,
            ),
        )

        var ret = -1
        for (attempt in 1..Mt7601uProtocol.MT_VEND_REQ_MAX_RETRY) {
            ret = connection.controlTransfer(
                Mt7601uProtocol.BM_REQUEST_TYPE_VENDOR_IN,
                Mt7601uProtocol.MT_VEND_MULTI_READ,
                0x0000,
                offset,
                buf,
                Mt7601uProtocol.MT_VEND_BUF_SIZE,
                Mt7601uProtocol.MT_VEND_REQ_TOUT_MS,
            )
            if (ret >= 0) break
            if (attempt < Mt7601uProtocol.MT_VEND_REQ_MAX_RETRY) {
                appendLog(
                    LogLevel.WARN,
                    "$registerName vendor request attempt $attempt failed (ret=$ret), retrying...",
                )
            }
        }

        if (ret < 0) {
            val err = "$registerName controlTransfer returned $ret after ${Mt7601uProtocol.MT_VEND_REQ_MAX_RETRY} tries"
            appendLog(LogLevel.ERROR, err)
            return Mt7601uRegisterRead(
                registerName = registerName,
                offset = offset,
                bytesReturned = ret,
                rawBytes = null,
                decodedValue = null,
                error = err,
            )
        }

        val rawSlice = buf.copyOfRange(0, ret.coerceAtMost(buf.size))
        if (ret != Mt7601uProtocol.MT_VEND_BUF_SIZE) {
            val err = "$registerName wrong read size: $ret bytes (expected 4), raw=${ScsiBotProtocol.formatHex(rawSlice)}"
            appendLog(LogLevel.ERROR, err)
            return Mt7601uRegisterRead(
                registerName = registerName,
                offset = offset,
                bytesReturned = ret,
                rawBytes = rawSlice,
                decodedValue = null,
                error = err,
            )
        }

        val value = Mt7601uProtocol.decodeLe32(rawSlice)
        val valueHex = Mt7601uProtocol.formatU32Hex(value)
        val rawHex = ScsiBotProtocol.formatHex(rawSlice)
        appendLog(
            LogLevel.RX,
            "$registerName (0x%04X) = $valueHex".format(offset),
            "Raw LE bytes ($ret B): $rawHex",
        )
        return Mt7601uRegisterRead(
            registerName = registerName,
            offset = offset,
            bytesReturned = ret,
            rawBytes = rawSlice,
            decodedValue = value,
        )
    }

    // ==================== STEP 1: MODE SWITCH (148F:2878 -> 148F:7601) ====================

    fun startStandardSwitch() {
        val standardCbw = ScsiBotProtocol.buildScsiStartStopCbw(
            tag = 0x00000001,
            immed = false,
            loEj = true,
            start = false,
        )
        runSwitchWithPayloads(
            label = "Standard SCSI Eject (START STOP UNIT, LoEj=1)",
            payloads = listOf(standardCbw),
        )
    }

    fun sendCustomMessage() {
        val state = _uiState.value
        val primaryParsed = ScsiBotProtocol.parseHexString(state.customHexInput)
        if (primaryParsed.isFailure) {
            val errMsg = primaryParsed.exceptionOrNull()?.message ?: "Invalid hex payload"
            appendLog(LogLevel.ERROR, "Invalid custom hex message", errMsg)
            _uiState.update {
                it.copy(phase = SwitchPhase.Failed("Invalid hex message", errMsg))
            }
            return
        }

        val payloads = mutableListOf(primaryParsed.getOrThrow())
        val secondaryRaw = state.secondaryHexInput?.trim().orEmpty()
        if (secondaryRaw.isNotEmpty()) {
            val secondaryParsed = ScsiBotProtocol.parseHexString(secondaryRaw)
            if (secondaryParsed.isFailure) {
                val errMsg = secondaryParsed.exceptionOrNull()?.message ?: "Invalid step-2 hex payload"
                appendLog(LogLevel.ERROR, "Invalid step-2 hex message", errMsg)
                _uiState.update {
                    it.copy(phase = SwitchPhase.Failed("Invalid step-2 hex message", errMsg))
                }
                return
            }
            payloads.add(secondaryParsed.getOrThrow())
        }

        runSwitchWithPayloads(
            label = "Custom / Alternate Message (${payloads.size} packet(s))",
            payloads = payloads,
        )
    }

    fun sendBotReset() {
        val manager = usbManager ?: return
        val device = findTargetMassStorageUsbDevice()
        if (device == null) {
            appendLog(LogLevel.ERROR, "Cannot send BOT Reset: 148F:2878 not attached")
            return
        }
        if (!manager.hasPermission(device)) {
            appendLog(LogLevel.STEP, "Requesting USB permission before BOT Reset...")
            requestDevicePermission(device) { sendBotReset() }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(phase = SwitchPhase.Switching) }
            withContext(Dispatchers.IO) {
                var connection: UsbDeviceConnection? = null
                var intf: UsbInterface? = null
                try {
                    if (device.interfaceCount == 0) {
                        failSwitch("Device has 0 USB interfaces", null)
                        return@withContext
                    }
                    intf = device.getInterface(0)
                    connection = manager.openDevice(device)
                    if (connection == null) {
                        failSwitch("openDevice() returned null", "Check USB permission or OTG connection.")
                        return@withContext
                    }
                    val claimed = connection.claimInterface(intf, true)
                    appendLog(LogLevel.STEP, "claimInterface(${intf.id}, force=true) -> $claimed")
                    if (!claimed) {
                        failSwitch("claimInterface(0, force=true) returned false", null)
                        return@withContext
                    }

                    appendLog(
                        LogLevel.TX,
                        "Sending BOT Mass Storage Reset (controlTransfer 0x21 / 0xFF, wIndex=${intf.id})",
                    )
                    val ret = connection.controlTransfer(
                        0x21,
                        0xFF,
                        0,
                        intf.id,
                        null,
                        0,
                        UsbTargetConstants.USB_BULK_TIMEOUT_MS,
                    )
                    if (ret < 0) {
                        failSwitch("BOT Reset controlTransfer failed (ret=$ret)", null)
                    } else {
                        appendLog(LogLevel.SUCCESS, "BOT Mass Storage Reset returned $ret")
                        _uiState.update { it.copy(phase = SwitchPhase.Idle) }
                    }
                } catch (e: Exception) {
                    failSwitch("BOT Reset exception: ${e.message}", e.stackTraceToString().take(400))
                } finally {
                    if (connection != null && intf != null) {
                        runCatching { connection.releaseInterface(intf) }
                    }
                    runCatching { connection?.close() }
                }
            }
        }
    }

    fun selectPreset(preset: SwitchMessagePreset) {
        _uiState.update {
            it.copy(
                selectedPresetId = preset.id,
                customHexInput = preset.hexPayload,
                secondaryHexInput = preset.secondaryHexPayload,
            )
        }
        appendLog(
            LogLevel.INFO,
            "Loaded preset: ${preset.name}",
            preset.description,
        )
    }

    fun updateCustomHexInput(value: String) {
        _uiState.update {
            it.copy(
                selectedPresetId = "custom",
                customHexInput = value,
            )
        }
    }

    fun updateSecondaryHexInput(value: String?) {
        _uiState.update {
            it.copy(
                selectedPresetId = "custom",
                secondaryHexInput = value?.ifBlank { null },
            )
        }
    }

    fun toggleAlternateComposer() {
        _uiState.update { it.copy(showAlternateComposer = !it.showAlternateComposer) }
    }

    // ==================== GITHUB AUTO-UPDATE ====================

    fun checkForAppUpdates(manual: Boolean = true) {
        if (_uiState.value.updateState.isChecking) return
        _uiState.update {
            it.copy(
                updateState = it.updateState.copy(
                    isChecking = true,
                    statusMessage = "Checking ${GitHubRepoConfig.OWNER}/${GitHubRepoConfig.REPO}...",
                ),
            )
        }

        viewModelScope.launch {
            when (val outcome = GitHubRepoConfig.checkLatestUpdate(appContext)) {
                is GitHubUpdateOutcome.Success -> {
                    val label = outcome.releaseTag ?: outcome.commitShaShort ?: "latest"
                    if (manual || outcome.updateAvailable) {
                        appendLog(
                            if (outcome.updateAvailable) LogLevel.SUCCESS else LogLevel.INFO,
                            if (outcome.updateAvailable) {
                                "App update found on GitHub ($label)"
                            } else {
                                "GitHub update check: up to date ($label)"
                            },
                            outcome.commitMessage,
                        )
                    }
                    _uiState.update {
                        it.copy(
                            updateState = it.updateState.copy(
                                isChecking = false,
                                updateAvailable = outcome.updateAvailable,
                                remoteIdentifier = outcome.remoteIdentifier,
                                releaseTag = outcome.releaseTag,
                                commitShaShort = outcome.commitShaShort,
                                commitMessage = outcome.commitMessage,
                                publishedAt = outcome.publishedAt,
                                downloadUrl = outcome.downloadUrl,
                                statusMessage = if (outcome.updateAvailable) {
                                    "New build available: $label"
                                } else {
                                    "Latest on GitHub: $label"
                                },
                            ),
                        )
                    }
                }

                is GitHubUpdateOutcome.Error -> {
                    if (manual) {
                        appendLog(LogLevel.WARN, "GitHub update check failed", outcome.message)
                    }
                    _uiState.update {
                        it.copy(
                            updateState = it.updateState.copy(
                                isChecking = false,
                                statusMessage = outcome.message,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun setAutoUpdateEnabled(enabled: Boolean) {
        GitHubRepoConfig.setAutoCheckEnabled(appContext, enabled)
        _uiState.update {
            it.copy(updateState = it.updateState.copy(autoCheckEnabled = enabled))
        }
        if (enabled) {
            checkForAppUpdates(manual = false)
        }
    }

    fun setUpdateDialogVisible(visible: Boolean) {
        _uiState.update {
            it.copy(updateState = it.updateState.copy(showUpdateDialog = visible))
        }
    }

    fun markUpdateDownloadOpened() {
        val remoteId = _uiState.value.updateState.remoteIdentifier ?: return
        GitHubRepoConfig.setSeenIdentifier(appContext, remoteId)
        _uiState.update {
            it.copy(updateState = it.updateState.copy(updateAvailable = false))
        }
        appendLog(
            LogLevel.INFO,
            "Opened GitHub APK download link",
            _uiState.value.updateState.downloadUrl,
        )
    }

    // ==================== LOGS & HELPERS ====================

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
        appendLog(LogLevel.INFO, "Log cleared")
    }

    fun buildPlainTextLogs(): String =
        _uiState.value.logs.joinToString("\n") { entry ->
            val head = "[${entry.timestamp}] [${entry.level.name}] ${entry.title}"
            if (entry.detail.isNullOrBlank()) head else "$head\n  ${entry.detail.replace("\n", "\n  ")}"
        }

    private fun runSwitchWithPayloads(label: String, payloads: List<ByteArray>) {
        val manager = usbManager
        if (manager == null) {
            failSwitch("UsbManager unavailable", null)
            return
        }

        appendLog(LogLevel.STEP, "Step 1: Searching for target device 148F:2878...")
        val device = findTargetMassStorageUsbDevice()
        if (device == null) {
            val wifi = findTargetWifiUsbDevice()
            if (wifi != null) {
                appendLog(
                    LogLevel.SUCCESS,
                    "148F:7601 is already attached!",
                    "Device is already in WiFi mode (${wifi.deviceName}). Use Step 2 to read MT7601U registers.",
                )
                _uiState.update {
                    it.copy(phase = SwitchPhase.SwitchedToWifi(wifi.toSummary(manager.hasPermission(wifi))))
                }
                return
            }
            failSwitch(
                message = "Target device 148F:2878 not found",
                detail = "Connected USB devices: ${manager.deviceList.size}. Attach 148F:2878 via OTG and tap Refresh.",
            )
            return
        }

        appendLog(
            LogLevel.INFO,
            "Found 148F:2878 at ${device.deviceName}",
            "Product=${device.productName ?: "N/A"}, Manufacturer=${device.manufacturerName ?: "N/A"}, Interfaces=${device.interfaceCount}",
        )

        if (!manager.hasPermission(device)) {
            appendLog(LogLevel.STEP, "Step 1b: Requesting USB Host permission for 148F:2878...")
            requestDevicePermission(device) {
                runSwitchWithPayloads(label, payloads)
            }
            return
        }

        appendLog(LogLevel.INFO, "USB permission already granted for 148F:2878")
        executeUsbTransferSequence(manager, device, label, payloads)
    }

    private fun requestDevicePermission(device: UsbDevice, onGranted: () -> Unit) {
        val manager = usbManager ?: return
        pendingActionAfterPermission = onGranted
        _uiState.update { it.copy(phase = SwitchPhase.RequestingPermission) }

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(appContext.packageName)
        }
        val pendingIntent = PendingIntent.getBroadcast(appContext, 0, intent, flags)
        manager.requestPermission(device, pendingIntent)
    }

    private fun executeUsbTransferSequence(
        manager: UsbManager,
        device: UsbDevice,
        label: String,
        payloads: List<ByteArray>,
    ) {
        reenumerationTimeoutJob?.cancel()
        _uiState.update { it.copy(phase = SwitchPhase.Switching) }

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                var connection: UsbDeviceConnection? = null
                var claimedInterface: UsbInterface? = null

                try {
                    if (device.interfaceCount == 0) {
                        failSwitch("Device reports 0 interfaces", null)
                        return@withContext
                    }

                    val intf0 = device.getInterface(0)
                    val classMatch = intf0.interfaceClass == UsbTargetConstants.MASS_STORAGE_CLASS &&
                        intf0.interfaceSubclass == UsbTargetConstants.MASS_STORAGE_SUBCLASS_SCSI &&
                        intf0.interfaceProtocol == UsbTargetConstants.MASS_STORAGE_PROTOCOL_BOT

                    appendLog(
                        if (classMatch) LogLevel.INFO else LogLevel.WARN,
                        "Interface 0: class=0x%02X sub=0x%02X proto=0x%02X (%s)".format(
                            intf0.interfaceClass,
                            intf0.interfaceSubclass,
                            intf0.interfaceProtocol,
                            if (classMatch) "Mass Storage BOT" else "Expected 08/06/50",
                        ),
                        "Endpoint count = ${intf0.endpointCount}",
                    )

                    val (epOut, epIn) = resolveEndpoints(intf0)
                    if (epOut == null || epIn == null) {
                        failSwitch(
                            message = "Required bulk endpoints missing on interface 0",
                            detail = "Found OUT=${epOut?.address?.let { "0x%02X".format(it) }}, IN=${epIn?.address?.let { "0x%02X".format(it) }}",
                        )
                        return@withContext
                    }

                    appendLog(LogLevel.STEP, "Step 2: Opening device and calling claimInterface(0, force=true)...")
                    connection = manager.openDevice(device)
                    if (connection == null) {
                        failSwitch(
                            message = "openDevice() returned null",
                            detail = "Permission may have been revoked or device disconnected.",
                        )
                        return@withContext
                    }
                    appendLog(LogLevel.INFO, "openDevice() succeeded (fd=${connection.fileDescriptor})")

                    val claimed = connection.claimInterface(intf0, true)
                    if (!claimed) {
                        failSwitch(
                            message = "claimInterface(interface 0, force=true) returned false",
                            detail = "Kernel usb-storage driver or another process could not be detached.",
                        )
                        return@withContext
                    }
                    claimedInterface = intf0
                    appendLog(LogLevel.SUCCESS, "claimInterface(interface 0, force=true) -> true")

                    appendLog(LogLevel.STEP, "Step 3: $label")

                    var allSucceeded = true
                    for ((index, payload) in payloads.withIndex()) {
                        val stepLabel = if (payloads.size > 1) "[${index + 1}/${payloads.size}] " else ""
                        val cbwDesc = ScsiBotProtocol.describeCbwIfValid(payload)
                        appendLog(
                            LogLevel.TX,
                            "${stepLabel}Bulk OUT ep 0x%02X (${payload.size} bytes)".format(epOut.address),
                            buildString {
                                if (cbwDesc != null) appendLine(cbwDesc)
                                append(ScsiBotProtocol.formatHex(payload))
                            },
                        )

                        val outResult = connection.bulkTransfer(
                            epOut,
                            payload,
                            payload.size,
                            UsbTargetConstants.USB_BULK_TIMEOUT_MS,
                        )
                        if (outResult < 0 || outResult != payload.size) {
                            allSucceeded = false
                            failSwitch(
                                message = "${stepLabel}bulkTransfer OUT failed (ret=$outResult, expected=${payload.size})",
                                detail = "Endpoint 0x%02X rejected transfer or timed out. Try a different message or BOT Reset.".format(epOut.address),
                                expandAlternate = true,
                            )
                            break
                        }
                        appendLog(
                            LogLevel.INFO,
                            "${stepLabel}Bulk OUT sent $outResult / ${payload.size} bytes OK",
                        )

                        val rxSize = epIn.maxPacketSize.coerceAtLeast(512)
                        val rxBuffer = ByteArray(rxSize)
                        val inResult = connection.bulkTransfer(
                            epIn,
                            rxBuffer,
                            rxBuffer.size,
                            UsbTargetConstants.USB_BULK_TIMEOUT_MS,
                        )

                        if (inResult < 0) {
                            allSucceeded = false
                            failSwitch(
                                message = "${stepLabel}bulkTransfer IN (CSW) failed on ep 0x%02X (ret=$inResult)".format(epIn.address),
                                detail = "Device did not return a 13-byte CSW within ${UsbTargetConstants.USB_BULK_TIMEOUT_MS}ms (may have stalled or immediately disconnected to re-enumerate).",
                                expandAlternate = true,
                            )
                            break
                        }

                        val rxSlice = rxBuffer.copyOfRange(0, inResult)
                        val csw = ScsiBotProtocol.parseCsw(rxBuffer, inResult)
                        if (csw != null) {
                            appendLog(
                                if (csw.isSuccess) LogLevel.RX else LogLevel.WARN,
                                "${stepLabel}CSW RX ($inResult bytes): ${csw.statusLabel}",
                                "Sig=0x%08X (%s), Tag=0x%08X, Residue=%d\nRaw: %s".format(
                                    csw.signature,
                                    if (csw.isSignatureValid) "valid USBS" else "INVALID sig!",
                                    csw.tag,
                                    csw.dataResidue,
                                    ScsiBotProtocol.formatHex(rxSlice),
                                ),
                            )
                            if (!csw.isSuccess) {
                                allSucceeded = false
                                failSwitch(
                                    message = "${stepLabel}SCSI command rejected: ${csw.statusLabel}",
                                    detail = "CSW raw: ${ScsiBotProtocol.formatHex(rxSlice)}. Try an alternate message below.",
                                    expandAlternate = true,
                                )
                                break
                            }
                        } else {
                            allSucceeded = false
                            appendLog(
                                LogLevel.WARN,
                                "${stepLabel}Bulk IN returned $inResult bytes (expected 13-byte CSW)",
                                "Raw: ${ScsiBotProtocol.formatHex(rxSlice)}",
                            )
                            failSwitch(
                                message = "${stepLabel}Malformed or short CSW ($inResult bytes)",
                                detail = "Raw RX: ${ScsiBotProtocol.formatHex(rxSlice)}. Try a different message.",
                                expandAlternate = true,
                            )
                            break
                        }

                        if (index < payloads.lastIndex) {
                            delay(150)
                        }
                    }

                    if (allSucceeded) {
                        appendLog(
                            LogLevel.SUCCESS,
                            "SCSI BOT sequence completed with CSW 0x00!",
                            "Waiting for USB detach (148F:2878) and re-enumeration as 148F:7601...",
                        )
                        startReenumerationWatcher()
                    }
                } catch (e: Exception) {
                    failSwitch(
                        message = "USB transfer exception: ${e.message ?: e::class.java.simpleName}",
                        detail = e.stackTraceToString().take(400),
                        expandAlternate = true,
                    )
                } finally {
                    if (connection != null && claimedInterface != null) {
                        val released = runCatching { connection.releaseInterface(claimedInterface) }.getOrNull()
                        appendLog(LogLevel.INFO, "releaseInterface(0) -> $released")
                    }
                    if (connection != null) {
                        runCatching { connection.close() }
                        appendLog(LogLevel.INFO, "UsbDeviceConnection closed")
                    }
                }
            }
        }
    }

    private fun resolveEndpoints(intf: UsbInterface): Pair<UsbEndpoint?, UsbEndpoint?> {
        var exactOut: UsbEndpoint? = null
        var exactIn: UsbEndpoint? = null
        var fallbackOut: UsbEndpoint? = null
        var fallbackIn: UsbEndpoint? = null

        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            val dirName = if (ep.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT"
            val typeName = when (ep.type) {
                UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
                UsbConstants.USB_ENDPOINT_XFER_INT -> "INT"
                UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOC"
                else -> "CTRL"
            }
            appendLog(
                LogLevel.INFO,
                "Endpoint[$i]: addr=0x%02X dir=$dirName type=$typeName maxPkt=${ep.maxPacketSize}".format(ep.address),
            )

            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_OUT) {
                    if (ep.address == UsbTargetConstants.EXPECTED_EP_OUT_ADDR) exactOut = ep
                    if (fallbackOut == null) fallbackOut = ep
                } else if (ep.direction == UsbConstants.USB_DIR_IN) {
                    if (ep.address == UsbTargetConstants.EXPECTED_EP_IN_ADDR) exactIn = ep
                    if (fallbackIn == null) fallbackIn = ep
                }
            }
        }

        val chosenOut = exactOut ?: fallbackOut
        val chosenIn = exactIn ?: fallbackIn

        if (chosenOut != null && chosenOut.address != UsbTargetConstants.EXPECTED_EP_OUT_ADDR) {
            appendLog(
                LogLevel.WARN,
                "Expected bulk OUT 0x08, using 0x%02X instead".format(chosenOut.address),
            )
        }
        if (chosenIn != null && chosenIn.address != UsbTargetConstants.EXPECTED_EP_IN_ADDR) {
            appendLog(
                LogLevel.WARN,
                "Expected bulk IN 0x84, using 0x%02X instead".format(chosenIn.address),
            )
        }

        return chosenOut to chosenIn
    }

    private fun startReenumerationWatcher() {
        reenumerationTimeoutJob?.cancel()
        val wifiNow = findTargetWifiUsbDevice()
        if (wifiNow != null) {
            val summary = wifiNow.toSummary(usbManager?.hasPermission(wifiNow) == true)
            appendLog(LogLevel.SUCCESS, "148F:7601 already enumerated!", summary.deviceName)
            _uiState.update { it.copy(phase = SwitchPhase.SwitchedToWifi(summary)) }
            return
        }

        _uiState.update { it.copy(phase = SwitchPhase.AwaitingReenumeration) }
        reenumerationTimeoutJob = viewModelScope.launch {
            delay(UsbTargetConstants.REENUMERATION_WAIT_MS)
            refreshDevices(silent = true)
            val state = _uiState.value
            if (state.phase is SwitchPhase.AwaitingReenumeration) {
                if (state.targetWifiDevice != null) {
                    _uiState.update { it.copy(phase = SwitchPhase.SwitchedToWifi(state.targetWifiDevice)) }
                } else {
                    val stillMassStorage = state.targetMassStorageDevice != null
                    val msg = if (stillMassStorage) {
                        "148F:2878 did not re-enumerate to 148F:7601 within 12s"
                    } else {
                        "Timed out waiting for 148F:7601 attach event (12s)"
                    }
                    appendLog(
                        LogLevel.WARN,
                        msg,
                        "Try a different switch message or tap Refresh to re-scan USB devices.",
                    )
                    _uiState.update {
                        it.copy(
                            showAlternateComposer = true,
                            phase = SwitchPhase.Failed(
                                message = msg,
                                detail = "You can pick an alternate SCSI/BOT message below or tap Refresh.",
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun failSwitch(
        message: String,
        detail: String?,
        expandAlternate: Boolean = false,
    ) {
        appendLog(LogLevel.ERROR, message, detail)
        _uiState.update {
            it.copy(
                showAlternateComposer = it.showAlternateComposer || expandAlternate,
                phase = SwitchPhase.Failed(message = message, detail = detail),
            )
        }
    }

    private fun findTargetMassStorageUsbDevice(): UsbDevice? =
        usbManager?.deviceList?.values?.firstOrNull {
            it.vendorId == UsbTargetConstants.TARGET_VID &&
                it.productId == UsbTargetConstants.TARGET_MASS_STORAGE_PID
        }

    private fun findTargetWifiUsbDevice(): UsbDevice? =
        usbManager?.deviceList?.values?.firstOrNull {
            it.vendorId == UsbTargetConstants.TARGET_VID &&
                it.productId == UsbTargetConstants.TARGET_WIFI_PID
        }

    private fun appendLog(level: LogLevel, title: String, detail: String? = null) {
        val entry = LogEntry(
            id = logIdGen.incrementAndGet(),
            timestamp = timeFormatter.format(Date()),
            level = level,
            title = title,
            detail = detail,
        )
        _uiState.update { current ->
            current.copy(logs = (current.logs + entry).takeLast(300))
        }
    }

    private fun UsbDevice.toSummary(hasPermission: Boolean): UsbDeviceSummary {
        val ifaces = (0 until interfaceCount).map { idx ->
            val intf = getInterface(idx)
            val eps = (0 until intf.endpointCount).map { epIdx ->
                val ep = intf.getEndpoint(epIdx)
                UsbEndpointSummary(
                    address = ep.address,
                    direction = ep.direction,
                    type = ep.type,
                    maxPacketSize = ep.maxPacketSize,
                )
            }
            UsbInterfaceSummary(
                id = intf.id,
                interfaceClass = intf.interfaceClass,
                interfaceSubclass = intf.interfaceSubclass,
                interfaceProtocol = intf.interfaceProtocol,
                endpoints = eps,
            )
        }
        return UsbDeviceSummary(
            deviceName = deviceName,
            vendorId = vendorId,
            productId = productId,
            productName = productName,
            manufacturerName = manufacturerName,
            hasPermission = hasPermission,
            interfaces = ifaces,
        )
    }

    private fun formatVidPid(vid: Int, pid: Int): String = "%04X:%04X".format(vid, pid)

    override fun onCleared() {
        super.onCleared()
        reenumerationTimeoutJob?.cancel()
        runCatching { appContext.unregisterReceiver(usbReceiver) }
    }
}
