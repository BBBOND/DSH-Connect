package com.bbbond.dshapp.update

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
        val latest = Semver.parse(release.tagName)
            ?: return UpdateCheckResult.Failed(
                UpdateFailureKind.PARSE,
                detail = "无法识别版本号 ${release.tagName.take(40)}",
            )
        if (latest <= current) return UpdateCheckResult.UpToDate(current.display())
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
        UpdateFailureKind.NETWORK -> "无法连接 GitHub，请检查网络后重试。"
        UpdateFailureKind.TIMEOUT -> "连接 GitHub 超时，请检查网络后重试。"
        UpdateFailureKind.RATE_LIMITED -> when (status) {
            429 -> "GitHub 请求过于频繁（HTTP 429），请稍后再试。"
            else -> "GitHub 暂时限制了请求（HTTP 403），请稍后再试。"
        }
        UpdateFailureKind.NOT_FOUND -> "还没有可下载的正式发布版本（HTTP 404）。"
        UpdateFailureKind.SERVER -> "GitHub 服务暂时不可用（HTTP ${status ?: 500}），请稍后重试。"
        UpdateFailureKind.HTTP_ERROR -> "GitHub 返回了异常状态（HTTP ${status ?: -1}），无法完成检查。"
        UpdateFailureKind.PARSE -> buildString {
            append("无法解析更新信息")
            detail?.trim()?.takeIf { it.isNotEmpty() }?.let { append("（").append(it.take(60)).append("）") }
            append("，请稍后重试。")
        }
        UpdateFailureKind.INVALID_CURRENT_VERSION -> "无法读取本机版本号，暂时不能比较更新。"
        UpdateFailureKind.UNKNOWN -> "检查更新失败，请稍后重试。"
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
    ) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

fun UpdateCheckResult.toUiState(): UpdateUiState = when (this) {
    is UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate(currentVersion)
    is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(
        currentVersion = currentVersion,
        latestVersion = latestVersion,
        download = download,
    )
    is UpdateCheckResult.Failed -> UpdateUiState.Failed(UpdateFailures.message(kind, status, detail))
}

/** 四态在设置页「关于 → 版本更新」里的说明文案。 */
fun updateStatusText(state: UpdateUiState): String = when (state) {
    UpdateUiState.Idle -> "从 GitHub Release 获取最新版本，不使用应用商店。"
    UpdateUiState.Checking -> "正在连接 GitHub 检查更新…"
    is UpdateUiState.UpToDate -> "已是最新版本（${state.currentVersion}）。"
    is UpdateUiState.Available -> buildString {
        append("发现新版本 ${state.latestVersion}（当前 ${state.currentVersion}）。")
        append(
            if (state.download.directApk) {
                "将直接打开 Android 安装包"
            } else {
                "未在发布资源中找到 Android 安装包，将打开 GitHub 发布页"
            },
        )
        if (state.download.directApk && state.download.sha256Url == null) {
            append("，发布资源中没有 .sha256 校验文件")
        }
        append("。")
    }
    is UpdateUiState.Failed -> "检查失败：${state.message}"
}
