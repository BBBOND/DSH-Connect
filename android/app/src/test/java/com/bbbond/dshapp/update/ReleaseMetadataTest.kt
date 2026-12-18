package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

/// Release 元数据确认与资产真实性：只从真实 API 资产列表确认精确且唯一的 APK + .sha256。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ReleaseMetadataTest {
    private val tag = "v0.6.14"
    private val page = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
    private val apkName = "DSH-Connect-0.6.14-android-release.apk"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/$apkName"
    private val shaUrl = "$apkUrl.sha256"

    private fun apiJson(assets: String) = """
        {"tag_name":"$tag","html_url":"$page","assets":[$assets]}
    """.trimIndent()

    private fun asset(name: String, url: String) =
        """{"name":"$name","browser_download_url":"$url"}"""

    private fun release(assets: String): ReleaseInfo =
        (ReleaseJson.parse(apiJson(assets)) as ReleaseParseResult.Success).release

    @Test
    fun exactApiAssetsUnlockInAppDownload() {
        val jsonAssets = listOf(
            asset("DSH-Connect-0.6.14-linux-x86_64.tar.gz", "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-linux-x86_64.tar.gz"),
            asset(apkName, apkUrl),
            asset("$apkName.sha256", shaUrl),
        ).joinToString(",")
        val result = UpdateCheck.evaluate("0.6.13", release(jsonAssets))
        val available = result as UpdateCheckResult.UpdateAvailable
        assertTrue(available.download.directApk)
        assertEquals(apkUrl, available.download.url)
        assertEquals(shaUrl, available.download.sha256Url)
        assertEquals(page, available.releaseUrl)
    }

    @Test
    fun missingOrDuplicateAssetsOnlyOfferReleasePage() {
        val missingChecksum = release(asset(apkName, apkUrl))
        assertFalse((UpdateCheck.evaluate("0.6.13", missingChecksum) as UpdateCheckResult.UpdateAvailable).download.directApk)

        val duplicateApk = release(
            listOf(asset(apkName, apkUrl), asset(apkName, apkUrl), asset("$apkName.sha256", shaUrl)).joinToString(",")
        )
        assertNull(ReleaseAssets.findApk(duplicateApk.assets, duplicateApk.tagName))
        assertFalse((UpdateCheck.evaluate("0.6.13", duplicateApk) as UpdateCheckResult.UpdateAvailable).download.directApk)

        val duplicateChecksum = release(
            listOf(asset(apkName, apkUrl), asset("$apkName.sha256", shaUrl), asset("$apkName.sha256", shaUrl)).joinToString(",")
        )
        assertNull(ReleaseAssets.findApk(duplicateChecksum.assets, duplicateChecksum.tagName))

        val wrongPlatform = release(asset("DSH-Connect-0.6.14-macos-universal.dmg", "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-macos-universal.dmg"))
        val target = (UpdateCheck.evaluate("0.6.13", wrongPlatform) as UpdateCheckResult.UpdateAvailable).download
        assertEquals(page, target.url)
        assertFalse(target.directApk)
    }

    @Test
    fun prereleaseNeverUsesInAppAssets() {
        val preTag = "v0.6.15-rc.1"
        val pagePre = "https://github.com/BBBOND/DSH-Connect/releases/tag/$preTag"
        val name = "DSH-Connect-0.6.15-rc.1-android-release.apk"
        val url = "https://github.com/BBBOND/DSH-Connect/releases/download/$preTag/$name"
        val json = """{"tag_name":"$preTag","html_url":"$pagePre","assets":[${asset(name, url)},${asset("$name.sha256", "$url.sha256")}]}"""
        val release = (ReleaseJson.parse(json) as ReleaseParseResult.Success).release
        val target = (UpdateCheck.evaluate("0.6.14", release) as UpdateCheckResult.UpdateAvailable).download
        assertEquals(pagePre, target.url)
        assertFalse(target.directApk)
    }

    @Test
    fun assetUrlsMustStayOnPinnedRepositoryPath() {
        for ((apk, sha) in listOf(
            "http://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/$apkName" to "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/$apkName.sha256",
            "https://evil.example/BBBOND/DSH-Connect/releases/download/v0.6.14/$apkName" to "https://evil.example/BBBOND/DSH-Connect/releases/download/v0.6.14/$apkName.sha256",
            apkUrl to "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.13/$apkName.sha256",
            apkUrl to "$shaUrl?token=1",
        )) {
            val release = release(listOf(asset(apkName, apk), asset("$apkName.sha256", sha)).joinToString(","))
            assertNull("$apk / $sha", ReleaseAssets.findApk(release.assets, release.tagName))
        }
    }

    @Test
    fun untrustedReleasePageIsRejected() {
        val bad = ReleaseInfo(tag, "https://evil.example/BBBOND/DSH-Connect/releases/tag/$tag", emptyList())
        val result = UpdateCheck.evaluate("0.6.13", bad)
        assertTrue(result is UpdateCheckResult.Failed)
        assertEquals(UpdateFailureKind.PARSE, (result as UpdateCheckResult.Failed).kind)
        assertFalse(ReleaseAssets.isTrustedReleasePage(bad.htmlUrl, bad.tagName))
        assertTrue(ReleaseAssets.isTrustedReleasePage(page, tag))
    }

    @Test
    fun componentPrefixKeepsRawTagForUrlsAndStripsPrefixForVersionAndAsset() {
        val rawTag = "android-v0.7.0"
        val componentPage = "https://github.com/BBBOND/DSH-Connect/releases/tag/$rawTag"
        val name = "DSH-Connect-0.7.0-android-release.apk"
        val url = "https://github.com/BBBOND/DSH-Connect/releases/download/$rawTag/$name"
        val json = """{"tag_name":"$rawTag","html_url":"$componentPage","assets":[${asset(name, url)},${asset("$name.sha256", "$url.sha256")}]}"""
        val release = (ReleaseJson.parse(json) as ReleaseParseResult.Success).release
        assertEquals(rawTag, release.tagName)
        val result = UpdateCheck.evaluate("0.6.18", release)
        val available = result as UpdateCheckResult.UpdateAvailable
        assertEquals("0.7.0", available.latestVersion)
        assertEquals(componentPage, available.releaseUrl)
        assertTrue(available.download.directApk)
        assertEquals(url, available.download.url)
        assertEquals("$url.sha256", available.download.sha256Url)

        // 旧版手工兼容测试仍接受 v 前缀，组件 tag 的资产名必须去掉 android-v 前缀；
        // 错误前缀/预发行/构建元数据不产生资产名。
        assertEquals("DSH-Connect-0.6.14-android-release.apk", ReleaseAssets.expectedApkName("v0.6.14"))
        assertEquals(name, ReleaseAssets.expectedApkName(rawTag))
        for (bad in listOf("ios-v0.7.0", "android-v0.7.0-rc.1", "android-v0.7.0+1", "android-v0.7", "desktop-v0.7.0")) {
            assertNull(bad, ReleaseAssets.expectedApkName(bad))
        }
        // 组件资产的下载 URL 必须使用原始 tag 路径。
        val wrongPath = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.7.0/$name"
        val wrongRelease = ReleaseInfo(rawTag, componentPage, listOf(
            ReleaseAsset(name, wrongPath),
            ReleaseAsset("$name.sha256", "$wrongPath.sha256"),
        ))
        assertFalse((UpdateCheck.evaluate("0.6.18", wrongRelease) as UpdateCheckResult.UpdateAvailable).download.directApk)
        assertFalse(ReleaseAssets.isTrustedReleasePage(componentPage, "v0.7.0"))
    }
}
