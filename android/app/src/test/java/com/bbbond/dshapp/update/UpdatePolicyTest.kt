package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 下载地址策略与校验文件解析（纯 JVM 单测）。
class UpdatePolicyTest {
    private val tag = "v0.6.19"
    private val asset = "DSH-Connect-0.6.19-android-release.apk"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset"
    private val shaUrl = "$apkUrl.sha256"

    private fun target(apk: String = apkUrl, sha: String? = shaUrl) =
        DownloadTarget(apk, directApk = true, sha256Url = sha)

    @Test
    fun channelPolicyChoosesInAppStoreOrManual() {
        assertEquals(
            UpdateAction.InAppApk(target()),
            UpdatePolicy.actionFor(UpdateChannel.GitHub, target(), "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19"),
        )
        assertEquals(
            UpdateAction.ManualRelease("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19"),
            UpdatePolicy.actionFor(
                UpdateChannel.GitHub,
                DownloadTarget("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19", directApk = false),
                "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
            ),
        )
        assertEquals(
            UpdateAction.ManualRelease("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19"),
            UpdatePolicy.actionFor(UpdateChannel.GitHub, target(sha = null), "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19"),
        )
        assertEquals(UpdateAction.StoreUpdate, UpdatePolicy.actionFor(UpdateChannel.Store, target(), "page"))
        assertEquals(UpdateAction.ManualRelease("page"), UpdatePolicy.actionFor(UpdateChannel.Unavailable, target(), "page"))
        assertEquals(UpdateChannel.GitHub, UpdateChannel.fromConfig("github"))
        assertEquals(UpdateChannel.Store, UpdateChannel.fromConfig(" Store "))
        assertEquals(UpdateChannel.Unavailable, UpdateChannel.fromConfig("debug"))
        assertEquals(UpdateChannel.Unavailable, UpdateChannel.fromConfig(null))
    }

    @Test
    fun initialUrlsMustMatchPinnedRepositoryAssetPath() {
        assertTrue(AssetDownloadPolicy.validateInitial(apkUrl, tag, asset, checksum = false))
        assertTrue(AssetDownloadPolicy.validateInitial(shaUrl, tag, asset, checksum = true))
        assertFalse(AssetDownloadPolicy.validateInitial(shaUrl, tag, asset, checksum = false))
        assertFalse(AssetDownloadPolicy.validateInitial(apkUrl.replace("v0.6.19", "v0.6.18"), tag, asset, checksum = false))

        for (url in listOf(
            "http://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset",
            "https://github.com:8443/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset",
            "https://user@github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset",
            "https://evil.example/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset",
            "https://github.com/other/repo/releases/download/v0.6.19/$asset",
            "$apkUrl?token=1",
            "$apkUrl#fragment",
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/../$asset",
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/other.apk",
        )) {
            assertFalse(url, AssetDownloadPolicy.validateInitial(url, tag, asset, checksum = false))
        }
    }

    @Test
    fun redirectsOnlyAllowGithubAssetsAndWhitelistedCdnHosts() {
        val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sp=r&sig=secret"
        assertTrue(AssetDownloadPolicy.validateRedirect(apkUrl, cdn, tag, asset, checksum = false))
        assertTrue(
            AssetDownloadPolicy.validateRedirect(
                cdn,
                "https://objects.githubusercontent.com/path/$asset",
                tag,
                asset,
                checksum = false,
            ),
        )
        assertTrue(AssetDownloadPolicy.validateRedirect(apkUrl, apkUrl, tag, asset, checksum = false))
        val relative = "../../download/v0.6.19/$asset"
        assertTrue(AssetDownloadPolicy.validateRedirect("https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset", relative, tag, asset, checksum = false))

        for (next in listOf(
            "http://release-assets.githubusercontent.com/a.apk",
            "https://evil.example/a.apk",
            "https://user@objects.githubusercontent.com/a.apk",
            "https://release-assets.githubusercontent.com:8443/a.apk",
            cdn + "#frag",
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/other.apk",
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/$asset?x=1",
            "https://release-assets.githubusercontent.com/",
        )) {
            assertFalse(next, AssetDownloadPolicy.validateRedirect(apkUrl, next, tag, asset, checksum = false))
        }
    }

    @Test
    fun checksumFileRequiresMatchingNameAndDigest() {
        val digest = "0123456789abcdef".repeat(4)
        assertEquals(digest, AssetDownloadPolicy.parseChecksum("$digest  $asset\n", asset))
        assertEquals(digest, AssetDownloadPolicy.parseChecksum("${digest.uppercase()} *$asset\n", asset))
        assertNull(AssetDownloadPolicy.parseChecksum("$digest  other.apk\n", asset))
        assertNull(AssetDownloadPolicy.parseChecksum("$digest  $asset extra\n", asset))
        assertNull(AssetDownloadPolicy.parseChecksum("not-a-digest  $asset\n", asset))
        assertNull(AssetDownloadPolicy.parseChecksum("", asset))
    }

    @Test
    fun urlsDeriveTagAndAssetNameStrictly() {
        assertEquals(tag, AssetDownloadPolicy.tagFromReleaseUrl("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19"))
        assertNull(AssetDownloadPolicy.tagFromReleaseUrl("https://evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.19"))
        assertNull(AssetDownloadPolicy.tagFromReleaseUrl("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19?x=1"))
        assertEquals(asset, AssetDownloadPolicy.assetNameFromUrl(apkUrl))
    }
}