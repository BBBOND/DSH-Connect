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
        val checksumName = name + CHECKSUM_SUFFIX
        val apks = assets.filter { it.name == name }
        val checksums = assets.filter { it.name == checksumName }
        if (apks.size != 1 || checksums.size != 1) return null
        return ApkDownload(apks.single().downloadUrl, checksums.single().downloadUrl)
    }

    fun downloadTarget(release: ReleaseInfo): DownloadTarget {
        val apk = findApk(release.assets, release.tagName)
            ?: return DownloadTarget(release.htmlUrl, directApk = false)
        return DownloadTarget(apk.apkUrl, directApk = true, sha256Url = apk.sha256Url)
    }
}