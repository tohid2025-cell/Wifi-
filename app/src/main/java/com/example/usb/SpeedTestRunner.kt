package com.example.usb

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Built-in Download + Upload throughput probe runnable from the hidden Speed Debug screen.
 * Uses standard java.net.HttpURLConnection (no OkHttp/Retrofit dependency required).
 */
object SpeedTestRunner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeJob: Job? = null

    fun start(targetUrl: String) {
        stop()
        val cleanUrl = targetUrl.trim().ifEmpty { SpeedDebugSettings.DEFAULT_SPEED_TEST_URL }
        val normalizedUrl = if (cleanUrl.startsWith("http://", ignoreCase = true) ||
            cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            cleanUrl
        } else {
            "http://$cleanUrl"
        }

        val job = scope.launch {
            var dlMbps = 0.0
            var ulMbps = 0.0
            var dlNote = "not run"
            var ulNote = "not run"
            try {
                SpeedDebugController.updateSpeedTestState(
                    running = true,
                    phase = "Downloading from $normalizedUrl...",
                    downloadMbps = 0.0,
                    uploadMbps = 0.0,
                    summary = "Running download test...",
                )

                val dlResult = measureHttpDownload(normalizedUrl) { liveDlMbps ->
                    if (isActive) {
                        SpeedDebugController.updateSpeedTestState(
                            running = true,
                            phase = "Downloading (${formatMbps(liveDlMbps)} Mbps)...",
                            downloadMbps = liveDlMbps,
                        )
                    }
                }
                dlMbps = dlResult.first
                dlNote = dlResult.second

                if (!isActive) return@launch

                SpeedDebugController.updateSpeedTestState(
                    running = true,
                    phase = "Uploading to $normalizedUrl...",
                    downloadMbps = dlMbps,
                    summary = "DL: $dlNote | Running upload test...",
                )

                val ulResult = measureHttpUpload(normalizedUrl) { liveUlMbps ->
                    if (isActive) {
                        SpeedDebugController.updateSpeedTestState(
                            running = true,
                            phase = "Uploading (${formatMbps(liveUlMbps)} Mbps)...",
                            uploadMbps = liveUlMbps,
                        )
                    }
                }
                ulMbps = ulResult.first
                ulNote = ulResult.second

                val telemetry = SpeedDebugController.tickMbpsWindow()
                val summary = "DL: $dlNote | UL: $ulNote | Retries=${telemetry.txRetries} RxErr=${telemetry.rxErrors} Drops=${telemetry.drops}"
                SpeedDebugController.updateSpeedTestState(
                    running = false,
                    phase = "Completed",
                    downloadMbps = dlMbps,
                    uploadMbps = ulMbps,
                    summary = summary,
                )
            } catch (_: CancellationException) {
                SpeedDebugController.updateSpeedTestState(
                    running = false,
                    phase = "Stopped",
                    summary = "Speed test stopped (DL=${formatMbps(dlMbps)} Mbps, UL=${formatMbps(ulMbps)} Mbps).",
                )
            } catch (e: Exception) {
                SpeedDebugController.updateSpeedTestState(
                    running = false,
                    phase = "Error",
                    downloadMbps = dlMbps,
                    uploadMbps = ulMbps,
                    summary = "Speed test error: ${e.message ?: e::class.java.simpleName}",
                )
            }
        }
        activeJob = job
    }

    fun stop() {
        activeJob?.cancel()
        activeJob = null
    }

    internal suspend fun kotlinx.coroutines.CoroutineScope.measureHttpDownload(
        urlStr: String,
        onProgressMbps: (Double) -> Unit,
    ): Pair<Double, String> {
        val url = URL(urlStr)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 4000
            useCaches = false
            setRequestProperty("Accept-Encoding", "identity")
        }
        return try {
            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..399) conn.inputStream else conn.errorStream
            if (stream == null) {
                return 0.0 to "HTTP $code (empty body)"
            }
            val buf = ByteArray(32768)
            var totalBytes = 0L
            val startNs = System.nanoTime()
            var lastUiNs = startNs
            val maxDurationNs = 4_000_000_000L

            stream.use { input ->
                while (isActive) {
                    val nowNs = System.nanoTime()
                    if (nowNs - startNs >= maxDurationNs) break
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        totalBytes += n
                        SpeedDebugController.recordRxBytes(n.toLong())
                        if (nowNs - lastUiNs >= 250_000_000L) {
                            val elapsedSec = (nowNs - startNs) / 1_000_000_000.0
                            if (elapsedSec > 0.0) {
                                onProgressMbps((totalBytes * 8.0) / (elapsedSec * 1_000_000.0))
                            }
                            lastUiNs = nowNs
                        }
                    }
                }
            }
            val totalSec = ((System.nanoTime() - startNs).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
            val mbps = (totalBytes * 8.0) / (totalSec * 1_000_000.0)
            onProgressMbps(mbps)
            mbps to "${formatMbps(mbps)} Mbps (${totalBytes / 1024} KB, HTTP $code)"
        } catch (e: Exception) {
            0.0 to "failed (${e.message ?: e::class.java.simpleName})"
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    internal suspend fun kotlinx.coroutines.CoroutineScope.measureHttpUpload(
        urlStr: String,
        onProgressMbps: (Double) -> Unit,
    ): Pair<Double, String> {
        val url = URL(urlStr)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 4000
            readTimeout = 4000
            useCaches = false
            setChunkedStreamingMode(32768)
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        return try {
            val payload = ByteArray(32768)
            var totalBytes = 0L
            val startNs = System.nanoTime()
            var lastUiNs = startNs
            val maxDurationNs = 3_000_000_000L
            val maxBytes = 4L * 1024L * 1024L

            conn.outputStream.use { out ->
                while (isActive && totalBytes < maxBytes) {
                    val nowNs = System.nanoTime()
                    if (nowNs - startNs >= maxDurationNs) break
                    out.write(payload)
                    totalBytes += payload.size
                    SpeedDebugController.recordTxBytes(payload.size.toLong())
                    if (nowNs - lastUiNs >= 250_000_000L) {
                        val elapsedSec = (nowNs - startNs) / 1_000_000_000.0
                        if (elapsedSec > 0.0) {
                            onProgressMbps((totalBytes * 8.0) / (elapsedSec * 1_000_000.0))
                        }
                        lastUiNs = nowNs
                    }
                }
                out.flush()
            }
            val code = runCatching { conn.responseCode }.getOrDefault(-1)
            val totalSec = ((System.nanoTime() - startNs).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
            val mbps = (totalBytes * 8.0) / (totalSec * 1_000_000.0)
            onProgressMbps(mbps)
            mbps to "${formatMbps(mbps)} Mbps (${totalBytes / 1024} KB, HTTP $code)"
        } catch (e: Exception) {
            0.0 to "failed (${e.message ?: e::class.java.simpleName})"
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun formatMbps(mbps: Double): String = "%.2f".format(Locale.US, mbps)
}
