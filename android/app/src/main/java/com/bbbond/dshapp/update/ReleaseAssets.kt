package com.bbbond.dshapp.update

/** 找到的 Android 安装包及其同名 `.sha256` 校验文件地址。 */
data class ApkDownload(val apkUrl: String, val sha256Url: String)

/** 下载目标：只有精确命名的正式 APK 且带同名校验文件时才走应用内下载。 */
data class DownloadTarget(
    val url: String,
    val directApk: Boolean,
    val sha256Url: String? = null,
)

/**
 * 从 release assets 里挑选 Android 安装包及其 `.sha256` 校验文件。纯函数、可 JVM 单测。
 *
 * 只接受精确的 `DSH-Connect-<版本>-android-release.apk`（版本来自稳定版 tag）以及同名的
 * `.sha256`。缺失、重复、错误平台、预发行或名称不合规的资产都退回可信发布页。
 */
object ReleaseAssets {
    private const val ANDROID_APK_SUFFIX = "-android-release.apk"
    private const val CHECKSUM_SUFFIX = ".sha256"

    fun expectedApkName(tagName: String): String? {
        val version = Semver.parse(tagName) ?: return null
        if (version.prerelease.isNotEmpty()) return null
        val expectedTag = tagName.trim().removePrefix("v").removePrefix("V")
        if (expectedTag != version.display()) return null
        return "DSH-Connect-${version.display()}$ANDROID_APK_SUFFIX"
    }

    private fun safeAssetName(name: String): Boolean =
        name.isNotEmpty() && name.length <= 128 &&
            name.none { it == '/' || it == '\\' } &&
            name != "." && name != ".."

    fun findApk(assets: List<ReleaseAsset>, tagName: String): ApkDownload? {
        val name = expectedApkName(tagName) ?: return null
        if (!safeAssetName(name)) return null
        val tag = tagName.trim()
        val checksumName = name + CHECKSUM_SUFFIX
        val apks = assets.filter { it.name == name }
        val checksums = assets.filter { it.name == checksumName }
        if (apks.size != 1 || checksums.size != 1) return null
        val apkUrl = apks.single().downloadUrl
        val checksumUrl = checksums.single().downloadUrl
        // 元数据中的下载地址必须是固定仓库、固定 tag、精确资产名的 GitHub HTTPS 路径。
        if (!AssetDownloadPolicy.validateInitial(apkUrl, tag, name, checksum = false)) return null
        if (!AssetDownloadPolicy.validateInitial(checksumUrl, tag, name, checksum = true)) return null
        return ApkDownload(apkUrl, checksumUrl)
    }

    /** 发布页必须是本仓库固定 HTTPS release tag 地址（无凭据、查询串或片段）。 */
    fun isTrustedReleasePage(htmlUrl: String, tagName: String): Boolean {
        val tag = tagName.trim()
        if (tag.isEmpty() || tag.contains('/')) return false
        val expected = "${ReleaseRedirect.REPO_URL}/releases/tag/$tag"
        if (htmlUrl.trim() != expected) return false
        val uri = runCatching { java.net.URI(htmlUrl.trim()) }.getOrNull() ?: return false
        return uri.scheme == "https" &&
            (uri.host?.equals("github.com", ignoreCase = true) == true) &&
            uri.userInfo.isNullOrEmpty() &&
            uri.rawQuery == null &&
            uri.rawFragment == null &&
            (uri.port == -1 || uri.port == 443)
    }

    fun downloadTarget(release: ReleaseInfo): DownloadTarget {
        val apk = findApk(release.assets, release.tagName)
            ?: return DownloadTarget(release.htmlUrl, directApk = false)
        return DownloadTarget(apk.apkUrl, directApk = true, sha256Url = apk.sha256Url)
    }
}