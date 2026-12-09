package com.bbbond.dshapp.update

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/// 检查更新决策：只有 latest > current 才提示；非法版本/网络外的解析失败都给可读失败分类。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class UpdateCheckTest {
    private val releasePage = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk"

    private fun release(tag: String = "v0.6.14", assets: List<ReleaseAsset> = androidAssets()) =
        ReleaseInfo(tag, releasePage, assets)

    private fun androidAssets(): List<ReleaseAsset> = listOf(
        ReleaseAsset("DSH-Connect-0.6.14-android-release.apk", apkUrl),
        ReleaseAsset("DSH-Connect-0.6.14-android-release.apk.sha256", "$apkUrl.sha256"),
    )

    @Test
    fun newerTagProducesUpdateWithDirectApk() {
        val result = UpdateCheck.evaluate("0.6.13", release())
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val available = result as UpdateCheckResult.UpdateAvailable
        assertEquals("0.6.13", available.currentVersion)
        assertEquals("0.6.14", available.latestVersion)
        assertEquals(releasePage, available.releaseUrl)
        assertEquals(apkUrl, available.download.url)
        assertTrue(available.download.directApk)
        assertEquals("$apkUrl.sha256", available.download.sha256Url)
    }

    @Test
    fun sameOrOlderTagIsUpToDate() {
        listOf("v0.6.13", "0.6.13", "v0.6.12", "v0.5.99").forEach { tag ->
            val result = UpdateCheck.evaluate("0.6.13", release(tag = tag))
            assertTrue("$tag 不应提示更新", result is UpdateCheckResult.UpToDate)
            assertEquals("0.6.13", (result as UpdateCheckResult.UpToDate).currentVersion)
        }
    }

    @Test
    fun prereleaseCurrentVersionIsOlderThanSameRelease() {
        val result = UpdateCheck.evaluate("0.6.14-beta.1", release())
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        assertEquals("0.6.14", (result as UpdateCheckResult.UpdateAvailable).latestVersion)
    }

    @Test
    fun releaseCandidateTagDoesNotDowngradeStableInstall() {
        val result = UpdateCheck.evaluate("0.6.14", release(tag = "v0.6.14-rc.1"))
        assertTrue(result is UpdateCheckResult.UpToDate)
    }

    @Test
    fun unknownCurrentVersionFailsWithReadableKind() {
        listOf(null, "", "未知").forEach { current ->
            val result = UpdateCheck.evaluate(current, release())
            assertTrue(result is UpdateCheckResult.Failed)
            assertEquals(
                UpdateFailureKind.INVALID_CURRENT_VERSION,
                (result as UpdateCheckResult.Failed).kind,
            )
        }
    }

    @Test
    fun malformedTagFailsAsParseError() {
        val result = UpdateCheck.evaluate("0.6.13", release(tag = "latest"))
        assertTrue(result is UpdateCheckResult.Failed)
        val failed = result as UpdateCheckResult.Failed
        assertEquals(UpdateFailureKind.PARSE, failed.kind)
        assertTrue(failed.detail!!.contains("latest"))
    }

    @Test
    fun missingApkFallsBackToReleasePage() {
        val result = UpdateCheck.evaluate(
            "0.6.13",
            release(assets = listOf(ReleaseAsset("DSH-Connect-0.6.14-macos-universal.dmg", "https://example.com/a.dmg"))),
        )
        val available = result as UpdateCheckResult.UpdateAvailable
        assertEquals(releasePage, available.download.url)
        assertFalse(available.download.directApk)
    }
}
