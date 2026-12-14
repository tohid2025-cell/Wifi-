package com.example.usb

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SpeedDebugSettings(
    val parallelRxUrbs: Boolean = false,
    val txBatchQueue: Boolean = false,
    val vpnFastLoop: Boolean = false,
    val mtu1500: Boolean = false,
    val htRatesEnabled: Boolean = false,
    val speedTestTargetUrl: String = DEFAULT_SPEED_TEST_URL,
) {
    val activeMtu: Int
        get() = if (mtu1500) 1500 else 1400

    companion object {
        const val DEFAULT_SPEED_TEST_URL = "http://192.168.1.1/"
    }
}

data class SpeedDebugTelemetry(
    val txMbps: Double = 0.0,
    val rxMbps: Double = 0.0,
    val peakTxMbps: Double = 0.0,
    val peakRxMbps: Double = 0.0,
    val totalTxBytes: Long = 0L,
    val totalRxBytes: Long = 0L,
    val txRetries: Long = 0L,
    val rxErrors: Long = 0L,
    val drops: Long = 0L,
    val activePhyLabel: String = "OFDM",
    val activeRateMbps: Int = 54,
    val speedTestRunning: Boolean = false,
    val speedTestPhase: String = "Idle",
    val speedTestDownloadMbps: Double = 0.0,
    val speedTestUploadMbps: Double = 0.0,
    val speedTestSummary: String = "Tap Start Speed Test to measure throughput.",
    val lastOneSecSummary: String = "",
)

object SpeedDebugController {

    private val _settings = MutableStateFlow(SpeedDebugSettings())
    val settings: StateFlow<SpeedDebugSettings> = _settings.asStateFlow()

    private val _telemetry = MutableStateFlow(SpeedDebugTelemetry())
    val telemetry: StateFlow<SpeedDebugTelemetry> = _telemetry.asStateFlow()

    private val windowTxBytes = AtomicLong(0L)
    private val windowRxBytes = AtomicLong(0L)
    private val cumulativeTxBytes = AtomicLong(0L)
    private val cumulativeRxBytes = AtomicLong(0L)
    private val txRetryCount = AtomicLong(0L)
    private val rxErrorCount = AtomicLong(0L)
    private val dropCount = AtomicLong(0L)
    private val lastWindowAtMs = AtomicLong(0L)

    @Volatile
    private var currentPhyLabel: String = "OFDM"

    @Volatile
    private var currentRateMbps: Int = 54

    fun currentSettings(): SpeedDebugSettings = _settings.value

    fun setParallelRxUrbs(enabled: Boolean) {
        _settings.update { it.copy(parallelRxUrbs = enabled) }
    }

    fun setTxBatchQueue(enabled: Boolean) {
        _settings.update { it.copy(txBatchQueue = enabled) }
    }

    fun setVpnFastLoop(enabled: Boolean) {
        _settings.update { it.copy(vpnFastLoop = enabled) }
    }

    fun setMtu1500(enabled: Boolean) {
        _settings.update { it.copy(mtu1500 = enabled) }
    }

    fun setHtRatesEnabled(enabled: Boolean) {
        _settings.update { it.copy(htRatesEnabled = enabled) }
    }

    fun setSpeedTestTargetUrl(url: String) {
        _settings.update { it.copy(speedTestTargetUrl = url) }
    }

    fun resetSettingsToDefaults() {
        _settings.value = SpeedDebugSettings()
    }

    fun recordTxBytes(bytes: Long) {
        if (bytes <= 0L) return
        windowTxBytes.addAndGet(bytes)
        cumulativeTxBytes.addAndGet(bytes)
    }

    fun recordRxBytes(bytes: Long) {
        if (bytes <= 0L) return
        windowRxBytes.addAndGet(bytes)
        cumulativeRxBytes.addAndGet(bytes)
    }

    fun recordTxRetries(count: Long = 1L) {
        if (count <= 0L) return
        txRetryCount.addAndGet(count)
    }

    fun recordRxErrors(count: Long = 1L) {
        if (count <= 0L) return
        rxErrorCount.addAndGet(count)
    }

    fun recordDrops(count: Long = 1L) {
        if (count <= 0L) return
        dropCount.addAndGet(count)
    }

    fun updatePhyAndRate(phyLabel: String, rateMbps: Int) {
        currentPhyLabel = phyLabel
        currentRateMbps = rateMbps
        _telemetry.update {
            if (it.activePhyLabel == phyLabel && it.activeRateMbps == rateMbps) {
                it
            } else {
                it.copy(activePhyLabel = phyLabel, activeRateMbps = rateMbps)
            }
        }
    }

    fun tickMbpsWindow(nowMs: Long = System.currentTimeMillis(), summaryNote: String? = null): SpeedDebugTelemetry {
        val prevMs = lastWindowAtMs.getAndSet(nowMs)
        val deltaMs = if (prevMs <= 0L) 1000L else (nowMs - prevMs).coerceAtLeast(1L)
        val txWindow = windowTxBytes.getAndSet(0L)
        val rxWindow = windowRxBytes.getAndSet(0L)
        val txMbps = (txWindow * 8.0) / (deltaMs * 1000.0)
        val rxMbps = (rxWindow * 8.0) / (deltaMs * 1000.0)

        var updatedSnapshot = _telemetry.value
        _telemetry.update { current ->
            val next = current.copy(
                txMbps = txMbps,
                rxMbps = rxMbps,
                peakTxMbps = maxOf(current.peakTxMbps, txMbps),
                peakRxMbps = maxOf(current.peakRxMbps, rxMbps),
                totalTxBytes = cumulativeTxBytes.get(),
                totalRxBytes = cumulativeRxBytes.get(),
                txRetries = txRetryCount.get(),
                rxErrors = rxErrorCount.get(),
                drops = dropCount.get(),
                activePhyLabel = currentPhyLabel,
                activeRateMbps = currentRateMbps,
                lastOneSecSummary = summaryNote ?: current.lastOneSecSummary,
            )
            updatedSnapshot = next
            next
        }
        return updatedSnapshot
    }

    fun updateSpeedTestState(
        running: Boolean,
        phase: String,
        downloadMbps: Double? = null,
        uploadMbps: Double? = null,
        summary: String? = null,
    ) {
        _telemetry.update { current ->
            current.copy(
                speedTestRunning = running,
                speedTestPhase = phase,
                speedTestDownloadMbps = downloadMbps ?: current.speedTestDownloadMbps,
                speedTestUploadMbps = uploadMbps ?: current.speedTestUploadMbps,
                speedTestSummary = summary ?: current.speedTestSummary,
                peakTxMbps = maxOf(current.peakTxMbps, uploadMbps ?: 0.0),
                peakRxMbps = maxOf(current.peakRxMbps, downloadMbps ?: 0.0),
            )
        }
    }

    fun resetCounters() {
        windowTxBytes.set(0L)
        windowRxBytes.set(0L)
        cumulativeTxBytes.set(0L)
        cumulativeRxBytes.set(0L)
        txRetryCount.set(0L)
        rxErrorCount.set(0L)
        dropCount.set(0L)
        lastWindowAtMs.set(0L)
        _telemetry.update {
            SpeedDebugTelemetry(
                activePhyLabel = currentPhyLabel,
                activeRateMbps = currentRateMbps,
                speedTestRunning = it.speedTestRunning,
                speedTestPhase = it.speedTestPhase,
                speedTestDownloadMbps = it.speedTestDownloadMbps,
                speedTestUploadMbps = it.speedTestUploadMbps,
                speedTestSummary = it.speedTestSummary,
            )
        }
    }
}
