package com.example.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Step 7: MT7601U BBP ready check + WCID/Key/WCID-attr clear + counter reset.
 * Follows Linux kernel drivers/net/wireless/mediatek/mt7601u/{init.c, phy.c, regs.h, mt7601u.h}:
 *   - mt7601u_wait_bbp_ready (phy.c)
 *   - mt7601u_init_wcid_mem (init.c)
 *   - mt7601u_init_key_mem (init.c)
 *   - mt7601u_init_wcid_attr_mem (init.c)
 *   - mt7601u_reset_counters (init.c)
 *
 * Scope restrictions:
 * - Does NOT write RF, BBP init tables, calibration, channel, or enable RX/TX/radio.
 * - Does NOT transmit or receive any WiFi frames.
 */
object Mt7601uBbpWcidInitializer {

    // BBP CSR register & bitfields (regs.h / phy.c)
    const val MT_BBP_CSR_CFG = 0x101C
    const val MT_BBP_CSR_CFG_VAL_MASK = 0x000000FF
    const val MT_BBP_CSR_CFG_REG_NUM_SHIFT = 8
    const val MT_BBP_CSR_CFG_READ = 1 shl 16    // BIT(16)
    const val MT_BBP_CSR_CFG_RW_MODE = 1 shl 19 // BIT(19)
    const val MT_BBP_CSR_CFG_BUSY = 1 shl 31    // BIT(31)
    const val MT_BBP_REG_VERSION = 0

    const val BBP_READY_MAX_TRIES = 20
    const val BBP_READY_RETRY_DELAY_MS = 10L
    const val BBP_CSR_BUSY_POLL_ATTEMPTS = 200
    const val BBP_CSR_BUSY_POLL_DELAY_MS = 1L

    // WCID & Security Key tables (mt7601u.h / regs.h / init.c)
    const val N_WCIDS = 128
    const val MT_WCID_ADDR_BASE = 0x1800
    const val MT_WCID_ATTR_BASE = 0xA800
    const val MT_SKEY_MODE_BASE_0 = 0xB000
    const val KEY_MODE_WORDS = 4

    const val WCID_ADDR_WORD0_CLEAR = -1         // 0xFFFFFFFF
    const val WCID_ADDR_WORD1_CLEAR = 0x00FFFFFF
    const val WCID_ATTR_CLEAR = 0x00000001
    const val SKEY_MODE_CLEAR = 0x00000000

    const val REG_WRITE_DELAY_MS = 2L

    // Status counter registers cleared on read (regs.h / init.c: mt7601u_reset_counters)
    const val MT_RX_STA_CNT0 = 0x1700
    const val MT_RX_STA_CNT1 = 0x1704
    const val MT_RX_STA_CNT2 = 0x1708
    const val MT_TX_STA_CNT0 = 0x170C
    const val MT_TX_STA_CNT1 = 0x1710
    const val MT_TX_STA_CNT2 = 0x1714

    val COUNTER_REGISTERS: List<Pair<String, Int>> = listOf(
        "MT_RX_STA_CNT0" to MT_RX_STA_CNT0,
        "MT_RX_STA_CNT1" to MT_RX_STA_CNT1,
        "MT_RX_STA_CNT2" to MT_RX_STA_CNT2,
        "MT_TX_STA_CNT0" to MT_TX_STA_CNT0,
        "MT_TX_STA_CNT1" to MT_TX_STA_CNT1,
        "MT_TX_STA_CNT2" to MT_TX_STA_CNT2,
    )

    const val REPLUG_AND_RELOAD_MESSAGE =
        "Unplug and replug the dongle, then run Step 1 and Step 3 again."

    fun buildBbpReadRequestValue(bbpReg: Int): Int {
        return ((bbpReg and 0xFF) shl MT_BBP_CSR_CFG_REG_NUM_SHIFT) or
            MT_BBP_CSR_CFG_RW_MODE or
            MT_BBP_CSR_CFG_BUSY or
            MT_BBP_CSR_CFG_READ
    }

    fun extractBbpReadValue(csrValue: Int): Int = csrValue and MT_BBP_CSR_CFG_VAL_MASK

    fun isBbpBusy(csrValue: Int): Boolean = (csrValue and MT_BBP_CSR_CFG_BUSY) != 0

    fun isBbpVersionReady(bbpR0: Int): Boolean {
        val u8 = bbpR0 and 0xFF
        return u8 != 0x00 && u8 != 0xFF
    }

    data class MemoryWriteSpec(
        val name: String,
        val offset: Int,
        val value: Int,
    )

    fun buildWcidMemWrites(): List<MemoryWriteSpec> = buildList(N_WCIDS * 2) {
        for (i in 0 until N_WCIDS) {
            val base = MT_WCID_ADDR_BASE + i * 8
            add(MemoryWriteSpec("MT_WCID_ADDR[$i].lo", base, WCID_ADDR_WORD0_CLEAR))
            add(MemoryWriteSpec("MT_WCID_ADDR[$i].hi", base + 4, WCID_ADDR_WORD1_CLEAR))
        }
    }

    fun buildKeyMemWrites(): List<MemoryWriteSpec> = buildList(KEY_MODE_WORDS) {
        for (i in 0 until KEY_MODE_WORDS) {
            val offset = MT_SKEY_MODE_BASE_0 + i * 4
            add(MemoryWriteSpec("MT_SKEY_MODE_0[$i]", offset, SKEY_MODE_CLEAR))
        }
    }

    fun buildWcidAttrMemWrites(): List<MemoryWriteSpec> = buildList(N_WCIDS * 2) {
        for (i in 0 until N_WCIDS * 2) {
            val offset = MT_WCID_ATTR_BASE + i * 4
            add(MemoryWriteSpec("MT_WCID_ATTR[$i]", offset, WCID_ATTR_CLEAR))
        }
    }

    private class Step7FailFastException(
        val stepOrRegister: String,
        val detail: String,
    ) : Exception("$stepOrRegister: $detail")

    sealed interface BbpWcidOutcome {
        data class Completed(val result: Mt7601uBbpWcidResult) : BbpWcidOutcome
        data class FirmwareNotRunning(val comReg0Value: Int?) : BbpWcidOutcome
        data class BbpNotReady(
            val attempts: Int,
            val lastR0Value: Int,
            val message: String,
        ) : BbpWcidOutcome

        data class FailFastError(
            val stepOrRegister: String,
            val detail: String,
            val message: String = REPLUG_AND_RELOAD_MESSAGE,
        ) : BbpWcidOutcome
    }

    suspend fun runBbpCheckAndWcidInit(
        manager: UsbManager,
        device: UsbDevice,
        log: (LogLevel, String, String?) -> Unit,
    ): BbpWcidOutcome = withContext(Dispatchers.IO) {
        var connection: UsbDeviceConnection? = null
        var claimedInterface: UsbInterface? = null

        try {
            if (device.interfaceCount == 0) {
                return@withContext BbpWcidOutcome.FailFastError(
                    stepOrRegister = "USB interface check",
                    detail = "148F:7601 reports 0 USB interfaces",
                )
            }

            val intf0 = device.getInterface(0)
            log(
                LogLevel.STEP,
                "Step 7.1: Opening 148F:7601 & claiming interface 0 (force=true)...",
                "Fail-fast mode active: any control error aborts immediately.",
            )

            connection = manager.openDevice(device)
            if (connection == null) {
                return@withContext BbpWcidOutcome.FailFastError(
                    stepOrRegister = "openDevice()",
                    detail = "openDevice() returned null",
                )
            }
            val claimed = connection.claimInterface(intf0, true)
            log(LogLevel.INFO, "claimInterface(0, force=true) -> $claimed", null)
            if (!claimed) {
                return@withContext BbpWcidOutcome.FailFastError(
                    stepOrRegister = "claimInterface(0, force=true)",
                    detail = "Returned false",
                )
            }
            claimedInterface = intf0

            // Step 7.2: Verify COM_REG0 == 1
            log(
                LogLevel.STEP,
                "Step 7.2: Verifying firmware running (MT_MCU_COM_REG0 == 0x00000001)...",
                null,
            )
            val comReg0 = readRegisterFailFast(
                connection = connection,
                registerName = "MT_MCU_COM_REG0",
                offset = Mt7601uProtocol.MT_MCU_COM_REG0,
                log = log,
            )
            if (comReg0 != 1) {
                log(
                    LogLevel.WARN,
                    "MT_MCU_COM_REG0 = ${Mt7601uProtocol.formatU32Hex(comReg0)} (!= 1) — firmware not running",
                    "Run Step 3 (Upload firmware) before Step 7.",
                )
                return@withContext BbpWcidOutcome.FirmwareNotRunning(comReg0)
            }
            log(LogLevel.SUCCESS, "Firmware confirmed running: MT_MCU_COM_REG0 = 0x00000001", null)

            // Step 7.3: Same initial checks as Step 6 (ASIC/MAC version, power-on, DMA idle)
            log(
                LogLevel.STEP,
                "Step 7.3: Power-on & DMA idle verification (same checks as Step 6)...",
                null,
            )
            val asicVer = readRegisterFailFast(
                connection = connection,
                registerName = "MT_ASIC_VERSION",
                offset = Mt7601uProtocol.MT_ASIC_VERSION,
                log = log,
            )
            val macCsr0 = readRegisterFailFast(
                connection = connection,
                registerName = "MT_MAC_CSR0",
                offset = Mt7601uProtocol.MT_MAC_CSR0,
                log = log,
            )
            if (macCsr0 == 0 || macCsr0 == -1) {
                throw Step7FailFastException(
                    "MT_MAC_CSR0 (0x1000)",
                    "Not ready (${Mt7601uProtocol.formatU32Hex(macCsr0)}, ASIC=${Mt7601uProtocol.formatU32Hex(asicVer)})",
                )
            }

            val funCtrl = readRegisterFailFast(
                connection = connection,
                registerName = "MT_WLAN_FUN_CTRL",
                offset = Mt7601uProtocol.MT_WLAN_FUN_CTRL,
                log = log,
            )
            val neededWlanBits = Mt7601uProtocol.MT_WLAN_FUN_CTRL_WLAN_EN or
                Mt7601uProtocol.MT_WLAN_FUN_CTRL_WLAN_CLK_EN
            if ((funCtrl and neededWlanBits) != neededWlanBits) {
                writeReg32FailFast(
                    connection = connection,
                    registerName = "MT_WLAN_FUN_CTRL (+WLAN_EN|CLK_EN)",
                    offset = Mt7601uProtocol.MT_WLAN_FUN_CTRL,
                    value = funCtrl or neededWlanBits,
                    log = log,
                )
                delay(1)
            } else {
                log(
                    LogLevel.INFO,
                    "MT_WLAN_FUN_CTRL already has WLAN_EN | WLAN_CLK_EN (${Mt7601uProtocol.formatU32Hex(funCtrl)})",
                    null,
                )
            }

            var xtalPllReady = false
            for (poll in 1..100) {
                val cmbCtrl = readRegisterFailFast(
                    connection = connection,
                    registerName = "MT_CMB_CTRL (poll #$poll)",
                    offset = Mt7601uProtocol.MT_CMB_CTRL,
                    log = log,
                    logSuccess = poll == 1,
                )
                if ((cmbCtrl and Mt7601uProtocol.MT_CMB_CTRL_XTAL_RDY) != 0 &&
                    (cmbCtrl and Mt7601uProtocol.MT_CMB_CTRL_PLL_LD) != 0
                ) {
                    log(
                        LogLevel.INFO,
                        "MT_CMB_CTRL (0x0020) = ${Mt7601uProtocol.formatU32Hex(cmbCtrl)} -> XTAL_RDY & PLL_LD ready (poll #$poll)",
                        null,
                    )
                    xtalPllReady = true
                    break
                }
                delay(1)
            }
            if (!xtalPllReady) {
                log(LogLevel.WARN, "MT_CMB_CTRL XTAL_RDY|PLL_LD not set after 100 polls (continuing)", null)
            }

            waitWpdmaIdleFailFast(connection = connection, log = log)

            // Step 7.4: Wait for BBP ready (phy.c: mt7601u_wait_bbp_ready)
            log(
                LogLevel.STEP,
                "Step 7.4: Waiting for BBP ready (reading BBP R0 via MT_BBP_CSR_CFG 0x101C, up to $BBP_READY_MAX_TRIES tries, ${BBP_READY_RETRY_DELAY_MS}ms gap)...",
                null,
            )

            var bbpR0 = 0
            var bbpTries = 0
            var bbpReady = false

            for (attempt in 1..BBP_READY_MAX_TRIES) {
                bbpTries = attempt
                val readVal = readBbpRegisterFailFast(
                    connection = connection,
                    bbpReg = MT_BBP_REG_VERSION,
                    attempt = attempt,
                    log = log,
                )
                bbpR0 = readVal
                val readyNow = isBbpVersionReady(readVal)
                log(
                    if (readyNow) LogLevel.SUCCESS else LogLevel.INFO,
                    "BBP R0 try #$attempt/$BBP_READY_MAX_TRIES: R0 = 0x%02X -> %s".format(
                        readVal,
                        if (readyNow) "READY (!= 0x00 & != 0xFF)" else "not ready yet",
                    ),
                    null,
                )
                if (readyNow) {
                    bbpReady = true
                    break
                }
                if (attempt < BBP_READY_MAX_TRIES) {
                    delay(BBP_READY_RETRY_DELAY_MS)
                }
            }

            if (!bbpReady) {
                val errMsg = "Error: BBP not ready after $bbpTries tries (last R0=0x%02X)".format(bbpR0)
                log(LogLevel.ERROR, errMsg, null)
                return@withContext BbpWcidOutcome.BbpNotReady(
                    attempts = bbpTries,
                    lastR0Value = bbpR0,
                    message = errMsg,
                )
            }

            // Step 7.5: Clear WCID memory, key memory, and WCID attribute memory (init.c)
            val wcidWrites = buildWcidMemWrites()
            val keyWrites = buildKeyMemWrites()
            val wcidAttrWrites = buildWcidAttrMemWrites()

            var totalWrites = 0
            val mismatches = mutableListOf<Mt7601uMacRegMismatch>()

            log(
                LogLevel.STEP,
                "Step 7.5a: Clearing WCID address memory (mt7601u_init_wcid_mem: $N_WCIDS entries = ${wcidWrites.size} writes at 0x%04X..0x%04X, ${REG_WRITE_DELAY_MS}ms + read-back)...".format(
                    MT_WCID_ADDR_BASE,
                    MT_WCID_ADDR_BASE + N_WCIDS * 8 - 4,
                ),
                null,
            )
            for (spec in wcidWrites) {
                totalWrites += writeVerifyMemoryWordFailFast(
                    connection = connection,
                    spec = spec,
                    mismatches = mismatches,
                    log = log,
                )
            }

            log(
                LogLevel.STEP,
                "Step 7.5b: Clearing shared key mode memory (mt7601u_init_key_mem: ${keyWrites.size} writes at 0x%04X..0x%04X, ${REG_WRITE_DELAY_MS}ms + read-back)...".format(
                    MT_SKEY_MODE_BASE_0,
                    MT_SKEY_MODE_BASE_0 + (KEY_MODE_WORDS - 1) * 4,
                ),
                null,
            )
            for (spec in keyWrites) {
                totalWrites += writeVerifyMemoryWordFailFast(
                    connection = connection,
                    spec = spec,
                    mismatches = mismatches,
                    log = log,
                )
            }

            log(
                LogLevel.STEP,
                "Step 7.5c: Clearing WCID attribute memory (mt7601u_init_wcid_attr_mem: $N_WCIDS entries = ${wcidAttrWrites.size} writes at 0x%04X..0x%04X, ${REG_WRITE_DELAY_MS}ms + read-back)...".format(
                    MT_WCID_ATTR_BASE,
                    MT_WCID_ATTR_BASE + (N_WCIDS * 2 - 1) * 4,
                ),
                null,
            )
            for (spec in wcidAttrWrites) {
                totalWrites += writeVerifyMemoryWordFailFast(
                    connection = connection,
                    spec = spec,
                    mismatches = mismatches,
                    log = log,
                )
            }

            // Step 7.6: Reset counters (init.c: mt7601u_reset_counters)
            log(
                LogLevel.STEP,
                "Step 7.6: Resetting MAC/RX/TX counters (mt7601u_reset_counters: reading 6 clear-on-read registers 0x1700..0x1714)...",
                null,
            )
            val counterReadings = mutableListOf<Pair<String, Int>>()
            for ((regName, regOffset) in COUNTER_REGISTERS) {
                val counterVal = readRegisterFailFast(
                    connection = connection,
                    registerName = regName,
                    offset = regOffset,
                    log = log,
                )
                counterReadings += regName to counterVal
            }

            // Confirm RX/TX remain disabled (no radio/BBP table/RF writes)
            val macSysCtrlFinal = readRegisterFailFast(
                connection = connection,
                registerName = "MT_MAC_SYS_CTRL (verify RX/TX still OFF)",
                offset = Mt7601uMacInitializer.MT_MAC_SYS_CTRL,
                log = log,
            )

            val bbpHeadline = "BBP ready OK (R0=0x%02X)".format(bbpR0)
            val mismatchDetail = if (mismatches.isEmpty()) {
                "0 read-back diffs"
            } else {
                mismatches.take(10).joinToString("\n") { m ->
                    "• %s (0x%04X): wrote=%s read=%s".format(
                        m.registerName,
                        m.offset,
                        Mt7601uProtocol.formatU32Hex(m.writtenValue),
                        Mt7601uProtocol.formatU32Hex(m.readBackValue),
                    )
                } + if (mismatches.size > 10) "\n... +${mismatches.size - 10} more" else ""
            }
            val counterSummary = counterReadings.joinToString(", ") { (name, value) ->
                "$name=${Mt7601uProtocol.formatU32Hex(value)}"
            }

            log(
                LogLevel.SUCCESS,
                "$bbpHeadline | wrote $totalWrites WCID/Key/Attr words (${mismatches.size} diff(s)) | 6 counters reset",
                buildString {
                    appendLine("BBP R0 = 0x%02X (ready on try #$bbpTries/$BBP_READY_MAX_TRIES)".format(bbpR0))
                    appendLine("Memory cleared: WCID=${wcidWrites.size}w, Key=${keyWrites.size}w, WCID_ATTR=${wcidAttrWrites.size}w (total=$totalWrites writes, 2ms delay + read-back each)")
                    appendLine("Read-back diffs (${mismatches.size}): $mismatchDetail")
                    appendLine("Counters read/cleared: $counterSummary")
                    append("MT_MAC_SYS_CTRL=${Mt7601uProtocol.formatU32Hex(macSysCtrlFinal)} (RF/BBP init tables/channel/RX/TX untouched)")
                },
            )

            BbpWcidOutcome.Completed(
                Mt7601uBbpWcidResult(
                    bbpVersionByte = bbpR0,
                    bbpPollAttempts = bbpTries,
                    wcidWordsWritten = wcidWrites.size,
                    keyWordsWritten = keyWrites.size,
                    wcidAttrWordsWritten = wcidAttrWrites.size,
                    totalWordsWritten = totalWrites,
                    mismatches = mismatches,
                    countersResetCount = counterReadings.size,
                    summaryHeadline = bbpHeadline,
                ),
            )
        } catch (e: Step7FailFastException) {
            log(
                LogLevel.ERROR,
                "FAIL-FAST: ${e.stepOrRegister} failed — ${e.detail}",
                REPLUG_AND_RELOAD_MESSAGE,
            )
            BbpWcidOutcome.FailFastError(
                stepOrRegister = e.stepOrRegister,
                detail = e.detail,
                message = REPLUG_AND_RELOAD_MESSAGE,
            )
        } catch (e: Exception) {
            val detail = e.message ?: e::class.java.simpleName
            log(
                LogLevel.ERROR,
                "Step 7 exception: $detail",
                REPLUG_AND_RELOAD_MESSAGE,
            )
            BbpWcidOutcome.FailFastError(
                stepOrRegister = "Exception",
                detail = detail,
                message = REPLUG_AND_RELOAD_MESSAGE,
            )
        } finally {
            if (connection != null && claimedInterface != null) {
                val released = runCatching { connection.releaseInterface(claimedInterface) }.getOrNull()
                log(LogLevel.INFO, "releaseInterface(0) -> $released", null)
            }
            if (connection != null) {
                runCatching { connection.close() }
                log(LogLevel.INFO, "UsbDeviceConnection closed", null)
            }
        }
    }

    private suspend fun readBbpRegisterFailFast(
        connection: UsbDeviceConnection,
        bbpReg: Int,
        attempt: Int,
        log: (LogLevel, String, String?) -> Unit,
    ): Int {
        // 1. Poll MT_BBP_CSR_CFG until BUSY (BIT(31)) == 0 before issuing command
        pollBbpNotBusyFailFast(
            connection = connection,
            phaseLabel = "pre-cmd (try #$attempt)",
            log = log,
            logFirstSuccess = attempt == 1,
        )

        // 2. Write MT_BBP_CSR_CFG with reg=offset, RW_MODE, BUSY, READ
        val reqVal = buildBbpReadRequestValue(bbpReg)
        writeReg32FailFast(
            connection = connection,
            registerName = "MT_BBP_CSR_CFG (read R$bbpReg, try #$attempt)",
            offset = MT_BBP_CSR_CFG,
            value = reqVal,
            log = log,
        )

        // 3. Poll MT_BBP_CSR_CFG until BUSY (BIT(31)) == 0 after issuing read
        val doneVal = pollBbpNotBusyFailFast(
            connection = connection,
            phaseLabel = "post-cmd (try #$attempt)",
            log = log,
            logFirstSuccess = true,
        )
        return extractBbpReadValue(doneVal)
    }

    private suspend fun pollBbpNotBusyFailFast(
        connection: UsbDeviceConnection,
        phaseLabel: String,
        log: (LogLevel, String, String?) -> Unit,
        logFirstSuccess: Boolean,
    ): Int {
        for (poll in 1..BBP_CSR_BUSY_POLL_ATTEMPTS) {
            val csrVal = readRegisterFailFast(
                connection = connection,
                registerName = "MT_BBP_CSR_CFG ($phaseLabel poll #$poll)",
                offset = MT_BBP_CSR_CFG,
                log = log,
                logSuccess = logFirstSuccess && poll == 1,
            )
            if (!isBbpBusy(csrVal)) {
                if (poll > 1 || (logFirstSuccess && phaseLabel.startsWith("post"))) {
                    log(
                        LogLevel.RX,
                        "MT_BBP_CSR_CFG ($phaseLabel, poll #$poll) = ${Mt7601uProtocol.formatU32Hex(csrVal)} (BUSY=0)",
                        null,
                    )
                }
                return csrVal
            }
            delay(BBP_CSR_BUSY_POLL_DELAY_MS)
        }
        throw Step7FailFastException(
            "MT_BBP_CSR_CFG (0x101C) $phaseLabel",
            "BUSY bit (BIT(31)) did not clear after $BBP_CSR_BUSY_POLL_ATTEMPTS polls",
        )
    }

    private suspend fun writeVerifyMemoryWordFailFast(
        connection: UsbDeviceConnection,
        spec: MemoryWriteSpec,
        mismatches: MutableList<Mt7601uMacRegMismatch>,
        log: (LogLevel, String, String?) -> Unit,
    ): Int {
        writeReg32FailFast(
            connection = connection,
            registerName = spec.name,
            offset = spec.offset,
            value = spec.value,
            log = log,
        )
        delay(REG_WRITE_DELAY_MS)
        val readBack = readRegisterFailFast(
            connection = connection,
            registerName = "${spec.name} [read-back]",
            offset = spec.offset,
            log = log,
        )
        if (readBack != spec.value) {
            mismatches += Mt7601uMacRegMismatch(
                registerName = spec.name,
                offset = spec.offset,
                writtenValue = spec.value,
                readBackValue = readBack,
            )
            log(
                LogLevel.WARN,
                "READ-BACK DIFF: ${spec.name} (0x%04X) wrote=${Mt7601uProtocol.formatU32Hex(spec.value)}, read=${Mt7601uProtocol.formatU32Hex(readBack)}".format(
                    spec.offset,
                ),
                null,
            )
        }
        return 1
    }

    private suspend fun waitWpdmaIdleFailFast(
        connection: UsbDeviceConnection,
        log: (LogLevel, String, String?) -> Unit,
    ) {
        val dmaBusyMask = Mt7601uMacInitializer.MT_WPDMA_GLO_CFG_TX_DMA_BUSY or
            Mt7601uMacInitializer.MT_WPDMA_GLO_CFG_RX_DMA_BUSY
        for (poll in 1..50) {
            val wpdmaCfg = readRegisterFailFast(
                connection = connection,
                registerName = "MT_WPDMA_GLO_CFG (poll #$poll)",
                offset = Mt7601uMacInitializer.MT_WPDMA_GLO_CFG,
                log = log,
                logSuccess = poll == 1,
            )
            if ((wpdmaCfg and dmaBusyMask) == 0) {
                return
            }
            delay(2)
        }
        throw Step7FailFastException(
            "MT_WPDMA_GLO_CFG (0x0208)",
            "TX/RX DMA remained busy after 50 polls",
        )
    }

    private fun readRegisterFailFast(
        connection: UsbDeviceConnection,
        registerName: String,
        offset: Int,
        log: (LogLevel, String, String?) -> Unit,
        logSuccess: Boolean = true,
    ): Int {
        val buf = ByteArray(Mt7601uProtocol.MT_VEND_BUF_SIZE)
        val ret = connection.controlTransfer(
            Mt7601uProtocol.BM_REQUEST_TYPE_VENDOR_IN,
            Mt7601uProtocol.MT_VEND_MULTI_READ,
            0x0000,
            offset,
            buf,
            Mt7601uProtocol.MT_VEND_BUF_SIZE,
            Mt7601uProtocol.MT_VEND_REQ_TOUT_MS,
        )
        if (ret < 0) {
            log(
                LogLevel.ERROR,
                "controlTransfer IN: $registerName (0x%04X) -> ret=$ret".format(offset),
                "bmRequestType=0xC0, bRequest=0x07, wValue=0x0000, wIndex=0x%04X, len=4".format(offset),
            )
            throw Step7FailFastException(
                "$registerName (0x%04X) read".format(offset),
                "controlTransfer IN returned $ret",
            )
        }
        val rawSlice = buf.copyOfRange(0, ret.coerceAtMost(buf.size))
        if (ret != Mt7601uProtocol.MT_VEND_BUF_SIZE) {
            log(
                LogLevel.ERROR,
                "controlTransfer IN: $registerName (0x%04X) short read ret=$ret (expected 4)".format(offset),
                "Raw=${ScsiBotProtocol.formatHex(rawSlice)}",
            )
            throw Step7FailFastException(
                "$registerName (0x%04X) read".format(offset),
                "Short control read ret=$ret",
            )
        }
        val value = Mt7601uProtocol.decodeLe32(rawSlice)
        if (logSuccess) {
            log(
                LogLevel.RX,
                "controlTransfer IN: $registerName (0x%04X) = ${Mt7601uProtocol.formatU32Hex(value)} (ret=$ret)".format(offset),
                "bmRequestType=0xC0, bRequest=0x07, wValue=0x0000, wIndex=0x%04X | Raw LE: ${ScsiBotProtocol.formatHex(rawSlice)}".format(offset),
            )
        }
        return value
    }

    private fun writeReg32FailFast(
        connection: UsbDeviceConnection,
        registerName: String,
        offset: Int,
        value: Int,
        log: (LogLevel, String, String?) -> Unit,
    ) {
        val lo = value and 0xFFFF
        val hi = (value ushr 16) and 0xFFFF
        writeVendorSingleFailFast(
            connection = connection,
            label = "WRITE $registerName[lo]",
            wValue = lo,
            wIndex = offset,
            log = log,
            fullValueHex = Mt7601uProtocol.formatU32Hex(value),
        )
        writeVendorSingleFailFast(
            connection = connection,
            label = "WRITE $registerName[hi]",
            wValue = hi,
            wIndex = offset + 2,
            log = log,
            fullValueHex = Mt7601uProtocol.formatU32Hex(value),
        )
    }

    private fun writeVendorSingleFailFast(
        connection: UsbDeviceConnection,
        label: String,
        wValue: Int,
        wIndex: Int,
        log: (LogLevel, String, String?) -> Unit,
        fullValueHex: String,
    ) {
        val ret = connection.controlTransfer(
            Mt7601uProtocol.BM_REQUEST_TYPE_VENDOR_OUT,
            Mt7601uProtocol.MT_VEND_WRITE,
            wValue,
            wIndex,
            null,
            0,
            Mt7601uProtocol.MT_VEND_REQ_TOUT_MS,
        )
        if (ret < 0) {
            log(
                LogLevel.ERROR,
                "$label (addr=0x%04X, val=$fullValueHex) -> ret=$ret".format(wIndex),
                "bmRequestType=0x40, bRequest=0x02, wValue=0x%04X, wIndex=0x%04X, len=0".format(wValue, wIndex),
            )
            throw Step7FailFastException(
                "$label (0x%04X)".format(wIndex),
                "controlTransfer OUT returned $ret",
            )
        }
        log(
            LogLevel.TX,
            "$label (addr=0x%04X, val=$fullValueHex) -> ret=$ret".format(wIndex),
            "bmRequestType=0x40, bRequest=0x02, wValue=0x%04X, wIndex=0x%04X, len=0".format(wValue, wIndex),
        )
    }
}
