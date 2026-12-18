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
 * 主路径是 GitHub REST API `releases/latest`，它返回真实的 tag 与实际资产列表，
 * 只有元数据中精确存在且唯一的 APK 与同名 `.sha256` 才允许应用内下载。
 * API 被限流或失败时退回 `releases/latest` 的 HTML 302：只取 tag 与发布页地址，
 * 不根据 tag 猜测资产，下载能力退回发布页手工安装。
 * GitHub 强制要求 `User-Agent`；这里只用 `HttpURLConnection`，不引入额外网络依赖，
 * 并设置 10s 连接/读取超时。请求在 [Dispatchers.IO] 执行；所有失败都映射成
 * [FetchResult.Failure]，不向 UI 抛异常。
 */
object GitHubReleaseClient {
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/BBBOND/DSH-Connect/releases/latest"
    const val LATEST_REDIRECT_URL = "https://github.com/BBBOND/DSH-Connect/releases/latest"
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
        // 实际资产只能由 Release 元数据确认；API 失败时退回只含 tag 的发布页信息。
        val api = fetchViaApi()
        if (api is FetchResult.Success) return@withContext api
        val redirect = fetchViaRedirect()
        if (redirect is FetchResult.Success) return@withContext redirect
        api
    }

    private fun fetchViaRedirect(): FetchResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(LATEST_REDIRECT_URL).openConnection() as HttpURLConnection).apply {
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

    private fun fetchViaApi(): FetchResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                return FetchResult.Failure(UpdateFailures.fromHttpStatus(status), status)
            }
            val body = connection.inputStream.use { stream -> readLimited(stream) }
            when (val parsed = ReleaseJson.parse(body)) {
                is ReleaseParseResult.Success -> FetchResult.Success(parsed.release)
                is ReleaseParseResult.Malformed -> FetchResult.Failure(
                    UpdateFailureKind.PARSE,
                    status,
                    parsed.reason,
                )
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
