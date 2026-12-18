package com.bbbond.dshapp.update

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/// Android 分组件发布：Releases API 分页解析、android-v 选择、旧 tag 回退与错误分类。
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseListTest {
    private val page = "https://github.com/BBBOND/DSH-Connect/releases/tag"
    private val assetName = "DSH-Connect-0.7.0-android-release.apk"
    private val tag = "android-v0.7.0"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/$tag/$assetName"
    private val assets = listOf(
        ReleaseAsset(assetName, apkUrl),
        ReleaseAsset("$assetName.sha256", "$apkUrl.sha256"),
    )

    private class FakeResponse(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val location: String? = null,
    )

    private class FakeConnection(
        url: URL,
        private val response: FakeResponse,
    ) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = response.status
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Location", ignoreCase = true)) response.location else null
        override fun getInputStream(): InputStream = ByteArrayInputStream(response.body)
    }

    private fun item(
        tag: String,
        html: String = "$page/$tag",
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: String = "",
    ) = """{"tag_name":"$tag","html_url":"$html","draft":$draft,"prerelease":$prerelease,"assets":[$assets]}"""

    private fun asset(name: String, url: String) = """{"name":"$name","browser_download_url":"$url"}"""

    private fun fixture(map: Map<String, FakeResponse>): Pair<List<String>, (URL) -> HttpURLConnection> {
        val requested = mutableListOf<String>()
        val factory: (URL) -> HttpURLConnection = { url ->
            requested.add(url.toString())
            val response = map[url.toString()] ?: FakeResponse(404)
            FakeConnection(url, response)
        }
        return requested to factory
    }

    private fun listUrl(page: Int, pageSize: Int = 2) =
        "${GitHubReleaseClient.RELEASES_API_URL}?per_page=$pageSize&page=$page"

    @Test
    fun parsesPaginatedReleasesAndSelectsMaxAndroidVersionAcrossPages() = runBlocking {
        val page1 = """[
            ${item("android-v0.6.18", assets = listOf(asset("DSH-Connect-0.6.18-android-release.apk", "https://github.com/BBBOND/DSH-Connect/releases/download/android-v0.6.18/DSH-Connect-0.6.18-android-release.apk")).joinToString(","))},
            ${item("ios-v9.9.9")}
        ]"""
        val page2 = """[
            ${item(tag, assets = assets.joinToString(",") { asset(it.name, it.downloadUrl) })}
        ]"""
        val (requested, factory) = fixture(
            mapOf(
                listUrl(1) to FakeResponse(200, page1.toByteArray()),
                listUrl(2) to FakeResponse(200, page2.toByteArray()),
            ),
        )
        val result = GitHubReleaseClient.fetchLatestReleaseWith(factory, pageSize = 2, maxPages = 5)
        assertTrue(result is GitHubReleaseClient.FetchResult.Success)
        val release = (result as GitHubReleaseClient.FetchResult.Success).release
        assertEquals(tag, release.tagName)
        assertEquals("$page/$tag", release.htmlUrl)
        assertEquals(2, release.assets.size)
        assertEquals(listOf(listUrl(1), listUrl(2)), requested)

        val update = UpdateCheck.evaluate("0.6.18", release)
        val available = update as UpdateCheckResult.UpdateAvailable
        assertEquals("0.7.0", available.latestVersion)
        assertEquals("$page/$tag", available.releaseUrl)
        assertTrue(available.download.directApk)
        assertEquals(apkUrl, available.download.url)
        assertEquals("$apkUrl.sha256", available.download.sha256Url)
    }

    @Test
    fun selectorSkipsDraftPrereleaseRcWrongPrefixAndWrongLinks() {
        val releases = listOf(
            ApiRelease("android-v0.9.0", "$page/android-v0.9.0", draft = true, prerelease = false, assets = assets),
            ApiRelease("android-v0.8.5", "$page/android-v0.8.5", draft = false, prerelease = true, assets = assets),
            ApiRelease("android-v0.8.4-rc.1", "$page/android-v0.8.4-rc.1", draft = false, prerelease = false, assets = assets),
            ApiRelease("android-v0.8.3", "https://evil.example/BBBOND/DSH-Connect/releases/tag/android-v0.8.3", draft = false, prerelease = false, assets = assets),
            ApiRelease("android-v0.8.2", "$page/android-v0.8.2?x=1", draft = false, prerelease = false, assets = assets),
            ApiRelease("ios-v0.8.1", "$page/ios-v0.8.1", draft = false, prerelease = false, assets = assets),
            ApiRelease("v0.8.0", "$page/v0.8.0", draft = false, prerelease = false, assets = assets),
            ApiRelease("desktop-v0.8.0", "$page/desktop-v0.8.0", draft = false, prerelease = false, assets = assets),
            ApiRelease(tag, "$page/$tag", draft = false, prerelease = false, assets = assets),
        )
        val selected = AndroidReleaseSelector.select(releases)
        assertTrue(selected != null)
        assertEquals("0.7.0", selected!!.version.display())
        assertEquals(tag, selected.release.tagName)
        // 纯分页数组跳过无效项但 rawCount 保持原始条数。
        val parsed = ReleaseJson.parsePage(
            """[
                ${item("android-v0.9.0", draft = true)},
                {"bad": true},
                {"tag_name": "android-v0.8.0"},
                ${item("ios-v0.8.1")}
            ]""",
        ) as ReleasePageParseResult.Success
        assertEquals(4, parsed.rawCount)
        assertNull(AndroidReleaseSelector.select(parsed.releases))
    }

    @Test
    fun selectedComponentWithMissingDuplicateOrBadAssetsFallsBackToReleasePage() {
        val missingChecksum = ReleaseInfo(tag, "$page/$tag", listOf(assets[0]))
        assertFalse((UpdateCheck.evaluate("0.6.18", missingChecksum) as UpdateCheckResult.UpdateAvailable).download.directApk)

        val duplicateApk = ReleaseInfo(tag, "$page/$tag", listOf(assets[0], assets[0], assets[1]))
        val duplicateTarget = (UpdateCheck.evaluate("0.6.18", duplicateApk) as UpdateCheckResult.UpdateAvailable).download
        assertEquals("$page/$tag", duplicateTarget.url)
        assertFalse(duplicateTarget.directApk)

        val badUrl = ReleaseInfo(tag, "$page/$tag", listOf(
            ReleaseAsset(assetName, "https://evil.example/$assetName"),
            ReleaseAsset("$assetName.sha256", "https://evil.example/$assetName.sha256"),
        ))
        assertFalse((UpdateCheck.evaluate("0.6.18", badUrl) as UpdateCheckResult.UpdateAvailable).download.directApk)
    }

    @Test
    fun apiRateLimitOrFailureFallsBackToWhitelistedLegacyManualTag() = runBlocking {
        for ((status, legacyTag) in listOf(403 to "v0.7.0", 429 to "v0.6.18", 500 to "v0.7.0")) {
            val (_, factory) = fixture(
                mapOf(
                    listUrl(1) to FakeResponse(status),
                    GitHubReleaseClient.LATEST_REDIRECT_URL to FakeResponse(
                        302,
                        location = "$page/$legacyTag",
                    ),
                ),
            )
            val result = GitHubReleaseClient.fetchLatestReleaseWith(factory, pageSize = 2)
            assertTrue("$status should fall back to $legacyTag", result is GitHubReleaseClient.FetchResult.Success)
            val release = (result as GitHubReleaseClient.FetchResult.Success).release
            assertEquals(legacyTag, release.tagName)
            assertEquals("$page/$legacyTag", release.htmlUrl)
            assertTrue(release.assets.isEmpty())
            val update = UpdateCheck.evaluate("0.6.17", release) as UpdateCheckResult.UpdateAvailable
            assertEquals(legacyTag.removePrefix("v"), update.latestVersion)
            assertFalse(update.download.directApk)
            assertEquals("$page/$legacyTag", update.download.url)
        }
    }

    @Test
    fun rateLimitWithoutValidLegacyFallbackKeepsApiFailureClassification() = runBlocking {
        val (_, factory) = fixture(
            mapOf(
                listUrl(1) to FakeResponse(403),
                GitHubReleaseClient.LATEST_REDIRECT_URL to FakeResponse(
                    302,
                    location = "$page/android-v0.7.0",
                ),
            ),
        )
        val result = GitHubReleaseClient.fetchLatestReleaseWith(factory, pageSize = 2)
        assertEquals(
            GitHubReleaseClient.FetchResult.Failure(UpdateFailureKind.RATE_LIMITED, 403, null),
            result,
        )

        val (_, serverError) = fixture(
            mapOf(
                listUrl(1) to FakeResponse(500),
                GitHubReleaseClient.LATEST_REDIRECT_URL to FakeResponse(404),
            ),
        )
        assertEquals(
            GitHubReleaseClient.FetchResult.Failure(UpdateFailureKind.SERVER, 500, null),
            GitHubReleaseClient.fetchLatestReleaseWith(serverError, pageSize = 2),
        )
    }

    @Test
    fun apiPageWithOnlyPrereleasesFallsBackOrReportsNotFound() = runBlocking {
        val onlyPrerelease = """[${item("android-v0.8.0-rc.1")}, ${item("android-v0.8.0", prerelease = true)}]"""
        val (requested, factory) = fixture(
            mapOf(
                listUrl(1, pageSize = 3) to FakeResponse(200, onlyPrerelease.toByteArray()),
                GitHubReleaseClient.LATEST_REDIRECT_URL to FakeResponse(302, location = "$page/v0.6.18"),
            ),
        )
        val result = GitHubReleaseClient.fetchLatestReleaseWith(factory, pageSize = 3)
        assertTrue(result is GitHubReleaseClient.FetchResult.Success)
        assertEquals("v0.6.18", (result as GitHubReleaseClient.FetchResult.Success).release.tagName)
        assertEquals(listOf(listUrl(1, pageSize = 3), GitHubReleaseClient.LATEST_REDIRECT_URL), requested)

        val (_, noFallback) = fixture(mapOf(listUrl(1, pageSize = 3) to FakeResponse(200, onlyPrerelease.toByteArray())))
        val failed = GitHubReleaseClient.fetchLatestReleaseWith(noFallback, pageSize = 3)
        assertTrue(failed is GitHubReleaseClient.FetchResult.Failure)
        assertEquals(UpdateFailureKind.NOT_FOUND, (failed as GitHubReleaseClient.FetchResult.Failure).kind)
    }

    @Test
    fun malformedApiPageIsReportedOrFallsBack() = runBlocking {
        val (_, random) = fixture(mapOf(listUrl(1) to FakeResponse(200, "not json".toByteArray())))
        val failed = GitHubReleaseClient.fetchLatestReleaseWith(random, pageSize = 2)
        assertTrue(failed is GitHubReleaseClient.FetchResult.Failure)
        assertEquals(UpdateFailureKind.PARSE, (failed as GitHubReleaseClient.FetchResult.Failure).kind)

        val (_, empty) = fixture(mapOf(listUrl(1) to FakeResponse(200, "[]".toByteArray())))
        val notFound = GitHubReleaseClient.fetchLatestReleaseWith(empty, pageSize = 2)
        assertEquals(UpdateFailureKind.NOT_FOUND, (notFound as GitHubReleaseClient.FetchResult.Failure).kind)
    }
}