package com.bbbond.dshapp.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 安装前预检：包名、单 APK、签名/轮换谱系、ABI、minSdk、版本名称与严格递增的
 * longVersionCode。纯决策逻辑可在 JVM 单测；系统安装结果仍是最终依据。
 */
object ApkPreflight {
    data class InstalledAppInfo(
        val packageName: String,
        val versionName: String?,
        val longVersionCode: Long,
        val signerDigests: Set<String>,
        val signerHistoryDigests: Set<String> = signerDigests,
        val supportedAbis: List<String>,
        val installerPackageName: String? = null,
    )

    data class CandidateApkInfo(
        val packageName: String,
        val versionName: String?,
        val longVersionCode: Long,
        val minSdk: Int,
        val signerDigests: Set<String>,
        val signerHistoryDigests: Set<String> = signerDigests,
        val abis: List<String>,
        val singleApk: Boolean,
        val hasPastSigningCertificates: Boolean = false,
        val debuggable: Boolean = false,
        val testOnly: Boolean = false,
    )

    enum class Failure {
        INVALID_APK,
        PACKAGE_MISMATCH,
        SPLIT_APK,
        VERSION_NAME_MISMATCH,
        VERSION_NOT_NEWER,
        MIN_SDK_TOO_HIGH,
        ABI_INCOMPATIBLE,
        SIGNATURE_MISMATCH,
        CROSS_CHANNEL_INSTALL,
        DEBUG_OR_TEST_APK,
    }

    sealed interface Result {
        data object Compatible : Result
        data class Rejected(val failure: Failure) : Result
    }

    fun evaluate(
        candidate: CandidateApkInfo,
        installed: InstalledAppInfo,
        deviceSdk: Int,
        expectedVersionName: String?,
        channel: UpdateChannel = UpdateChannel.GitHub,
    ): Result {
        if (candidate.signersEmpty()) return Result.Rejected(Failure.INVALID_APK)
        if (installed.signerDigests.isEmpty()) return Result.Rejected(Failure.INVALID_APK)
        if (candidate.packageName != installed.packageName) return Result.Rejected(Failure.PACKAGE_MISMATCH)
        if (channel == UpdateChannel.GitHub && installed.installerPackageName == "com.android.vending") {
            return Result.Rejected(Failure.CROSS_CHANNEL_INSTALL)
        }
        if (candidate.debuggable || candidate.testOnly) {
            return Result.Rejected(Failure.DEBUG_OR_TEST_APK)
        }
        if (!candidate.singleApk) return Result.Rejected(Failure.SPLIT_APK)
        if (expectedVersionName != null) {
            val expected = expectedVersionName.trim().removePrefix("v").removePrefix("V")
            if (candidate.versionName?.trim() != expected) {
                return Result.Rejected(Failure.VERSION_NAME_MISMATCH)
            }
        }
        if (candidate.longVersionCode <= installed.longVersionCode) {
            return Result.Rejected(Failure.VERSION_NOT_NEWER)
        }
        if (candidate.minSdk > deviceSdk) return Result.Rejected(Failure.MIN_SDK_TOO_HIGH)
        if (candidate.abis.isNotEmpty() && candidate.abis.none { it in installed.supportedAbis }) {
            return Result.Rejected(Failure.ABI_INCOMPATIBLE)
        }
        val exactSigners = candidate.signerDigests == installed.signerDigests
        val rotationLineage = candidate.hasPastSigningCertificates &&
            candidate.signerDigests.isNotEmpty() &&
            installed.signerDigests.all { it in candidate.signerHistoryDigests } &&
            candidate.signerDigests.all { it in candidate.signerHistoryDigests }
        if (!exactSigners && !rotationLineage) {
            return Result.Rejected(Failure.SIGNATURE_MISMATCH)
        }
        return Result.Compatible
    }

    private data class SigningDigests(
        val current: Set<String>,
        val history: Set<String>,
        val hasPast: Boolean,
    )

    private fun CandidateApkInfo.signersEmpty(): Boolean = signerDigests.isEmpty()

    fun inspectInstalled(context: Context): InstalledAppInfo? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, signingFlags()) ?: return null
        val signing = signatureDigests(info)
        InstalledAppInfo(
            packageName = info.packageName,
            versionName = info.versionName,
            longVersionCode = PackageInfoCompat.getLongVersionCode(info),
            signerDigests = signing.current,
            signerHistoryDigests = signing.history,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            installerPackageName = installerPackageName(context),
        )
    }.getOrNull()

    fun inspectApk(context: Context, apk: File): CandidateApkInfo? = runCatching {
        if (!apk.isFile || apk.length() <= 0L) return null
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags()) ?: return null
        val application = info.applicationInfo ?: return null
        val signing = signatureDigests(info)
        CandidateApkInfo(
            packageName = info.packageName,
            versionName = info.versionName,
            longVersionCode = PackageInfoCompat.getLongVersionCode(info),
            minSdk = application.minSdkVersion.takeIf { it > 0 } ?: 1,
            signerDigests = signing.current,
            signerHistoryDigests = signing.history,
            abis = apkAbis(apk),
            singleApk = info.splitNames.isNullOrEmpty() && application.splitSourceDirs.isNullOrEmpty(),
            hasPastSigningCertificates = signing.hasPast,
            debuggable = (application.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            testOnly = (application.flags and android.content.pm.ApplicationInfo.FLAG_TEST_ONLY) != 0,
        )
    }.getOrNull()

    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

    private fun signatureDigests(info: PackageInfo): SigningDigests {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo
                ?: return SigningDigests(emptySet(), emptySet(), false)
            val current = signing.apkContentsSigners.orEmpty().map { digest(it) }.toSet()
            val hasPast = signing.hasPastSigningCertificates()
            val history = if (hasPast) {
                signing.signingCertificateHistory.orEmpty().map { digest(it) }.toSet() + current
            } else {
                current
            }
            return SigningDigests(current, history, hasPast)
        }
        @Suppress("DEPRECATION")
        val current = info.signatures.orEmpty().map { digest(it) }.toSet()
        return SigningDigests(current, current, false)
    }

    private fun digest(signature: Signature): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun apkAbis(apk: File): List<String> = runCatching {
        ZipFile(apk).use { zip ->
            zip.entries().asSequence()
                .mapNotNull { entry ->
                    val parts = entry.name.split('/')
                    if (parts.size >= 3 && parts[0] == "lib" && parts[1].isNotEmpty() && parts.last().endsWith(".so")) {
                        parts[1]
                    } else null
                }
                .distinct()
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun installerPackageName(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()
}