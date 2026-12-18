package com.example.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.StatFs
import androidx.core.content.pm.PackageInfoCompat
import com.example.usb.CauseLikelihood
import com.example.usb.DiagnosedCause
import com.example.usb.FailureDiagnosticsReport
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

data class PreInstallCheckItem(
    val id: String,
    val label: String,
    val passed: Boolean,
    val detail: String,
)

data class ParsedApkMetadata(
    val packageName: String?,
    val versionCode: Long?,
    val versionName: String?,
    val signingCertSha256: Set<String>,
)

data class PreInstallVerificationResult(
    val passed: Boolean,
    val checks: List<PreInstallCheckItem>,
    val firstFailureMessage: String?,
    val failingCheckId: String? = null,
    val canRequestPackageInstalls: Boolean = true,
    val signingKeyMismatch: Boolean = false,
    val installedCertSha256: Set<String> = emptySet(),
    val downloadedCertSha256: Set<String> = emptySet(),
    val actualSizeBytes: Long = 0L,
    val expectedSizeBytes: Long = 0L,
    val actualApkSha256: String? = null,
    val expectedApkSha256: String? = null,
    val installedVersionCode: Long = 0L,
    val downloadedVersionCode: Long? = null,
    val availableStorageBytes: Long? = null,
    val requiredStorageBytes: Long = 0L,
)

data class SignatureComparisonResult(
    val matches: Boolean,
    val mismatchDetected: Boolean,
    val installedFingerprints: Set<String>,
    val downloadedFingerprints: Set<String>,
    val message: String,
)

object ApkInstallVerifier {

    const val DIFFERENT_SIGNING_KEY_MESSAGE =
        "Signed with a different key. Uninstall once, then install; later updates work in-app"

    fun normalizeSha256Hex(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("sha256:")
            .removePrefix("SHA256:")
            .replace(":", "")
            .replace(" ", "")
            .lowercase(Locale.US)
        return cleaned.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    }

    fun formatColonFingerprint(hex64OrRaw: String): String {
        val hex = hex64OrRaw.replace(":", "").replace(" ", "").uppercase(Locale.US)
        if (hex.length != 64) return hex
        return hex.chunked(2).joinToString(":")
    }

    fun computeFileSha256Hex(file: File): String? {
        if (!file.isFile) return null
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            md.digest().joinToString("") { "%02x".format(Locale.US, it) }
        }.getOrNull()
    }

    fun sha256CertFingerprint(certBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
        return digest.joinToString(":") { "%02X".format(Locale.US, it) }
    }

    fun compareSigningCertificates(
        installedCertsRaw: Set<String>,
        downloadedCertsRaw: Set<String>,
    ): SignatureComparisonResult {
        val installedNorm = installedCertsRaw.mapNotNull { normalizeSha256Hex(it) }.map { formatColonFingerprint(it) }.toSet()
        val downloadedNorm = downloadedCertsRaw.mapNotNull { normalizeSha256Hex(it) }.map { formatColonFingerprint(it) }.toSet()

        if (downloadedNorm.isEmpty()) {
            return SignatureComparisonResult(
                matches = false,
                mismatchDetected = false,
                installedFingerprints = installedNorm,
                downloadedFingerprints = emptySet(),
                message = "Downloaded APK has no readable signing certificate.",
            )
        }
        if (installedNorm.isEmpty()) {
            return SignatureComparisonResult(
                matches = false,
                mismatchDetected = false,
                installedFingerprints = emptySet(),
                downloadedFingerprints = downloadedNorm,
                message = "Could not read signing certificate of the installed app.",
            )
        }
        val overlap = installedNorm.intersect(downloadedNorm)
        return if (overlap.isNotEmpty()) {
            SignatureComparisonResult(
                matches = true,
                mismatchDetected = false,
                installedFingerprints = installedNorm,
                downloadedFingerprints = downloadedNorm,
                message = "Signing certificate matches (${overlap.first()}).",
            )
        } else {
            SignatureComparisonResult(
                matches = false,
                mismatchDetected = true,
                installedFingerprints = installedNorm,
                downloadedFingerprints = downloadedNorm,
                message = DIFFERENT_SIGNING_KEY_MESSAGE,
            )
        }
    }

    @Suppress("DEPRECATION")
    fun extractSignaturesFromPackageInfo(pkgInfo: PackageInfo?): Set<String> {
        if (pkgInfo == null) return emptySet()
        val sigs: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            val arr = signingInfo?.apkContentsSigners ?: signingInfo?.signingCertificateHistory
            arr?.toList().orEmpty()
        } else {
            pkgInfo.signatures?.toList().orEmpty()
        }
        return sigs.map { sha256CertFingerprint(it.toByteArray()) }.toSet()
    }

    @Suppress("DEPRECATION")
    fun readInstalledSigningCerts(context: Context): Set<String> {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
        return extractSignaturesFromPackageInfo(info)
    }

    @Suppress("DEPRECATION")
    fun readApkArchiveMetadata(context: Context, apkFile: File): ParsedApkMetadata? {
        if (!apkFile.isFile) return null
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA
        } else {
            PackageManager.GET_SIGNATURES or PackageManager.GET_META_DATA
        }
        val archiveInfo = runCatching {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }.getOrNull() ?: return null

        val certs = extractSignaturesFromPackageInfo(archiveInfo)
        val vCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        return ParsedApkMetadata(
            packageName = archiveInfo.packageName,
            versionCode = vCode,
            versionName = archiveInfo.versionName,
            signingCertSha256 = certs,
        )
    }

    fun readAvailableInternalStorageBytes(context: Context): Long? {
        return runCatching {
            StatFs(context.filesDir.absolutePath).availableBytes
        }.getOrNull()
    }

    fun verifyPreInstall(
        context: Context,
        apkFile: File,
        expectedAssetSizeBytes: Long,
        expectedSha256: String?,
        installedPackageName: String = context.packageName,
        installedVersionCode: Long,
        installedCerts: Set<String> = readInstalledSigningCerts(context),
        archiveMetadata: ParsedApkMetadata? = readApkArchiveMetadata(context, apkFile),
        availableStorageBytes: Long? = readAvailableInternalStorageBytes(context),
        canRequestPackageInstalls: Boolean = ApkUpdateInstaller.canRequestPackageInstalls(context),
    ): PreInstallVerificationResult {
        val checks = mutableListOf<PreInstallCheckItem>()
        val actualSize = if (apkFile.isFile) apkFile.length() else 0L

        // 1. Unknown-sources permission (checked first, surfaced ONLY when literally false)
        checks += PreInstallCheckItem(
            id = "unknown_sources",
            label = "Install unknown apps permission",
            passed = canRequestPackageInstalls,
            detail = if (canRequestPackageInstalls) {
                "Permission granted (canRequestPackageInstalls=true)"
            } else {
                "Permission denied (canRequestPackageInstalls=false)"
            },
        )

        // 2. Downloaded file size == published release asset size
        val sizePassed = apkFile.isFile && actualSize > 0L &&
            (expectedAssetSizeBytes <= 0L || actualSize == expectedAssetSizeBytes)
        val sizeDetail = when {
            !apkFile.isFile -> "Downloaded APK file missing on disk"
            expectedAssetSizeBytes > 0L && actualSize != expectedAssetSizeBytes ->
                "File size check failed: downloaded $actualSize B != published $expectedAssetSizeBytes B"
            expectedAssetSizeBytes > 0L -> "Matched published asset size ($actualSize B)"
            else -> "Downloaded APK size: $actualSize B"
        }
        checks += PreInstallCheckItem(
            id = "file_size",
            label = "Downloaded file size",
            passed = sizePassed,
            detail = sizeDetail,
        )

        // 3. Published SHA-256 checksum (if published on release)
        val normalizedExpectedSha = normalizeSha256Hex(expectedSha256)
        val actualSha = computeFileSha256Hex(apkFile)
        val shaPassed = normalizedExpectedSha == null || (actualSha != null && actualSha == normalizedExpectedSha)
        val shaDetail = when {
            normalizedExpectedSha == null -> "No SHA-256 published with release (skipped)"
            actualSha == null -> "SHA-256 check failed: could not hash downloaded APK"
            actualSha == normalizedExpectedSha -> "SHA-256 matched (${actualSha.take(12)}...)"
            else -> "SHA-256 checksum mismatch: got ${actualSha.take(12)}..., expected ${normalizedExpectedSha.take(12)}..."
        }
        checks += PreInstallCheckItem(
            id = "sha256",
            label = "Published SHA-256 checksum",
            passed = shaPassed,
            detail = shaDetail,
        )

        // 4. Signing certificate comparison (installed vs downloaded APK)
        val certCompare = compareSigningCertificates(
            installedCertsRaw = installedCerts,
            downloadedCertsRaw = archiveMetadata?.signingCertSha256.orEmpty(),
        )
        val certPassed = archiveMetadata != null && !certCompare.mismatchDetected &&
            (certCompare.matches || installedCerts.isEmpty())
        val certDetail = when {
            archiveMetadata == null -> "Could not parse downloaded APK package or certificate"
            !archiveMetadata.packageName.isNullOrBlank() && archiveMetadata.packageName != installedPackageName ->
                "Package ID conflict: APK is ${archiveMetadata.packageName}, installed is $installedPackageName"
            else -> certCompare.message
        }
        val packageIdMismatch = archiveMetadata?.packageName != null &&
            archiveMetadata.packageName != installedPackageName
        checks += PreInstallCheckItem(
            id = "signing_cert",
            label = "Signing key verification",
            passed = certPassed && !packageIdMismatch,
            detail = certDetail,
        )

        // 5. Version code strictly higher than installed
        val dlCode = archiveMetadata?.versionCode
        val versionPassed = dlCode != null && dlCode > installedVersionCode
        val versionDetail = when {
            dlCode == null -> "Could not read downloaded APK versionCode"
            dlCode <= installedVersionCode ->
                "Version check failed: downloaded versionCode ($dlCode) <= installed ($installedVersionCode)"
            else -> "Downloaded versionCode ($dlCode) > installed ($installedVersionCode)"
        }
        checks += PreInstallCheckItem(
            id = "version_code",
            label = "Version code check",
            passed = versionPassed,
            detail = versionDetail,
        )

        // 6. Free storage check (needs >= max(2 * apkSize + 16 MB, 32 MB))
        val requiredBytes = maxOf(actualSize * 2L + 16L * 1024L * 1024L, 32L * 1024L * 1024L)
        val storagePassed = availableStorageBytes == null || availableStorageBytes >= requiredBytes
        val storageDetail = if (availableStorageBytes == null) {
            "Storage check skipped (unavailable)"
        } else if (storagePassed) {
            "Free storage: ${formatMb(availableStorageBytes)} (need ~${formatMb(requiredBytes)})"
        } else {
            "Insufficient free storage: ${formatMb(availableStorageBytes)} available, need ~${formatMb(requiredBytes)}"
        }
        checks += PreInstallCheckItem(
            id = "free_storage",
            label = "Free storage space",
            passed = storagePassed,
            detail = storageDetail,
        )

        val firstFailed = checks.firstOrNull { !it.passed }
        return PreInstallVerificationResult(
            passed = firstFailed == null,
            checks = checks,
            firstFailureMessage = firstFailed?.detail,
            failingCheckId = firstFailed?.id,
            canRequestPackageInstalls = canRequestPackageInstalls,
            signingKeyMismatch = certCompare.mismatchDetected,
            installedCertSha256 = certCompare.installedFingerprints,
            downloadedCertSha256 = certCompare.downloadedFingerprints,
            actualSizeBytes = actualSize,
            expectedSizeBytes = expectedAssetSizeBytes,
            actualApkSha256 = actualSha,
            expectedApkSha256 = normalizedExpectedSha,
            installedVersionCode = installedVersionCode,
            downloadedVersionCode = dlCode,
            availableStorageBytes = availableStorageBytes,
            requiredStorageBytes = requiredBytes,
        )
    }

    private fun formatMb(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

object ApkInstallDiagnostics {

    fun parsePackageInstallerStatusName(status: Int): String = when (status) {
        PackageInstaller.STATUS_SUCCESS -> "STATUS_SUCCESS"
        PackageInstaller.STATUS_PENDING_USER_ACTION -> "STATUS_PENDING_USER_ACTION"
        PackageInstaller.STATUS_FAILURE -> "STATUS_FAILURE"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "STATUS_FAILURE_BLOCKED"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "STATUS_FAILURE_ABORTED"
        PackageInstaller.STATUS_FAILURE_INVALID -> "STATUS_FAILURE_INVALID"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "STATUS_FAILURE_CONFLICT"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "STATUS_FAILURE_STORAGE"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "STATUS_FAILURE_INCOMPATIBLE"
        else -> "STATUS_UNKNOWN($status)"
    }

    fun analyzeInstallFailure(
        preCheck: PreInstallVerificationResult?,
        installerStatus: Int?,
        installerStatusMessage: String?,
        canRequestPackageInstalls: Boolean,
        fallbackErrorText: String? = null,
    ): FailureDiagnosticsReport {
        val statusName = installerStatus?.let { parsePackageInstallerStatusName(it) }
        val msgLower = installerStatusMessage.orEmpty().lowercase(Locale.US)
        val errLower = fallbackErrorText.orEmpty().lowercase(Locale.US)
        val combinedLower = "$msgLower\n$errLower"
        val causes = mutableListOf<DiagnosedCause>()

        // 1. Unknown-sources permission: ONLY when canRequestPackageInstalls() == false
        if (!canRequestPackageInstalls) {
            causes += DiagnosedCause(
                id = "apk_install_permission",
                title = "Unknown sources install permission is disabled",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 95,
                suggestedFix = "Tap 'Allow Install Apps' to enable 'Install unknown apps' for USB Switcher, then tap Install APK again.",
                evidence = listOf("canRequestPackageInstalls() == false"),
            )
        }

        // 2. Signing certificate mismatch
        val conflictMentionsCert = installerStatus == PackageInstaller.STATUS_FAILURE_CONFLICT &&
            (combinedLower.contains("sign") ||
                combinedLower.contains("cert") ||
                combinedLower.contains("incompat") ||
                combinedLower.contains("update_incompatible") ||
                combinedLower.contains("key"))
        if (preCheck?.signingKeyMismatch == true || conflictMentionsCert || combinedLower.contains("different key")) {
            val ev = buildList {
                if (preCheck?.installedCertSha256?.isNotEmpty() == true) {
                    add("Installed cert: ${preCheck.installedCertSha256.first().take(23)}...")
                }
                if (preCheck?.downloadedCertSha256?.isNotEmpty() == true) {
                    add("APK cert: ${preCheck.downloadedCertSha256.first().take(23)}...")
                }
                if (statusName != null) add("PackageInstaller: $statusName")
                if (!installerStatusMessage.isNullOrBlank()) add(installerStatusMessage)
            }
            causes += DiagnosedCause(
                id = "apk_signing_key_mismatch",
                title = ApkInstallVerifier.DIFFERENT_SIGNING_KEY_MESSAGE,
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 98,
                suggestedFix = "Uninstall the current USB Switcher app once and install the downloaded APK; future updates from tohid2025-cell/Wifi- will install in-app.",
                evidence = ev.ifEmpty { listOf("APK signature differs from installed package") },
            )
        } else if (installerStatus == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            val isDowngrade = combinedLower.contains("downgrade") ||
                (preCheck?.downloadedVersionCode != null && preCheck.downloadedVersionCode <= preCheck.installedVersionCode)
            if (isDowngrade) {
                causes += DiagnosedCause(
                    id = "apk_version_downgrade",
                    title = "APK versionCode is not newer than the installed build",
                    likelihood = CauseLikelihood.HIGH,
                    likelihoodScore = 90,
                    suggestedFix = "Install only a higher versionCode release, or uninstall the current build first.",
                    evidence = listOfNotNull(
                        statusName?.let { "PackageInstaller: $it" },
                        installerStatusMessage?.takeIf { it.isNotBlank() },
                        preCheck?.downloadedVersionCode?.let { "APK code=$it <= installed code=${preCheck.installedVersionCode}" },
                    ),
                )
            } else {
                causes += DiagnosedCause(
                    id = "apk_package_conflict",
                    title = "Package conflict with currently installed build (often different signing key or conflicting signature)",
                    likelihood = CauseLikelihood.HIGH,
                    likelihoodScore = 88,
                    suggestedFix = "If this is your first install after the v1.42 keystore change, uninstall USB Switcher once and install again.",
                    evidence = listOfNotNull(
                        "PackageInstaller: $statusName",
                        installerStatusMessage?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }

        // 3. Version check failure from pre-check or message
        if ((preCheck?.downloadedVersionCode != null && preCheck.downloadedVersionCode <= preCheck.installedVersionCode) ||
            combinedLower.contains("downgrade")
        ) {
            causes += DiagnosedCause(
                id = "apk_version_not_newer",
                title = "Downloaded APK version is older or equal to installed version",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 90,
                suggestedFix = "Recheck GitHub Releases on tohid2025-cell/Wifi- for a newer versionCode.",
                evidence = listOfNotNull(
                    preCheck?.downloadedVersionCode?.let {
                        "Downloaded versionCode=$it <= installed ${preCheck.installedVersionCode}"
                    },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 4. Corrupt / size / SHA-256 / invalid APK
        val sizeFailed = preCheck?.checks?.firstOrNull { it.id == "file_size" && !it.passed }
        val shaFailed = preCheck?.checks?.firstOrNull { it.id == "sha256" && !it.passed }
        if (sizeFailed != null || shaFailed != null || installerStatus == PackageInstaller.STATUS_FAILURE_INVALID ||
            combinedLower.contains("parse") || combinedLower.contains("corrupt") || combinedLower.contains("invalid")
        ) {
            causes += DiagnosedCause(
                id = "apk_corrupt_or_invalid",
                title = "Downloaded APK is invalid, truncated, or failed hash verification",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 86,
                suggestedFix = "Tap 'Download & Install' again over a stable connection to fetch a fresh APK.",
                evidence = listOfNotNull(
                    sizeFailed?.detail,
                    shaFailed?.detail,
                    statusName?.takeIf { installerStatus == PackageInstaller.STATUS_FAILURE_INVALID }?.let { "PackageInstaller: $it" },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 5. Storage failure
        val storageFailed = preCheck?.checks?.firstOrNull { it.id == "free_storage" && !it.passed }
        if (storageFailed != null || installerStatus == PackageInstaller.STATUS_FAILURE_STORAGE || combinedLower.contains("storage")) {
            causes += DiagnosedCause(
                id = "apk_insufficient_storage",
                title = "Not enough free internal storage to install APK",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 84,
                suggestedFix = "Free at least 50 MB on internal storage and retry the install.",
                evidence = listOfNotNull(
                    storageFailed?.detail,
                    statusName?.takeIf { installerStatus == PackageInstaller.STATUS_FAILURE_STORAGE }?.let { "PackageInstaller: $it" },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 6. Incompatible device / SDK / ABI
        if (installerStatus == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || combinedLower.contains("incompatible") || combinedLower.contains("abi")) {
            causes += DiagnosedCause(
                id = "apk_incompatible_device",
                title = "APK is incompatible with this Android version, ABI, or device",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 82,
                suggestedFix = "Confirm Android 7.0+ and check release notes for supported device architectures.",
                evidence = listOfNotNull(
                    statusName?.let { "PackageInstaller: $it" },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 7. Blocked by Android policy / Play Protect / Device Owner
        if (installerStatus == PackageInstaller.STATUS_FAILURE_BLOCKED || combinedLower.contains("blocked")) {
            causes += DiagnosedCause(
                id = "apk_install_blocked",
                title = "Installation was blocked by Android security or device policy",
                likelihood = CauseLikelihood.HIGH,
                likelihoodScore = 80,
                suggestedFix = "Review any Play Protect or MDM prompt, or install via 'Open Release in Browser'.",
                evidence = listOfNotNull(
                    statusName?.let { "PackageInstaller: $it" },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 8. Aborted by user or installer dialog dismissed
        if (installerStatus == PackageInstaller.STATUS_FAILURE_ABORTED || combinedLower.contains("abort") || combinedLower.contains("cancel")) {
            causes += DiagnosedCause(
                id = "apk_install_aborted",
                title = "Installation was cancelled before completion",
                likelihood = CauseLikelihood.MEDIUM,
                likelihoodScore = 50,
                suggestedFix = "Tap 'Install APK' and confirm Update on the Android system prompt.",
                evidence = listOfNotNull(
                    statusName?.let { "PackageInstaller: $it" },
                    installerStatusMessage?.takeIf { it.isNotBlank() },
                ),
            )
        }

        // 9. Generic STATUS_FAILURE / fallback
        if (causes.isEmpty()) {
            val detail = installerStatusMessage?.takeIf { it.isNotBlank() }
                ?: preCheck?.firstFailureMessage
                ?: fallbackErrorText
                ?: "Unknown PackageInstaller failure"
            causes += DiagnosedCause(
                id = "apk_installer_failure",
                title = "Android PackageInstaller returned ${statusName ?: "an error"}",
                likelihood = CauseLikelihood.MEDIUM,
                likelihoodScore = 55,
                suggestedFix = "Retry installation, verify signing key SHA-256 on tohid2025-cell/Wifi-, or open the release in browser.",
                evidence = listOf(detail),
            )
        }

        val ranked = causes
            .distinctBy { it.id }
            .sortedWith(compareByDescending<DiagnosedCause> { it.likelihoodScore }.thenBy { it.id })

        val summaryLine = buildList {
            add("canRequestPackageInstalls=$canRequestPackageInstalls")
            statusName?.let { add("status=$it") }
            preCheck?.actualSizeBytes?.takeIf { it > 0L }?.let { add("apkBytes=$it") }
            preCheck?.downloadedVersionCode?.let { add("apkCode=$it") }
        }.joinToString(", ")

        val headlineError = when {
            preCheck?.firstFailureMessage != null -> preCheck.firstFailureMessage
            !installerStatusMessage.isNullOrBlank() && statusName != null -> "$statusName: $installerStatusMessage"
            statusName != null -> "PackageInstaller failed ($statusName)"
            !fallbackErrorText.isNullOrBlank() -> fallbackErrorText
            else -> "APK installation failed"
        }

        return FailureDiagnosticsReport(
            failingItem = "APK Update Install",
            errorText = headlineError,
            registerCounterSummary = summaryLine,
            rankedCauses = ranked,
        )
    }
}
