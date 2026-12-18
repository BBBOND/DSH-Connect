package com.bbbond.dshapp.update

import com.bbbond.dshapp.BuildConfig
import java.net.URI

/**
 * 发行渠道与更新动作策略（纯逻辑，可 JVM 单测）。
 *
 * - GitHub Release 构建：有精确 APK + 同名 `.sha256` 时走应用内下载、校验和系统安装交接。
 * - 商店构建：不下载 APK，交给应用商店更新。
 * - debug/未知配置：不进入应用内安装，只提供发布页手工说明。
 */
enum class UpdateChannel {
    GitHub,
    Store,
    Unavailable;

    companion object {
        fun fromConfig(value: String?): UpdateChannel = when (value?.trim()?.lowercase()) {
            "github" -> GitHub
            "store" -> Store
            else -> Unavailable
        }
    }
}

object UpdateChannels {
    /** 当前构建渠道由 Gradle `BuildConfig.UPDATE_CHANNEL` 固定，不在运行时改写。 */
    val current: UpdateChannel
        get() = UpdateChannel.fromConfig(BuildConfig.UPDATE_CHANNEL)
}

sealed interface UpdateAction {
    data class InAppApk(val download: DownloadTarget) : UpdateAction
    data object StoreUpdate : UpdateAction
    data class ManualRelease(val url: String) : UpdateAction
    data object Unavailable : UpdateAction
}

object UpdatePolicy {
    fun actionFor(channel: UpdateChannel, download: DownloadTarget, releaseUrl: String): UpdateAction =
        when (channel) {
            UpdateChannel.Store -> UpdateAction.StoreUpdate
            UpdateChannel.Unavailable -> UpdateAction.ManualRelease(releaseUrl)
            UpdateChannel.GitHub -> if (download.directApk && download.sha256Url != null) {
                UpdateAction.InAppApk(download)
            } else {
                UpdateAction.ManualRelease(releaseUrl)
            }
        }
}

/**
 * 下载地址策略：只接受 HTTPS、固定仓库的 GitHub Release 资产路径，以及 GitHub
 * 资产 CDN 白名单主机。签名查询串只会发给 CDN，不进入日志或错误文案。
 */
object AssetDownloadPolicy {
    const val MAX_APK_BYTES: Long = 256L * 1024 * 1024
    const val MAX_CHECKSUM_BYTES: Long = 4096L
    const val MAX_REDIRECTS: Int = 6
    private const val OWNER = "BBBOND"
    private const val REPO = "DSH-Connect"
    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )

    private fun parse(url: String): URI? = runCatching { URI(url.trim()) }.getOrNull()

    private fun checkTransport(uri: URI): Boolean {
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val port = uri.port
        if (port != -1 && port != 443) return false
        return true
    }

    private fun safeSegment(value: String): Boolean =
        value.isNotEmpty() && value.none { it == '/' || it == '\\' } && value != "." && value != ".."

    private fun expectedPath(tag: String, assetName: String): String =
        "/$OWNER/$REPO/releases/download/$tag/$assetName"

    fun validateInitial(url: String, tag: String, assetName: String, checksum: Boolean): Boolean {
        if (!safeSegment(tag) || !safeSegment(assetName)) return false
        val uri = parse(url) ?: return false
        if (!checkTransport(uri)) return false
        if (!"github.com".equals(uri.host, ignoreCase = true)) return false
        if (uri.rawQuery != null || uri.rawFragment != null) return false
        val name = if (checksum) "$assetName.sha256" else assetName
        return uri.rawPath == expectedPath(tag, name)
    }

    fun validateRedirect(from: String, target: String, tag: String, assetName: String, checksum: Boolean): Boolean {
        if (!safeSegment(tag) || !safeSegment(assetName)) return false
        val source = parse(from) ?: return false
        val raw = parse(target) ?: return false
        val resolved = runCatching { if (raw.isAbsolute) raw else source.resolve(raw) }.getOrNull() ?: return false
        if (!checkTransport(resolved)) return false
        if (resolved.rawFragment != null) return false
        val host = resolved.host?.lowercase() ?: return false
        if (host !in ALLOWED_HOSTS) return false
        if (host == "github.com") {
            if (resolved.rawQuery != null) return false
            val name = if (checksum) "$assetName.sha256" else assetName
            return resolved.rawPath == expectedPath(tag, name)
        }
        // CDN 主机可携带带签名的查询串，后续跳转仍逐跳重新校验。
        return !resolved.rawPath.isNullOrEmpty() && resolved.rawPath != "/"
    }

    /**
     * 解析 `<sha256>  <文件名>`，文件名必须精确匹配；返回小写摘要，失败返回 null。
     */
    fun parseChecksum(text: String, expectedName: String): String? {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return null
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size != 2) return null
        val digest = fields[0]
        if (digest.length != 64 || !digest.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        val listed = fields[1].removePrefix("*")
        val fileName = listed.substringAfterLast('/')
        if (fileName != expectedName) return null
        return digest.lowercase()
    }

    fun assetNameFromUrl(url: String): String? = parse(url)?.rawPath?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

    fun tagFromReleaseUrl(url: String): String? {
        val uri = parse(url) ?: return null
        if (!checkTransport(uri)) return null
        if (!"github.com".equals(uri.host, ignoreCase = true)) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        val prefix = "/$OWNER/$REPO/releases/tag/"
        val rawPath = uri.rawPath ?: return null
        val tag = rawPath.removePrefix(prefix).takeIf { rawPath.startsWith(prefix) } ?: return null
        if (!safeSegment(tag)) return null
        return tag
    }
}