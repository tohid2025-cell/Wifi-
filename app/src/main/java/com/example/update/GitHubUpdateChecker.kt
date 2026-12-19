package com.example.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.example.BuildConfig
import com.example.usb.FailureDiagnosticsReport
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class UpdateErrorKind {
    NONE,
    OFFLINE,
    RATE_LIMITED,
    HTTP_ERROR,
    NO_RELEASES,
    INSTALLER_PERMISSION,
    DOWNLOAD_FAILED,
    PRECHECK_FAILED,
    INSTALL_FAILED,
}

data class GitHubHttpResponse(
    val code: Int,
    val body: String? = null,
    val rateLimitRemaining: Int? = null,
    val rateLimitResetEpochSec: Long? = null,
    val errorDetail: String? = null,
    val isOfflineOrNetworkError: Boolean = false,
)

fun interface GitHubApiFetcher {
    fun get(url: String): GitHubHttpResponse
}

data class RemoteReleaseCandidate(
    val repoFullName: String,
    val tagName: String,
    val releaseName: String?,
    val releaseNotes: String?,
    val publishedAt: String?,
    val parsedVersionCode: Int?,
    val semverParts: List<Int>,
    val apkDownloadUrl: String?,
    val htmlUrl: String?,
    val apkAssetName: String?,
    val apkSizeBytes: Long,
    val expectedApkSha256: String? = null,
    val sha256AssetUrl: String? = null,
    val assetState: String? = null,
    val assetReady: Boolean = apkDownloadUrl != null && apkSizeBytes > 0L,
) {
    val cleanVersionLabel: String
        get() = tagName.trim().removePrefix("v").removePrefix("V")
}

data class UpdateCooldownState(
    val isComingSoon: Boolean = false,
    val retryCount: Int = 0,
    val untilMs: Long = 0L,
    val remainingSec: Long = 0L,
)

object UpdateCooldownStateMachine {
    const val FIRST_COOLDOWN_MS = 180_000L // 3 minutes
    const val RETRY_COOLDOWN_MS = 300_000L // 5 minutes

    fun durationForAttempt(nextRetryCount: Int): Long =
        if (nextRetryCount <= 1) FIRST_COOLDOWN_MS else RETRY_COOLDOWN_MS

    fun onAssetNotReady(current: UpdateCooldownState, nowMs: Long): UpdateCooldownState {
        val nextCount = current.retryCount + 1
        val durationMs = durationForAttempt(nextCount)
        return UpdateCooldownState(
            isComingSoon = true,
            retryCount = nextCount,
            untilMs = nowMs + durationMs,
            remainingSec = (durationMs + 999L) / 1000L,
        )
    }

    fun onAssetReady(): UpdateCooldownState = UpdateCooldownState()

    /**
     * Returns updated cooldown state and whether the timer expired (caller should auto-recheck).
     */
    fun tick(current: UpdateCooldownState, nowMs: Long): Pair<UpdateCooldownState, Boolean> {
        if (!current.isComingSoon || current.untilMs <= 0L) {
            return current.copy(remainingSec = 0L) to false
        }
        val diffMs = current.untilMs - nowMs
        if (diffMs <= 0L) {
            return current.copy(remainingSec = 0L, untilMs = 0L) to true
        }
        val remSec = (diffMs + 999L) / 1000L
        return current.copy(remainingSec = remSec) to false
    }

    fun formatCountdown(remainingSec: Long): String {
        val safe = remainingSec.coerceAtLeast(0L)
        val min = safe / 60L
        val sec = safe % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }
}

data class CacheCleanupReport(
    val deletedFiles: List<String>,
    val bytesFreed: Long,
)

object UpdateVersionComparator {

    private val VERSION_CODE_REGEX = Regex(
        """(?:versionCode|build(?:\s*number)?|code)\s*[:=#]?\s*(\d+)""",
        RegexOption.IGNORE_CASE,
    )
    private val APK_SHA256_REGEX = Regex(
        """(?:apkSha256|sha256|sha-256)\s*[:=#]?\s*([0-9a-fA-F]{64})""",
        RegexOption.IGNORE_CASE,
    )
    private val SEMVER_PREFIX_REGEX = Regex("""(\d+(?:\.\d+)*)""")

    fun extractVersionCode(tagName: String, releaseName: String?, body: String?): Int? {
        val sources = listOfNotNull(body, releaseName, tagName)
        for (src in sources) {
            val match = VERSION_CODE_REGEX.find(src)
            val code = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (code != null && code > 0) return code
        }
        return null
    }

    fun extractPublishedApkSha256(body: String?, assetDigest: String? = null): String? {
        ApkInstallVerifier.normalizeSha256Hex(assetDigest)?.let { return it }
        if (!body.isNullOrBlank()) {
            val match = APK_SHA256_REGEX.find(body)
            val found = match?.groupValues?.getOrNull(1)
            ApkInstallVerifier.normalizeSha256Hex(found)?.let { return it }
        }
        return null
    }

    fun parseSemverParts(versionText: String): List<Int> {
        val stripped = versionText.trim()
            .removePrefix("v")
            .removePrefix("V")
        val match = SEMVER_PREFIX_REGEX.find(stripped) ?: return emptyList()
        return match.groupValues[1]
            .split(".")
            .mapNotNull { it.toIntOrNull() }
    }

    /**
     * Compares two release candidates.
     * Returns > 0 when [a] is newer than [b], < 0 when older, 0 when equal.
     */
    fun compareCandidates(a: RemoteReleaseCandidate, b: RemoteReleaseCandidate): Int {
        val semCmp = compareSemverLists(a.semverParts, b.semverParts)
        if (semCmp != 0) return semCmp

        if (a.parsedVersionCode != null && b.parsedVersionCode != null) {
            val codeCmp = a.parsedVersionCode.compareTo(b.parsedVersionCode)
            if (codeCmp != 0) return codeCmp
        } else if (a.parsedVersionCode != null) {
            return 1
        } else if (b.parsedVersionCode != null) {
            return -1
        }

        val pubA = a.publishedAt.orEmpty()
        val pubB = b.publishedAt.orEmpty()
        if (pubA != pubB) return pubA.compareTo(pubB)

        return 0
    }

    /**
     * Returns true strictly when [candidate] is newer than the installed app.
     */
    fun isNewerThanInstalled(
        candidate: RemoteReleaseCandidate,
        installedVersionCode: Int,
        installedVersionName: String,
    ): Boolean {
        val installedParts = parseSemverParts(installedVersionName)
        if (candidate.semverParts.isNotEmpty() && installedParts.isNotEmpty()) {
            val semCmp = compareSemverLists(candidate.semverParts, installedParts)
            if (semCmp > 0) return true
            if (semCmp < 0) return false
        }
        if (candidate.parsedVersionCode != null) {
            return candidate.parsedVersionCode > installedVersionCode
        }
        return false
    }

    fun compareSemverLists(a: List<Int>, b: List<Int>): Int {
        if (a.isEmpty() && b.isEmpty()) return 0
        if (a.isEmpty()) return -1
        if (b.isEmpty()) return 1
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }
}

object GitHubRepoConfig {
    const val OWNER = "tohid2025-cell"
    const val REPO = "Wifi-"
    const val PRIMARY_REPO = "tohid2025-cell/Wifi-"
    val TRACKED_REPOS = listOf(PRIMARY_REPO)

    const val REPO_URL = "https://github.com/$OWNER/$REPO"
    const val RELEASES_URL = "https://github.com/$OWNER/$REPO/releases"
    private const val PREFS_NAME = "usb_switcher_update_prefs"
    private const val KEY_AUTO_CHECK = "auto_check_updates"
    private const val KEY_LAST_SEEN_VERSION_CODE = "last_seen_version_code"
    private const val KEY_PENDING_UPDATE_VERSION_CODE = "pending_update_version_code"
    private const val KEY_UPDATED_BANNER_VERSION = "updated_banner_version"
    private const val TIMEOUT_MS = 7000

    fun isAutoCheckEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CHECK, true)

    fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CHECK, enabled)
            .apply()
    }

    /**
     * Records an in-app update target before launching PackageInstaller so that if the user
     * completes the update and reopens the app at the new version, Home shows "Updated to vX".
     */
    fun recordPendingUpdateTarget(context: Context, versionCode: Int?, versionLabel: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PENDING_UPDATE_VERSION_CODE, versionCode ?: -1)
            .apply()
    }

    fun recordSuccessfulUpdateLabel(context: Context, versionLabel: String) {
        val clean = versionLabel.trim().removePrefix("v").removePrefix("V")
        if (clean.isBlank()) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UPDATED_BANNER_VERSION, "v$clean")
            .remove(KEY_PENDING_UPDATE_VERSION_CODE)
            .apply()
    }

    fun clearUpdatedBanner(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_UPDATED_BANNER_VERSION)
            .apply()
    }

    fun detectUpdatedVersionBanner(
        context: Context,
        installedVersionCode: Int = BuildConfig.VERSION_CODE,
        installedVersionName: String = BuildConfig.VERSION_NAME,
    ): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedUpdatedBanner = prefs.getString(KEY_UPDATED_BANNER_VERSION, null)
        val lastSeenCode = prefs.getInt(KEY_LAST_SEEN_VERSION_CODE, -1)
        val pendingTargetCode = prefs.getInt(KEY_PENDING_UPDATE_VERSION_CODE, -1)

        var banner: String? = storedUpdatedBanner
        if (lastSeenCode > 0 && installedVersionCode > lastSeenCode) {
            banner = "v${installedVersionName.removePrefix("v").removePrefix("V")}"
            prefs.edit()
                .putString(KEY_UPDATED_BANNER_VERSION, banner)
                .remove(KEY_PENDING_UPDATE_VERSION_CODE)
                .apply()
        } else if (pendingTargetCode > 0 && installedVersionCode >= pendingTargetCode) {
            banner = "v${installedVersionName.removePrefix("v").removePrefix("V")}"
            prefs.edit()
                .putString(KEY_UPDATED_BANNER_VERSION, banner)
                .remove(KEY_PENDING_UPDATE_VERSION_CODE)
                .apply()
        }

        if (lastSeenCode != installedVersionCode) {
            prefs.edit().putInt(KEY_LAST_SEEN_VERSION_CODE, installedVersionCode).apply()
        }
        return banner
    }

    suspend fun checkLatestUpdate(
        context: Context,
        installedVersionCode: Int = BuildConfig.VERSION_CODE,
        installedVersionName: String = BuildConfig.VERSION_NAME,
        fetcher: GitHubApiFetcher = defaultFetcher,
    ): GitHubUpdateOutcome = withContext(Dispatchers.IO) {
        checkLatestUpdateSync(
            installedVersionCode = installedVersionCode,
            installedVersionName = installedVersionName,
            fetcher = fetcher,
        )
    }

    internal fun checkLatestUpdateSync(
        installedVersionCode: Int = BuildConfig.VERSION_CODE,
        installedVersionName: String = BuildConfig.VERSION_NAME,
        fetcher: GitHubApiFetcher = defaultFetcher,
    ): GitHubUpdateOutcome {
        val candidates = mutableListOf<RemoteReleaseCandidate>()
        var offlineDetected = false
        var rateLimitedRemaining: Int? = null
        var rateLimitedResetSec: Long? = null
        var rateLimitedHttpCode: Int? = null
        var lastHttpStatus: Int? = null
        var lastErrorMsg: String? = null

        for (repo in TRACKED_REPOS) {
            val apiUrl = "https://api.github.com/repos/$repo/releases/latest"
            val resp = try {
                fetcher.get(apiUrl)
            } catch (e: Exception) {
                if (isNetworkException(e)) {
                    offlineDetected = true
                }
                lastErrorMsg = e.message ?: e::class.java.simpleName
                continue
            }

            if (resp.isOfflineOrNetworkError) {
                offlineDetected = true
                lastErrorMsg = resp.errorDetail ?: "No internet connection"
                continue
            }

            if (resp.code == 403 || resp.code == 429 || resp.rateLimitRemaining == 0) {
                rateLimitedHttpCode = resp.code
                rateLimitedRemaining = resp.rateLimitRemaining ?: 0
                rateLimitedResetSec = resp.rateLimitResetEpochSec
                lastHttpStatus = resp.code
                lastErrorMsg = "GitHub API rate limit exceeded (HTTP ${resp.code})"
                continue
            }

            if (resp.code == 404) {
                continue
            }

            if (resp.code !in 200..299 || resp.body.isNullOrBlank()) {
                lastHttpStatus = resp.code
                lastErrorMsg = "HTTP ${resp.code} from $repo: ${resp.errorDetail ?: "unexpected response"}"
                continue
            }

            val parsed = parseReleaseJson(repo, resp.body) ?: continue
            // If release has a .sha256 sidecar asset and no embedded SHA-256 yet, try reading it cleanly
            val resolvedCandidate = if (parsed.expectedApkSha256 == null && !parsed.sha256AssetUrl.isNullOrBlank()) {
                val sidecarResp = runCatching { fetcher.get(parsed.sha256AssetUrl) }.getOrNull()
                val sidecarSha = if (sidecarResp != null && sidecarResp.code in 200..299) {
                    val firstToken = sidecarResp.body?.trim()?.split(Regex("\\s+"))?.firstOrNull()
                    ApkInstallVerifier.normalizeSha256Hex(firstToken)
                } else {
                    null
                }
                if (sidecarSha != null) parsed.copy(expectedApkSha256 = sidecarSha) else parsed
            } else {
                parsed
            }
            candidates += resolvedCandidate
        }

        if (candidates.isEmpty()) {
            if (rateLimitedHttpCode != null) {
                val resetNote = rateLimitedResetSec?.let { epoch ->
                    val waitMin = (((epoch * 1000L) - System.currentTimeMillis()).coerceAtLeast(0L) / 60_000L) + 1L
                    " (resets in ~${waitMin}m)"
                }.orEmpty()
                return GitHubUpdateOutcome.Error(
                    message = "GitHub API rate limit reached (HTTP $rateLimitedHttpCode)$resetNote.",
                    errorKind = UpdateErrorKind.RATE_LIMITED,
                    httpStatusCode = rateLimitedHttpCode,
                    rateLimitRemaining = rateLimitedRemaining,
                )
            }
            if (offlineDetected) {
                return GitHubUpdateOutcome.Error(
                    message = "No internet connection while checking GitHub Releases.",
                    errorKind = UpdateErrorKind.OFFLINE,
                )
            }
            if (lastHttpStatus != null && lastErrorMsg != null) {
                return GitHubUpdateOutcome.Error(
                    message = lastErrorMsg,
                    errorKind = UpdateErrorKind.HTTP_ERROR,
                    httpStatusCode = lastHttpStatus,
                )
            }
            return GitHubUpdateOutcome.Error(
                message = "No published GitHub Releases found in $PRIMARY_REPO.",
                errorKind = UpdateErrorKind.NO_RELEASES,
            )
        }

        val newest = candidates.maxWith { a, b ->
            UpdateVersionComparator.compareCandidates(a, b)
        }
        val updateAvailable = UpdateVersionComparator.isNewerThanInstalled(
            candidate = newest,
            installedVersionCode = installedVersionCode,
            installedVersionName = installedVersionName,
        )

        val remoteId = "${newest.repoFullName}:${newest.tagName}"
        val workflowRunStatus = if (updateAvailable && !newest.assetReady) {
            fetchLatestWorkflowRunStatus(newest.repoFullName, fetcher)
        } else {
            null
        }
        return GitHubUpdateOutcome.Success(
            repoFullName = newest.repoFullName,
            remoteIdentifier = remoteId,
            releaseTag = newest.tagName,
            cleanVersionLabel = newest.cleanVersionLabel,
            parsedVersionCode = newest.parsedVersionCode,
            releaseTitle = newest.releaseName ?: newest.tagName,
            releaseNotes = newest.releaseNotes,
            publishedAt = newest.publishedAt,
            downloadUrl = newest.apkDownloadUrl ?: newest.htmlUrl ?: RELEASES_URL,
            hasDirectApkAsset = !newest.apkDownloadUrl.isNullOrBlank(),
            apkSizeBytes = newest.apkSizeBytes,
            expectedApkSha256 = newest.expectedApkSha256,
            updateAvailable = updateAvailable,
            checkedRepos = TRACKED_REPOS,
            assetReady = newest.assetReady,
            workflowRunStatus = workflowRunStatus,
        )
    }

    internal fun fetchLatestWorkflowRunStatus(repoFullName: String, fetcher: GitHubApiFetcher): String? {
        val url = "https://api.github.com/repos/$repoFullName/actions/runs?per_page=1"
        val resp = runCatching { fetcher.get(url) }.getOrNull() ?: return null
        if (resp.code !in 200..299 || resp.body.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(resp.body)
            val runs = root.optJSONArray("workflow_runs") ?: return@runCatching null
            if (runs.length() == 0) return@runCatching null
            val first = runs.optJSONObject(0) ?: return@runCatching null
            val status = first.optString("status").trim()
            val conclusion = first.optString("conclusion").trim()
            when {
                status.equals("completed", ignoreCase = true) && conclusion.isNotBlank() -> conclusion.lowercase(Locale.US)
                status.isNotBlank() -> status.lowercase(Locale.US)
                else -> null
            }
        }.getOrNull()
    }

    internal fun parseReleaseJson(repoFullName: String, rawJson: String): RemoteReleaseCandidate? {
        return runCatching {
            val json = JSONObject(rawJson)
            if (json.optBoolean("draft", false)) return@runCatching null
            val tagName = json.optString("tag_name").trim().takeIf { it.isNotBlank() } ?: return@runCatching null
            val releaseName = json.optString("name").trim().takeIf { it.isNotBlank() }
            val body = json.optString("body").trim().takeIf { it.isNotBlank() }
            val publishedAt = json.optString("published_at").trim().takeIf { it.isNotBlank() }
            val htmlUrl = json.optString("html_url").trim().takeIf { it.isNotBlank() }

            var apkUrl: String? = null
            var apkName: String? = null
            var apkSize = 0L
            var assetDigest: String? = null
            var assetState: String? = null
            var sha256AssetUrl: String? = null

            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").trim()
                    if (apkUrl == null && name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url").trim().takeIf { it.isNotBlank() }
                        apkName = name
                        apkSize = asset.optLong("size", 0L)
                        assetDigest = asset.optString("digest").trim().takeIf { it.isNotBlank() }
                        assetState = asset.optString("state").trim().takeIf { it.isNotBlank() }
                    } else if (sha256AssetUrl == null && name.endsWith(".sha256", ignoreCase = true)) {
                        sha256AssetUrl = asset.optString("browser_download_url").trim().takeIf { it.isNotBlank() }
                    }
                }
            }

            val assetReady = !apkUrl.isNullOrBlank() &&
                apkSize > 0L &&
                (assetState.isNullOrBlank() || assetState.equals("uploaded", ignoreCase = true))

            RemoteReleaseCandidate(
                repoFullName = repoFullName,
                tagName = tagName,
                releaseName = releaseName,
                releaseNotes = body?.lineSequence()?.take(4)?.joinToString("\n"),
                publishedAt = publishedAt,
                parsedVersionCode = UpdateVersionComparator.extractVersionCode(tagName, releaseName, body),
                semverParts = UpdateVersionComparator.parseSemverParts(tagName),
                apkDownloadUrl = apkUrl,
                htmlUrl = htmlUrl,
                apkAssetName = apkName,
                apkSizeBytes = apkSize,
                expectedApkSha256 = UpdateVersionComparator.extractPublishedApkSha256(body, assetDigest),
                sha256AssetUrl = sha256AssetUrl,
                assetState = assetState,
                assetReady = assetReady,
            )
        }.getOrNull()
    }

    private val defaultFetcher = GitHubApiFetcher { urlString ->
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "USBSwitcher-Android/${BuildConfig.VERSION_NAME}")
        }
        try {
            val code = conn.responseCode
            val remaining = conn.getHeaderField("X-RateLimit-Remaining")?.toIntOrNull()
            val resetEpoch = conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }
            GitHubHttpResponse(
                code = code,
                body = if (code in 200..299) body else null,
                rateLimitRemaining = remaining,
                rateLimitResetEpochSec = resetEpoch,
                errorDetail = if (code !in 200..299) body?.take(200) else null,
            )
        } catch (e: Exception) {
            GitHubHttpResponse(
                code = -1,
                errorDetail = e.message ?: e::class.java.simpleName,
                isOfflineOrNetworkError = isNetworkException(e),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun isNetworkException(e: Throwable): Boolean =
        e is UnknownHostException ||
            e is ConnectException ||
            e is NoRouteToHostException ||
            e is SocketTimeoutException ||
            e is IOException
}

object ApkUpdateInstaller {

    const val UPDATE_CACHE_DIR_NAME = "apk_updates"

    fun updateCacheDir(context: Context): File = File(context.cacheDir, UPDATE_CACHE_DIR_NAME)

    private fun apkCacheDirs(context: Context): List<File> = buildList {
        add(updateCacheDir(context))
        add(File(context.filesDir, UPDATE_CACHE_DIR_NAME))
        context.externalCacheDir?.let { add(File(it, UPDATE_CACHE_DIR_NAME)) }
    }

    private fun rootStaleApkFiles(context: Context): List<File> = buildList {
        listOfNotNull(context.cacheDir, context.filesDir, context.externalCacheDir).forEach { root ->
            if (root.exists() && root.isDirectory) {
                root.listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".apk", ignoreCase = true)) {
                        add(f)
                    }
                }
            }
        }
    }

    fun getUpdateCacheSizeBytes(context: Context): Long {
        var total = 0L
        apkCacheDirs(context).forEach { dir ->
            if (dir.exists() && dir.isDirectory) {
                total += dir.walkTopDown()
                    .filter { it.isFile }
                    .sumOf { it.length().coerceAtLeast(0L) }
            }
        }
        rootStaleApkFiles(context).forEach { file ->
            total += file.length().coerceAtLeast(0L)
        }
        return total
    }

    /**
     * Deletes any cached update APK files in cacheDir/apk_updates, filesDir/apk_updates,
     * externalCacheDir/apk_updates, and stale *.apk files in those root dirs.
     */
    fun cleanupUpdateCacheWithReport(context: Context): CacheCleanupReport {
        val deletedNames = mutableListOf<String>()
        var freed = 0L
        apkCacheDirs(context).forEach { dir ->
            if (dir.exists() && dir.isDirectory) {
                dir.listFiles()?.forEach { child ->
                    freed += deleteRecursivelyAndCount(child, deletedNames)
                }
            }
        }
        rootStaleApkFiles(context).forEach { file ->
            val len = file.length().coerceAtLeast(0L)
            if (runCatching { file.delete() }.getOrDefault(false)) {
                freed += len
                deletedNames += file.name
            }
        }
        return CacheCleanupReport(deletedFiles = deletedNames, bytesFreed = freed)
    }

    fun cleanupUpdateCache(context: Context): Long =
        cleanupUpdateCacheWithReport(context).bytesFreed

    private fun deleteRecursivelyAndCount(target: File, deletedNames: MutableList<String>): Long {
        var bytes = 0L
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                bytes += deleteRecursivelyAndCount(child, deletedNames)
            }
            runCatching { target.delete() }
        } else if (target.isFile) {
            val len = target.length().coerceAtLeast(0L)
            if (runCatching { target.delete() }.getOrDefault(false)) {
                bytes += len
                deletedNames += target.name
            }
        }
        return bytes
    }

    fun formatCacheSizeBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe == 0L -> "0 B"
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
        }
    }

    suspend fun downloadApk(
        context: Context,
        downloadUrl: String,
        versionLabel: String,
        expectedSizeBytes: Long = 0L,
        expectedSha256: String? = null,
        onProgressPercent: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val dir = updateCacheDir(context).apply { mkdirs() }
        dir.listFiles()?.forEach { old ->
            if (old.isFile && old.name.endsWith(".apk", ignoreCase = true)) {
                old.delete()
            }
        }
        val safeTag = versionLabel.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "latest" }
        val outFile = File(dir, "USB-Switcher-$safeTag.apk")

        runCatching {
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 25_000
                setRequestProperty("User-Agent", "USBSwitcher-Android/${BuildConfig.VERSION_NAME}")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("APK download failed with HTTP $code")
                }
                val contentType = conn.contentType.orEmpty().lowercase(Locale.US)
                if (contentType.contains("text/html")) {
                    error("${ApkInstallVerifier.INCOMPLETE_DOWNLOAD_MESSAGE} (server returned HTML instead of APK)")
                }
                val totalBytes = if (conn.contentLengthLong > 0L) conn.contentLengthLong else expectedSizeBytes
                var downloaded = 0L
                val buf = ByteArray(16 * 1024)
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                onProgressPercent(pct)
                            }
                        }
                        output.flush()
                    }
                }
                val actualLen = outFile.length()
                if (!outFile.exists() || actualLen < 10_000L) {
                    error("${ApkInstallVerifier.INCOMPLETE_DOWNLOAD_MESSAGE} (got $actualLen B)")
                }
                if (expectedSizeBytes > 0L && actualLen != expectedSizeBytes) {
                    error("${ApkInstallVerifier.INCOMPLETE_DOWNLOAD_MESSAGE} (got $actualLen B, expected $expectedSizeBytes B)")
                }
                val zipCheck = ApkInstallVerifier.isValidZipApk(outFile)
                if (!zipCheck.valid) {
                    error(zipCheck.reason)
                }
                val normExpectedSha = ApkInstallVerifier.normalizeSha256Hex(expectedSha256)
                if (normExpectedSha != null) {
                    val actualSha = ApkInstallVerifier.computeFileSha256Hex(outFile)
                    if (actualSha == null || actualSha != normExpectedSha) {
                        error("${ApkInstallVerifier.INCOMPLETE_DOWNLOAD_MESSAGE} (SHA-256 mismatch)")
                    }
                }
                onProgressPercent(100)
                outFile
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            runCatching { if (outFile.exists()) outFile.delete() }
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
        } else {
            true
        }
    }

    suspend fun installViaPackageInstallerSession(
        context: Context,
        apkFile: File,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val packageInstaller = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL,
            ).apply {
                setAppPackageName(context.packageName)
                setSize(apkFile.length())
            }
            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)
            try {
                FileInputStream(apkFile).use { input ->
                    session.openWrite("base.apk", 0L, apkFile.length()).use { out ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                        session.fsync(out)
                    }
                }

                val callbackIntent = Intent(context, ApkInstallStatusReceiver::class.java).apply {
                    action = ApkInstallStatusReceiver.ACTION_INSTALL_STATUS
                }
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    flags,
                )
                session.commit(pendingIntent.intentSender)
                sessionId
            } catch (t: Throwable) {
                runCatching { session.abandon() }
                throw t
            } finally {
                runCatching { session.close() }
            }
        }
    }

    fun buildUnknownAppSourcesSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}

sealed interface GitHubUpdateOutcome {
    data class Success(
        val repoFullName: String,
        val remoteIdentifier: String,
        val releaseTag: String,
        val cleanVersionLabel: String,
        val parsedVersionCode: Int?,
        val releaseTitle: String?,
        val releaseNotes: String?,
        val publishedAt: String?,
        val downloadUrl: String,
        val hasDirectApkAsset: Boolean,
        val apkSizeBytes: Long,
        val expectedApkSha256: String?,
        val updateAvailable: Boolean,
        val checkedRepos: List<String>,
        val assetReady: Boolean = hasDirectApkAsset && apkSizeBytes > 0L,
        val workflowRunStatus: String? = null,
    ) : GitHubUpdateOutcome

    data class Error(
        val message: String,
        val errorKind: UpdateErrorKind = UpdateErrorKind.HTTP_ERROR,
        val httpStatusCode: Int? = null,
        val rateLimitRemaining: Int? = null,
    ) : GitHubUpdateOutcome
}

data class UpdateUiState(
    val autoCheckEnabled: Boolean = true,
    val isChecking: Boolean = false,
    val isDownloadingApk: Boolean = false,
    val isInstallingApk: Boolean = false,
    val downloadProgressPercent: Int = 0,
    val downloadedApkPath: String? = null,
    val needsUnknownSourcesPermission: Boolean = false,
    val updateAvailable: Boolean = false,
    val updatedToVersionLabel: String? = null,
    val sourceRepo: String? = null,
    val remoteIdentifier: String? = null,
    val releaseTag: String? = null,
    val cleanVersionLabel: String? = null,
    val parsedVersionCode: Int? = null,
    val commitShaShort: String? = null,
    val commitMessage: String? = null,
    val publishedAt: String? = null,
    val downloadUrl: String = GitHubRepoConfig.RELEASES_URL,
    val hasDirectApkAsset: Boolean = false,
    val apkSizeBytes: Long = 0L,
    val expectedApkSha256: String? = null,
    val errorKind: UpdateErrorKind = UpdateErrorKind.NONE,
    val lastHttpStatusCode: Int? = null,
    val rateLimitRemaining: Int? = null,
    val statusMessage: String? = null,
    val lastErrorWasManual: Boolean = false,
    val isNoticeDismissed: Boolean = false,
    val showUpdateDialog: Boolean = false,
    val preInstallVerification: PreInstallVerificationResult? = null,
    val lastInstallerStatusCode: Int? = null,
    val lastInstallerStatusMessage: String? = null,
    val installFailureReport: FailureDiagnosticsReport? = null,
    val updateCacheSizeBytes: Long = 0L,
    val assetReady: Boolean = true,
    val isUpdateComingSoon: Boolean = false,
    val comingSoonRetryCount: Int = 0,
    val comingSoonUntilMs: Long = 0L,
    val comingSoonRemainingSec: Long = 0L,
    val workflowRunStatus: String? = null,
    val certWarningMessage: String? = null,
)
