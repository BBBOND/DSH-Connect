package com.bbbond.dshapp.update

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/// 主更新路径：解析 github.com/.../releases/latest 的 302 Location，
/// 由 tag 推导发布页 / APK / .sha256，不占 REST API 配额；畸形 Location 与非 302 都要可读失败。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ReleaseRedirectTest {
    private val location = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
    private val apkUrl =
        "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk"

    @Test
    fun resolvesRedirectLocationToDerivedRelease() {
        val result = ReleaseRedirect.resolve(302, location)
        assertTrue(result is RedirectResult.Success)
        val release = (result as RedirectResult.Success).release
        assertEquals("v0.6.14", release.tagName)
        assertEquals("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14", release.htmlUrl)
        assertEquals(2, release.assets.size)
        assertEquals("DSH-Connect-0.6.14-android-release.apk", release.assets[0].name)
        assertEquals(apkUrl, release.assets[0].downloadUrl)
        assertEquals("DSH-Connect-0.6.14-android-release.apk.sha256", release.assets[1].name)
        assertEquals("$apkUrl.sha256", release.assets[1].downloadUrl)
    }

    @Test
    fun derivedAssetsAreChosenAsDirectApkTarget() {
        val release = (ReleaseRedirect.resolve(302, location) as RedirectResult.Success).release
        val apk = ReleaseAssets.findApk(release.assets, release.tagName)!!
        assertEquals(apkUrl, apk.apkUrl)
        assertEquals("$apkUrl.sha256", apk.sha256Url)

        val target = ReleaseAssets.downloadTarget(release)
        assertEquals(apkUrl, target.url)
        assertTrue(target.directApk)
    }

    @Test
    fun tagWithoutVPrefixStillDerivesMatchingAssetName() {
        val release = ReleaseRedirect.releaseForTag("0.6.14")
        assertEquals("0.6.14", release.tagName)
        assertEquals(
            "https://github.com/BBBOND/DSH-Connect/releases/tag/0.6.14",
            release.htmlUrl,
        )
        assertEquals(
            "https://github.com/BBBOND/DSH-Connect/releases/download/0.6.14/DSH-Connect-0.6.14-android-release.apk",
            release.assets[0].downloadUrl,
        )
    }

    @Test
    fun redirectReleaseFeedsUpdateDecision() {
        val release = (ReleaseRedirect.resolve(302, location) as RedirectResult.Success).release

        val available = UpdateCheck.evaluate("0.6.13", release)
        assertTrue(available is UpdateCheckResult.UpdateAvailable)
        val update = available as UpdateCheckResult.UpdateAvailable
        assertEquals("0.6.14", update.latestVersion)
        assertTrue(update.download.directApk)
        assertEquals(apkUrl, update.download.url)
        assertEquals("$apkUrl.sha256", update.download.sha256Url)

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
