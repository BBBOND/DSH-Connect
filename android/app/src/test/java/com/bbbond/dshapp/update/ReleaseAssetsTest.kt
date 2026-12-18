package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 发行资产规则：精确命名、配对 .sha256、重复/缺失/错平台/预发行都回到可信发布页。
class ReleaseAssetsTest {
    private val releaseTag = "v0.6.14"
    private val releasePage = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk"
    private val shaUrl = "$apkUrl.sha256"

    private fun asset(name: String, url: String = "https://example.com/$name") = ReleaseAsset(name, url)

    private fun androidAssets() = listOf(
        asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
        asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl),
    )

    @Test
    fun picksExactApkAndMatchingChecksumAmongAllAssets() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-linux-x86_64.tar.gz"),
            asset("DSH-Connect-0.6.14-macos-universal.dmg"),
            asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl),
        )
        val apk = ReleaseAssets.findApk(assets, releaseTag)!!
        assertEquals(apkUrl, apk.apkUrl)
        assertEquals(shaUrl, apk.sha256Url)

        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(apkUrl, target.url)
        assertTrue(target.directApk)
        assertEquals(shaUrl, target.sha256Url)
    }

    @Test
    fun missingChecksumFallsBackToReleasePage() {
        val assets = listOf(asset("DSH-Connect-0.6.14-android-release.apk", apkUrl))
        assertNull(ReleaseAssets.findApk(assets, releaseTag))
        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(releasePage, target.url)
        assertFalse(target.directApk)
        assertNull(target.sha256Url)
    }

    @Test
    fun duplicateApkOrChecksumFallsBackToReleasePage() {
        val duplicateApk = androidAssets() + asset("DSH-Connect-0.6.14-android-release.apk", apkUrl)
        assertNull(ReleaseAssets.findApk(duplicateApk, releaseTag))
        val duplicateChecksum = androidAssets() + asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl)
        assertNull(ReleaseAssets.findApk(duplicateChecksum, releaseTag))
    }

    @Test
    fun wrongPlatformAndNonStandardNamesAreIgnored() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-linux-aarch64.tar.gz"),
            asset("DSH-Connect-0.6.14-macos-universal.dmg"),
            asset("DSH-Connect-0.6.14-android-debug.apk"),
            asset("DSH-Connect-0.6.14-android-debug.apk.sha256"),
            asset("DSH-Connect-linux.apk"),
            asset("desktop.apk"),
            asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl),
        )
        assertNull(ReleaseAssets.findApk(assets, releaseTag))
        val target = ReleaseAssets.downloadTarget(ReleaseInfo(releaseTag, releasePage, assets))
        assertEquals(releasePage, target.url)
        assertFalse(target.directApk)
    }

    @Test
    fun checksumMustMatchSelectedApkExactly() {
        val assets = listOf(
            asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.13-android-release.apk.sha256", shaUrl),
        )
        assertNull(ReleaseAssets.findApk(assets, releaseTag))
    }

    @Test
    fun prereleaseOrMismatchedVersionTagFallsBackToReleasePage() {
        val prereleaseAssets = listOf(
            asset("DSH-Connect-0.6.15-rc.1-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.15-rc.1-android-release.apk.sha256", shaUrl),
        )
        assertNull(ReleaseAssets.findApk(prereleaseAssets, "v0.6.15-rc.1"))
        val release = ReleaseInfo("v0.6.15-rc.1", "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.15-rc.1", prereleaseAssets)
        val target = ReleaseAssets.downloadTarget(release)
        assertEquals(release.htmlUrl, target.url)
        assertFalse(target.directApk)

        // 资产名中的版本必须与 tag 一致。
        val mismatched = listOf(
            asset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
            asset("DSH-Connect-0.6.14-android-release.apk.sha256", shaUrl),
        )
        assertNull(ReleaseAssets.findApk(mismatched, "v0.6.15"))
        assertNull(ReleaseAssets.expectedApkName("v0.6.x"))
        assertEquals("DSH-Connect-0.6.14-android-release.apk", ReleaseAssets.expectedApkName("0.6.14"))
    }
}