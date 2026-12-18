package com.bbbond.dshapp.update

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// HTML 302 只是 API 失败时的兜底：只解析 tag 与发布页，不根据 tag 伪造 APK/.sha256。
/// 真实资产是否存在由 REST API 元数据确认（见 ReleaseAssetsTest / ReleaseJsonTest）。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ReleaseRedirectTest {
    private val location = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"

    @Test
    fun resolvesRedirectLocationToReleasePageWithoutInventingAssets() {
        val result = ReleaseRedirect.resolve(302, location)
        assertTrue(result is RedirectResult.Success)
        val release = (result as RedirectResult.Success).release
        assertEquals("v0.6.14", release.tagName)
        assertEquals("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14", release.htmlUrl)
        assertTrue("redirect fallback must not fabricate assets", release.assets.isEmpty())
        assertNull(ReleaseAssets.findApk(release.assets, release.tagName))
    }

    @Test
    fun redirectFallbackAlwaysUsesReleasePageManualTarget() {
        val release = (ReleaseRedirect.resolve(302, location) as RedirectResult.Success).release
        val target = ReleaseAssets.downloadTarget(release)
        assertEquals(release.htmlUrl, target.url)
        assertFalse(target.directApk)
        assertNull(target.sha256Url)
    }

    @Test
    fun tagWithoutVPrefixStillBuildsReleasePageAndNoAssets() {
        val release = ReleaseRedirect.releaseForTag("0.6.14")
        assertEquals("0.6.14", release.tagName)
        assertEquals(
            "https://github.com/BBBOND/DSH-Connect/releases/tag/0.6.14",
            release.htmlUrl,
        )
        assertTrue(release.assets.isEmpty())
    }

    @Test
    fun redirectReleaseStillReportsNewVersionButOnlyManualPage() {
        val release = (ReleaseRedirect.resolve(302, location) as RedirectResult.Success).release

        val available = UpdateCheck.evaluate("0.6.13", release)
        assertTrue(available is UpdateCheckResult.UpdateAvailable)
        val update = available as UpdateCheckResult.UpdateAvailable
        assertEquals("0.6.14", update.latestVersion)
        assertFalse(update.download.directApk)
        assertEquals(release.htmlUrl, update.download.url)
        assertNull(update.download.sha256Url)

        assertTrue(UpdateCheck.evaluate("0.6.14", release) is UpdateCheckResult.UpToDate)
    }

    @Test
    fun non302StatusIsRejected() {
        listOf(200, 301, 303, 307, 404, 500).forEach { status ->
            val result = ReleaseRedirect.resolve(status, location)
            assertTrue("$status 应被拒绝", result is RedirectResult.Failure)
            val failure = result as RedirectResult.Failure
            assertEquals(UpdateFailureKind.HTTP_ERROR, failure.kind)
            assertEquals(status, failure.status)
            assertTrue(failure.reason.contains(status.toString()))
        }
    }

    @Test
    fun missingLocationIsRejected() {
        listOf(null, "", "   ").forEach { value ->
            val result = ReleaseRedirect.resolve(302, value)
            assertTrue("$value 应被拒绝", result is RedirectResult.Failure)
            assertEquals(UpdateFailureKind.PARSE, (result as RedirectResult.Failure).kind)
        }
    }

    @Test
    fun malformedLocationsAreRejected() {
        listOf(
            "not a url",
            "ftp://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
            "http://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
            "https://evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.14",
            "https://github.com/BBBOND/Other/releases/tag/v0.6.14",
            "https://github.com/BBBOND/DSH-Connect/releases/notes/v0.6.14",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14/extra",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/..",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14%2Fextra",
        ).forEach { value ->
            val result = ReleaseRedirect.resolve(302, value)
            assertTrue("$value 应被拒绝", result is RedirectResult.Failure)
            assertTrue("$value 应为解析失败", (result as RedirectResult.Failure).kind == UpdateFailureKind.PARSE)
        }
    }

    @Test
    fun locationHostIsCaseInsensitiveButStillGithub() {
        val result = ReleaseRedirect.resolve(
            302,
            "https://GitHub.com/BBBOND/DSH-Connect/releases/tag/v0.6.15",
        )
        assertTrue(result is RedirectResult.Success)
        assertEquals("v0.6.15", (result as RedirectResult.Success).release.tagName)

        val failure = ReleaseRedirect.resolve(
            302,
            "https://github.com.evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.15",
        )
        assertTrue(failure is RedirectResult.Failure)
        assertFalse((failure as RedirectResult.Failure).reason.isBlank())
    }
}