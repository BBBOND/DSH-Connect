package com.bbbond.dshapp.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * GitHub Release 更新源（公开仓库，无需鉴权）。
 *
 * 分组件发布后主路径是 GitHub Releases API 分页列表
 * `GET /repos/BBBOND/DSH-Connect/releases?per_page=N&page=P`：
 * - 按 `android-v` 前缀筛选稳定 Release，跳过 draft、prerelease、`-rc` 与错误前缀；
 * - 跨页比较 SemVer 取最大者，保留原始 tag 用于发布页与资产下载 URL，
 *   去前缀版本用于比较/显示/资产文件名；
 * - 通过真实元数据确认精确且唯一的 APK 与同名 `.sha256` 才允许应用内下载。
 *
 * API 限流、失败或没有匹配 Release 时退回旧版 HTML 302 手工兼容入口
 * （[ReleaseRedirect] 只接受 `v0.7.0`/`v0.6.18` 白名单旧 tag，不猜测资产）。
 * GitHub 强制要求 `User-Agent`；这里只用 `HttpURLConnection`，不引入额外网络依赖，
 * 并设置 10s 连接/读取超时。请求在 [Dispatchers.IO] 执行；所有失败都映射成
 * [FetchResult.Failure]，不向 UI 抛异常。
 */
object GitHubReleaseClient {
    const val RELEASES_API_URL = "https://api.github.com/repos/BBBOND/DSH-Connect/releases"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest"
    const val LATEST_REDIRECT_URL = "https://github.com/BBBOND/DSH-Connect/releases/latest"
    internal const val PAGE_SIZE = 30
    internal const val MAX_PAGES = 10
    internal const val USER_AGENT = "DSH-Connect-Android"
    internal const val CONNECT_TIMEOUT_MS = 10_000
    internal const val READ_TIMEOUT_MS = 10_000
    private const val MAX_BODY_BYTES = 512 * 1024

    sealed interface FetchResult {
        data class Success(val release: ReleaseInfo) : FetchResult
        data class Failure(
            val kind: UpdateFailureKind,
            val status: Int? = null,
            val detail: String? = null,
        ) : FetchResult
    }

    suspend fun fetchLatestRelease(): FetchResult = withContext(Dispatchers.IO) {
        fetchLatestReleaseWith({ it.openConnection() as HttpURLConnection })
    }

    internal suspend fun fetchLatestReleaseWith(
        connectionFactory: (URL) -> HttpURLConnection,
        pageSize: Int = PAGE_SIZE,
        maxPages: Int = MAX_PAGES,
    ): FetchResult = withContext(Dispatchers.IO) {
        val effectivePageSize = pageSize.coerceAtLeast(1)
        val effectiveMaxPages = maxPages.coerceAtLeast(1)
        val api = fetchViaReleasesApi(connectionFactory, effectivePageSize, effectiveMaxPages)
        if (api is FetchResult.Success) return@withContext api
        val legacy = fetchViaRedirect(connectionFactory)
        if (legacy is FetchResult.Success) return@withContext legacy
        api
    }

    private sealed interface BodyResult {
        data class Ok(val body: String) : BodyResult
        data class Failure(val failure: FetchResult.Failure) : BodyResult
    }

    private fun fetchViaReleasesApi(
        connectionFactory: (URL) -> HttpURLConnection,
        pageSize: Int,
        maxPages: Int,
    ): FetchResult {
        var best: AndroidReleaseSelector.Selected? = null
        var page = 1
        while (page <= maxPages) {
            val url = "$RELEASES_API_URL?per_page=$pageSize&page=$page"
            when (val fetched = getJson(url, connectionFactory)) {
                is BodyResult.Failure -> return fetched.failure
                is BodyResult.Ok -> {
                    when (val parsed = ReleaseJson.parsePage(fetched.body)) {
                        is ReleasePageParseResult.Malformed -> return FetchResult.Failure(
                            UpdateFailureKind.PARSE,
                            detail = parsed.reason,
                        )
                        is ReleasePageParseResult.Success -> {
                            val candidate = AndroidReleaseSelector.select(parsed.releases)
                            val current = best
                            if (candidate != null && (current == null || candidate.version > current.version)) {
                                best = candidate
                            }
                            if (parsed.rawCount < pageSize) break
                        }
                    }
                }
            }
            page += 1
        }
        return best?.let { FetchResult.Success(it.release) }
            ?: FetchResult.Failure(UpdateFailureKind.NOT_FOUND, detail = "no stable android release")
    }

    private fun getJson(url: String, connectionFactory: (URL) -> HttpURLConnection): BodyResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = connectionFactory(URL(url)).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                return BodyResult.Failure(
                    FetchResult.Failure(UpdateFailures.fromHttpStatus(status), status),
                )
            }
            val body = connection.inputStream.use { stream -> readLimited(stream) }
            BodyResult.Ok(body)
        } catch (error: SocketTimeoutException) {
            BodyResult.Failure(FetchResult.Failure(UpdateFailureKind.TIMEOUT, detail = "socket timeout"))
        } catch (error: IOException) {
            BodyResult.Failure(
                FetchResult.Failure(UpdateFailures.fromException(error), detail = error.javaClass.simpleName),
            )
        } catch (error: Exception) {
            BodyResult.Failure(
                FetchResult.Failure(UpdateFailureKind.UNKNOWN, detail = error.javaClass.simpleName),
            )
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchViaRedirect(connectionFactory: (URL) -> HttpURLConnection): FetchResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = connectionFactory(URL(LATEST_REDIRECT_URL)).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html")
            }
            val status = connection.responseCode
            val location = connection.getHeaderField("Location")
            when (val resolved = ReleaseRedirect.resolve(status, location)) {
                is RedirectResult.Success -> FetchResult.Success(resolved.release)
                is RedirectResult.Failure -> FetchResult.Failure(resolved.kind, resolved.status, resolved.reason)
            }
        } catch (error: SocketTimeoutException) {
            FetchResult.Failure(UpdateFailureKind.TIMEOUT, detail = "socket timeout")
        } catch (error: IOException) {
            FetchResult.Failure(UpdateFailures.fromException(error), detail = error.javaClass.simpleName)
        } catch (error: Exception) {
            FetchResult.Failure(UpdateFailureKind.UNKNOWN, detail = error.javaClass.simpleName)
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(input: InputStream): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            if (output.size() > MAX_BODY_BYTES) throw IOException("response too large")
        }
        return output.toString(Charsets.UTF_8.name())
    }
}