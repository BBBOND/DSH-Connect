package com.bbbond.dshapp.update

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/// 兜底路径：GitHub REST API `releases/latest` 解析。
/// 字段齐全时拿到 tag/html_url/assets，异常响应给可读原因而不是抛异常。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ReleaseJsonTest {
    private val sample = """
        {
          "url": "https://api.github.com/repos/BBBOND/DSH-Connect/releases/1",
          "id": 1,
          "tag_name": "v0.6.14",
          "name": "DSH Connect 0.6.14",
          "draft": false,
          "prerelease": false,
          "html_url": "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
          "assets": [
            {
              "name": "DSH-Connect-0.6.14-android-release.apk",
              "browser_download_url": "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk",
              "size": 28228910
            },
            {
              "name": "DSH-Connect-0.6.14-android-release.apk.sha256",
              "browser_download_url": "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk.sha256"
            },
            {
              "name": "DSH-Connect-0.6.14-macos-universal.dmg",
              "browser_download_url": "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-macos-universal.dmg"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesLatestReleaseWithAssets() {
        val result = ReleaseJson.parse(sample)
        assertTrue(result is ReleaseParseResult.Success)
        val release = (result as ReleaseParseResult.Success).release
        assertEquals("v0.6.14", release.tagName)
        assertEquals("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14", release.htmlUrl)
        assertEquals(3, release.assets.size)
        assertEquals(
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.14/DSH-Connect-0.6.14-android-release.apk",
            release.assets.first().downloadUrl,
        )
    }

    @Test
    fun skipsAssetsWithoutNameOrDownloadUrl() {
        val payload = """
            {
              "tag_name": "v1.0.0",
              "html_url": "https://github.com/BBBOND/DSH-Connect/releases/tag/v1.0.0",
              "assets": [
                {"name": "DSH-Connect-1.0.0-android-release.apk"},
                {"browser_download_url": "https://example.com/no-name"},
                {"name": "ok.apk", "browser_download_url": "ftp://example.com/ok.apk"},
                {"name": "DSH-Connect-1.0.0-android-release.apk", "browser_download_url": "https://example.com/a.apk"}
              ]
            }
        """.trimIndent()
        val release = (ReleaseJson.parse(payload) as ReleaseParseResult.Success).release
        assertEquals(1, release.assets.size)
        assertEquals("DSH-Connect-1.0.0-android-release.apk", release.assets.single().name)
    }

    @Test
    fun rejectsMalformedPayloads() {
        listOf(
            "",
            "   ",
            "{not json",
            "[1,2,3]",
        ).forEach { payload ->
            assertTrue("应判为解析失败: $payload", ReleaseJson.parse(payload) is ReleaseParseResult.Malformed)
        }
    }

    @Test
    fun rejectsMissingTagOrReleasePage() {
        val noTag = ReleaseJson.parse("""{"html_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v1"}""")
        assertTrue(noTag is ReleaseParseResult.Malformed)
        assertTrue((noTag as ReleaseParseResult.Malformed).reason.contains("tag_name"))

        val noHtml = ReleaseJson.parse("""{"tag_name":"v1.0.0"}""")
        assertTrue(noHtml is ReleaseParseResult.Malformed)
        assertTrue((noHtml as ReleaseParseResult.Malformed).reason.contains("html_url"))

        val badHtml = ReleaseJson.parse("""{"tag_name":"v1.0.0","html_url":"ftp://example.com/release"}""")
        assertTrue(badHtml is ReleaseParseResult.Malformed)
    }

    @Test
    fun surfacesGitHubErrorMessageForErrorPayload() {
        val result = ReleaseJson.parse("""{"message":"Not Found","documentation_url":"https://docs.github.com"}""")
        assertTrue(result is ReleaseParseResult.Malformed)
        assertEquals("Not Found", (result as ReleaseParseResult.Malformed).reason)
    }

    @Test
    fun toleratesNullAndUnknownFields() {
        val payload = """
            {
              "tag_name": "v2.0.0",
              "html_url": "https://github.com/BBBOND/DSH-Connect/releases/tag/v2.0.0",
              "author": {"login": "someone"},
              "assets": null,
              "extra": [1, 2, 3]
            }
        """.trimIndent()
        val release = (ReleaseJson.parse(payload) as ReleaseParseResult.Success).release
        assertTrue(release.assets.isEmpty())
    }
}
