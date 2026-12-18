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

    data class Cancelled(val latestVersion: String?) : InstallUiState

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
}