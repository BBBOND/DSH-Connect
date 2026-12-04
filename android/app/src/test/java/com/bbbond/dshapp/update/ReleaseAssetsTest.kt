package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 从 assets 里挑安装包与同名 .sha256；挑不到时下载目标退回 release 页面。
class ReleaseAssetsTest {
    private val releaseTag = "v0.6.14"
    private val releasePage = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk"
    private val shaUrl = "$apkUrl.sha256"

    private fun asset(name: String, url: String = "https://example.com/$name") = ReleaseAsset(name, url)

    @Test
    fun picksAndroidApkAndMatchingChecksumAmongAllAssets() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-linux-x86_64.tar.gz"),
            asset("DSH-Connect-0.6.14-linux-x86_64.tar.gz.sha256"),
            asset("DSH-Connect-0.6.14-macos-universal.dmg"),
            asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl),
        )
        val apk = ReleaseAssets.findApk(assets)!!
        assertEquals(apkUrl, apk.apkUrl)
        assertEquals(shaUrl, apk.sha256Url)

        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(apkUrl, target.url)
        assertTrue(target.directApk)
        assertEquals(shaUrl, target.sha256Url)
    }

    @Test
    fun apkWithoutChecksumStillUsesDirectLink() {
        val assets = listOf(asset("DSH-Connect-0.6.14-android-release.apk", apkUrl))
        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(apkUrl, target.url)
        assertTrue(target.directApk)
        assertNull(target.sha256Url)
    }

    @Test
    fun fallsBackToReleasePageWhenNoAndroidApk() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-linux-aarch64.tar.gz"),
            asset("DSH-Connect-0.6.14-macos-universal.dmg"),
            asset("DSH-Connect-0.6.14-android-release.apk.sha256"),
        )
        assertNull(ReleaseAssets.findApk(assets))
        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(releasePage, target.url)
        assertFalse(target.directApk)
        assertNull(target.sha256Url)
    }

    @Test
    fun acceptsAndroidApkWithoutStandardSuffixButNotOtherPlatforms() {
        val debugApk = asset("DSH-Connect-0.6.14-android-debug.apk")
        assertEquals(debugApk.downloadUrl, ReleaseAssets.findApk(listOf(asset("DSH-Connect-linux.apk"), debugApk))!!.apkUrl)
        assertNull(ReleaseAssets.findApk(listOf(asset("desktop.apk"))))
    }

    @Test
    fun checksumMustMatchSelectedApkExactly() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.13-android-release.apk.sha256", shaUrl),
        )
        val apk = ReleaseAssets.findApk(assets)!!
        assertEquals(apkUrl, apk.apkUrl)
        assertNull(apk.sha256Url)
    }
}
