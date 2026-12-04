package com.bbbond.dshapp.update

/** 找到的 Android 安装包；`sha256Url` 为同名校验文件的下载地址，找不到时为 null。 */
data class ApkDownload(val apkUrl: String, val sha256Url: String?)

/** 下载目标：优先直链 APK，找不到时退回 release 页面。 */
data class DownloadTarget(
    val url: String,
    val directApk: Boolean,
    val sha256Url: String? = null,
)

/**
 * 从 release assets 里挑选 Android 安装包及其 `.sha256` 校验文件。纯函数、可 JVM 单测。
 *
 * 优先 `...-android-release.apk`；没有时只接受文件名同时含 `android` 和 `.apk` 的资源，
 * 避免误把桌面/CLI 包当成安装包。校验文件缺失不影响直链，只是少了核对手段。
 */
object ReleaseAssets {
    private const val ANDROID_APK_SUFFIX = "-android-release.apk"
    private const val CHECKSUM_SUFFIX = ".sha256"

    fun findApk(assets: List<ReleaseAsset>): ApkDownload? {
        val apk = assets.firstOrNull { it.name.endsWith(ANDROID_APK_SUFFIX, ignoreCase = true) }
            ?: assets.firstOrNull {
                it.name.endsWith(".apk", ignoreCase = true) && it.name.contains("android", ignoreCase = true)
            }
            ?: return null
        val checksum = assets.firstOrNull { it.name == apk.name + CHECKSUM_SUFFIX }
        return ApkDownload(apk.downloadUrl, checksum?.downloadUrl)
    }

    fun downloadTarget(release: ReleaseInfo): DownloadTarget {
        val apk = findApk(release.assets)
            ?: return DownloadTarget(release.htmlUrl, directApk = false)
        return DownloadTarget(apk.apkUrl, directApk = true, sha256Url = apk.sha256Url)
    }
}
