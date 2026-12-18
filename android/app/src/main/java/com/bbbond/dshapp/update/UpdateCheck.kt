package com.bbbond.dshapp.update

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 检查更新的失败分类；具体文案集中在 [UpdateFailures]，避免 UI 里散落分支。 */
enum class UpdateFailureKind {
    NETWORK,
    TIMEOUT,
    RATE_LIMITED,
    NOT_FOUND,
    SERVER,
    HTTP_ERROR,
    PARSE,
    INVALID_CURRENT_VERSION,
    UNKNOWN,
}

/** 一次检查的纯逻辑结果（不依赖 Android/网络，可在 JVM 单测里断言）。 */
sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String) : UpdateCheckResult

    data class UpdateAvailable(
        val currentVersion: String,
        val latestVersion: String,
        val releaseUrl: String,
        val download: DownloadTarget,
    ) : UpdateCheckResult

    data class Failed(
        val kind: UpdateFailureKind,
        val status: Int? = null,
        val detail: String? = null,
    ) : UpdateCheckResult
}

object UpdateCheck {
    /**
     * 本机 versionName 解析失败、tag 不是 semver、或 `latest <= current` 都不提示更新；
     * 只有 `latest > current` 才返回 [UpdateCheckResult.UpdateAvailable]。
     */
    fun evaluate(currentVersionName: String?, release: ReleaseInfo): UpdateCheckResult {
        val current = Semver.parse(currentVersionName)
            ?: return UpdateCheckResult.Failed(UpdateFailureKind.INVALID_CURRENT_VERSION)
        val latestText = ReleaseTags.version(release.tagName)
            ?: return UpdateCheckResult.Failed(
                UpdateFailureKind.PARSE,
                detail = AppStrings.get(R.string.update_check_unrecognized_version_s, release.tagName.take(40)),
            )
        val latest = Semver.parse(latestText)
            ?: return UpdateCheckResult.Failed(
                UpdateFailureKind.PARSE,
                detail = AppStrings.get(R.string.update_check_unrecognized_version_s, release.tagName.take(40)),
            )
        if (latest <= current) return UpdateCheckResult.UpToDate(current.display())
        if (!ReleaseAssets.isTrustedReleasePage(release.htmlUrl, release.tagName)) {
            return UpdateCheckResult.Failed(
                UpdateFailureKind.PARSE,
                detail = AppStrings.get(R.string.release_redirect_location_is_not_a_release_tag_page),
            )
        }
        return UpdateCheckResult.UpdateAvailable(
            currentVersion = current.display(),
            latestVersion = latest.display(),
            releaseUrl = release.htmlUrl,
            download = ReleaseAssets.downloadTarget(release),
        )
    }
}

/** 失败分类与中文文案的映射；不含 Android 依赖，可直接单测。 */
object UpdateFailures {
    fun fromHttpStatus(status: Int): UpdateFailureKind = when {
        status == 403 || status == 429 -> UpdateFailureKind.RATE_LIMITED
        status == 404 || status == 410 -> UpdateFailureKind.NOT_FOUND
        status in 500..599 -> UpdateFailureKind.SERVER
        else -> UpdateFailureKind.HTTP_ERROR
    }

    fun fromException(error: Throwable): UpdateFailureKind = when (error) {
        is SocketTimeoutException -> UpdateFailureKind.TIMEOUT
        is UnknownHostException, is ConnectException, is IOException -> UpdateFailureKind.NETWORK
        else -> UpdateFailureKind.UNKNOWN
    }

    fun message(kind: UpdateFailureKind, status: Int? = null, detail: String? = null): String = when (kind) {
        UpdateFailureKind.NETWORK -> AppStrings.get(R.string.update_check_cannot_connect_to_github_check_your_network)
        UpdateFailureKind.TIMEOUT -> AppStrings.get(R.string.update_check_the_connection_to_github_timed_out_check)
        UpdateFailureKind.RATE_LIMITED -> when (status) {
            429 -> AppStrings.get(R.string.update_check_too_many_requests_to_github_http_please)
            else -> AppStrings.get(R.string.update_check_github_temporarily_limited_requests_http_please_try)
        }
        UpdateFailureKind.NOT_FOUND -> AppStrings.get(R.string.update_check_no_stable_release_is_available_to_download)
        UpdateFailureKind.SERVER -> AppStrings.get(R.string.update_check_github_is_temporarily_unavailable_http_s_please, status ?: 500)
        UpdateFailureKind.HTTP_ERROR -> AppStrings.get(R.string.update_check_github_returned_an_unexpected_status_http_s, status ?: -1)
        UpdateFailureKind.PARSE -> buildString {
            append(AppStrings.get(R.string.update_check_could_not_read_update_information))
            detail?.trim()?.takeIf { it.isNotEmpty() }?.let { append(" (").append(it.take(60)).append(")") }
            append(AppStrings.get(R.string.update_check_please_retry_later))
        }
        UpdateFailureKind.INVALID_CURRENT_VERSION -> AppStrings.get(R.string.update_check_cannot_read_the_installed_version_so_updates)
        UpdateFailureKind.UNKNOWN -> AppStrings.get(R.string.update_check_could_not_check_for_updates_please_retry)
    }
}

/** 设置页展示用的四态（Idle / Checking / UpToDate / Available / Failed）。 */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Available(
        val currentVersion: String,
        val latestVersion: String,
        val download: DownloadTarget,
        val releaseUrl: String = "",
    ) : UpdateUiState
    data class Failed(val kind: UpdateFailureKind, val status: Int? = null, val detail: String? = null) : UpdateUiState {
        val message: String get() = UpdateFailures.message(kind, status, detail)
    }
}

fun UpdateCheckResult.toUiState(): UpdateUiState = when (this) {
    is UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate(currentVersion)
    is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(
        currentVersion = currentVersion,
        latestVersion = latestVersion,
        download = download,
        releaseUrl = releaseUrl,
    )
    is UpdateCheckResult.Failed -> UpdateUiState.Failed(kind, status, detail)
}

/** 四态在设置页「关于 → 版本更新」里的说明文案；按构建渠道给出准确能力说明。 */
fun updateStatusText(state: UpdateUiState, channel: UpdateChannel = UpdateChannels.current): String = when (state) {
    UpdateUiState.Idle -> AppStrings.get(R.string.update_check_get_the_latest_version_from_github_releases)
    UpdateUiState.Checking -> AppStrings.get(R.string.update_check_connecting_to_github_to_check_for_updates)
    is UpdateUiState.UpToDate -> AppStrings.get(R.string.update_check_you_are_up_to_date_s, state.currentVersion)
    is UpdateUiState.Available -> buildString {
        append(AppStrings.get(R.string.update_check_version_s_is_available_current_s, state.latestVersion, state.currentVersion))
        when (channel) {
            UpdateChannel.Store -> append(AppStrings.get(R.string.settings_screen_update_managed_by_store))
            UpdateChannel.Unavailable -> append(AppStrings.get(R.string.update_check_build_does_not_support_in_app_install))
            UpdateChannel.GitHub -> when {
                state.download.directApk && state.download.sha256Url != null ->
                    append(AppStrings.get(R.string.update_check_in_app_download_and_system_installer))
                state.download.directApk ->
                    append(AppStrings.get(R.string.update_check_release_missing_checksum_use_manual))
                else ->
                    append(AppStrings.get(R.string.update_check_no_android_package_was_found_in_this))
            }
        }
        append(AppStrings.get(R.string.sentence_end))
    }
    is UpdateUiState.Failed -> AppStrings.get(R.string.update_check_update_check_failed_s, state.message)
}
