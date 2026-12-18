package com.bbbond.dshapp.update

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

/** 安装包下载/校验/安装交接的状态，与版本检查状态分开显示。 */
sealed interface InstallUiState {
    data object Idle : InstallUiState

    data class Downloading(
        val latestVersion: String,
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : InstallUiState

    data class Verifying(val latestVersion: String) : InstallUiState

    data class ReadyToInstall(val latestVersion: String, val apkPath: String) : InstallUiState

    data class NeedPermission(val latestVersion: String) : InstallUiState

    data class Installing(val latestVersion: String) : InstallUiState

    data class Installed(val version: String) : InstallUiState

    data class Cancelled(
        val latestVersion: String?,
        val canRetryInstall: Boolean = false,
    ) : InstallUiState

    data class Failed(
        val latestVersion: String?,
        val kind: InstallFailureKind,
        val detail: String? = null,
        val retry: RetryKind? = null,
    ) : InstallUiState {
        val message: String get() = InstallFailures.message(kind, detail)
    }
}

enum class RetryKind { DOWNLOAD, INSTALL, PERMISSION }

/**
 * 是否允许为某个目标版本启动新的下载。终态 Installed 或 Failed(retry=null) 不能
 * 锁死后续版本的下载入口；同版本正在下载/等待安装/安装中时不重复下载。
 */
fun InstallUiState.canStartDownloadFor(targetVersion: String?): Boolean = when (this) {
    InstallUiState.Idle -> true
    is InstallUiState.Installed -> targetVersion != null && version != targetVersion
    is InstallUiState.Failed -> retry == null && targetVersion != null && latestVersion != targetVersion
    is InstallUiState.Cancelled -> !canRetryInstall
    is InstallUiState.Downloading,
    is InstallUiState.Verifying,
    is InstallUiState.ReadyToInstall,
    is InstallUiState.NeedPermission,
    is InstallUiState.Installing -> false
}

enum class InstallFailureKind {
    NETWORK,
    TIMEOUT,
    HTTP,
    TOO_LARGE,
    CHECKSUM,
    REDIRECT,
    DISK_FULL,
    IO,
    PREFLIGHT,
    PERMISSION,
    INSTALLER,
    BLOCKED,
    CROSS_CHANNEL,
    UNSUPPORTED_CHANNEL,
    CANCELLED,
}

object InstallFailures {
    fun message(kind: InstallFailureKind, detail: String? = null): String {
        val base = when (kind) {
            InstallFailureKind.NETWORK -> AppStrings.get(R.string.install_fail_network)
            InstallFailureKind.TIMEOUT -> AppStrings.get(R.string.install_fail_timeout)
            InstallFailureKind.HTTP -> AppStrings.get(R.string.install_fail_http)
            InstallFailureKind.TOO_LARGE -> AppStrings.get(R.string.install_fail_too_large)
            InstallFailureKind.CHECKSUM -> AppStrings.get(R.string.install_fail_checksum)
            InstallFailureKind.REDIRECT -> AppStrings.get(R.string.install_fail_redirect)
            InstallFailureKind.DISK_FULL -> AppStrings.get(R.string.install_fail_disk_full)
            InstallFailureKind.IO -> AppStrings.get(R.string.install_fail_io)
            InstallFailureKind.PREFLIGHT -> AppStrings.get(R.string.install_fail_preflight)
            InstallFailureKind.PERMISSION -> AppStrings.get(R.string.install_fail_permission)
            InstallFailureKind.INSTALLER -> AppStrings.get(R.string.install_fail_installer)
            InstallFailureKind.BLOCKED -> AppStrings.get(R.string.install_fail_blocked)
            InstallFailureKind.CROSS_CHANNEL -> AppStrings.get(R.string.install_fail_cross_channel)
            InstallFailureKind.UNSUPPORTED_CHANNEL -> AppStrings.get(R.string.install_fail_unsupported_channel)
            InstallFailureKind.CANCELLED -> AppStrings.get(R.string.install_fail_cancelled)
        }
        val detailText = detail?.trim()?.takeIf { it.isNotEmpty() } ?: return base
        return "$base ($detailText)"
    }

    fun preflightMessage(failure: ApkPreflight.Failure): String = when (failure) {
        ApkPreflight.Failure.INVALID_APK -> AppStrings.get(R.string.preflight_invalid_apk)
        ApkPreflight.Failure.PACKAGE_MISMATCH -> AppStrings.get(R.string.preflight_package_mismatch)
        ApkPreflight.Failure.SPLIT_APK -> AppStrings.get(R.string.preflight_split_apk)
        ApkPreflight.Failure.VERSION_NAME_MISMATCH -> AppStrings.get(R.string.preflight_version_name_mismatch)
        ApkPreflight.Failure.VERSION_NOT_NEWER -> AppStrings.get(R.string.preflight_version_not_newer)
        ApkPreflight.Failure.MIN_SDK_TOO_HIGH -> AppStrings.get(R.string.preflight_min_sdk_too_high)
        ApkPreflight.Failure.ABI_INCOMPATIBLE -> AppStrings.get(R.string.preflight_abi_incompatible)
        ApkPreflight.Failure.SIGNATURE_MISMATCH -> AppStrings.get(R.string.preflight_signature_mismatch)
        ApkPreflight.Failure.CROSS_CHANNEL_INSTALL -> AppStrings.get(R.string.preflight_cross_channel_install)
        ApkPreflight.Failure.DEBUG_OR_TEST_APK -> AppStrings.get(R.string.preflight_debug_or_test_apk)
    }
}

/** 安装结果的纯映射（供广播接收器与单测共用，不依赖 Android 框架常量）。 */
object InstallResultPolicy {
    const val STATUS_PENDING_USER_ACTION = -1
    const val STATUS_SUCCESS = 0
    const val STATUS_FAILURE = 1
    const val STATUS_FAILURE_BLOCKED = 2
    const val STATUS_FAILURE_ABORTED = 3
    const val STATUS_FAILURE_INVALID = 4
    const val STATUS_FAILURE_CONFLICT = 5
    const val STATUS_FAILURE_STORAGE = 6
    const val STATUS_FAILURE_INCOMPATIBLE = 7
    const val STATUS_FAILURE_TIMEOUT = 8

    private val TRUSTED_CONFIRMATION_PACKAGES = setOf(
        "android",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
    )

    sealed interface Outcome {
        data object PendingUserAction : Outcome
        data object Success : Outcome
        data class Failure(val kind: InstallFailureKind, val cancelled: Boolean = false) : Outcome
    }

    fun outcomeFor(status: Int): Outcome = when (status) {
        STATUS_PENDING_USER_ACTION -> Outcome.PendingUserAction
        STATUS_SUCCESS -> Outcome.Success
        STATUS_FAILURE_BLOCKED -> Outcome.Failure(InstallFailureKind.BLOCKED)
        STATUS_FAILURE_ABORTED -> Outcome.Failure(InstallFailureKind.CANCELLED, cancelled = true)
        STATUS_FAILURE_STORAGE -> Outcome.Failure(InstallFailureKind.DISK_FULL)
        STATUS_FAILURE_TIMEOUT -> Outcome.Failure(InstallFailureKind.TIMEOUT)
        else -> Outcome.Failure(InstallFailureKind.INSTALLER)
    }

    /** 安装结果必须绑定到待安装记录里的 session；缺失或任一提供的身份不匹配都拒绝。 */
    fun matchesSession(pendingSessionId: Int?, systemSessionId: Int, appSessionId: Int): Boolean {
        if (pendingSessionId == null) return false
        val systemProvided = systemSessionId >= 0
        val appProvided = appSessionId >= 0
        if (!systemProvided && !appProvided) return false
        if (systemProvided && systemSessionId != pendingSessionId) return false
        if (appProvided && appSessionId != pendingSessionId) return false
        return true
    }

    /** 仅允许打开系统安装器/权限控制器包返回的确认界面。 */
    fun isTrustedConfirmationPackage(packageName: String?): Boolean =
        packageName != null && packageName in TRUSTED_CONFIRMATION_PACKAGES
}