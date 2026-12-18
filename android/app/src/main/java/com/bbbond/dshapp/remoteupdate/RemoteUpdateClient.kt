package com.bbbond.dshapp.remoteupdate

import com.bbbond.dshapp.web.CleartextGate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.Locale

/** No generated toString: the credential must never be logged. */
class RemoteUpdateRequest(
    val profile: RemoteUpdateProfile,
    val token: String,
    private val current: () -> Boolean,
) {
    suspend fun checkAllowed() {
        currentCoroutineContext().ensureActive()
        if (!CleartextGate.allowed(profile.baseUrl, profile.allowPrivateHttp) || !current()) {
            throw kotlinx.coroutines.CancellationException("Update connection changed")
        }
    }
}

/** 远程更新 API 客户端；测试可替换为内存假实现。 */
interface RemoteUpdateClient {
    /** GET 更新状态。 */
    suspend fun fetch(request: RemoteUpdateRequest): RemoteUpdateFetchResult

    /** POST 触发更新到当前渠道最新版本。 */
    suspend fun start(request: RemoteUpdateRequest): RemoteUpdateStartResult
}

enum class RemoteUpdateNetworkFailure { TIMEOUT, NETWORK }

/** GET 结果分类：仅 [Supported] 携带通过协议校验的网关状态。 */
sealed interface RemoteUpdateFetchResult {
    data class Supported(val status: RemoteUpdateStatus) : RemoteUpdateFetchResult
    /** 404、HTTP 200 HTML、protocol 不匹配、`supported:false`。 */
    data object Unsupported : RemoteUpdateFetchResult
    /** 401：令牌被撤销/非法；静默处理，不弹错误。 */
    data object Unauthorized : RemoteUpdateFetchResult
    data class HttpError(val status: Int) : RemoteUpdateFetchResult
    /** 非 JSON 或字段类型不符合契约。 */
    data object Invalid : RemoteUpdateFetchResult
    data class NetworkError(val kind: RemoteUpdateNetworkFailure) : RemoteUpdateFetchResult
}

/** POST 结果分类。 */
sealed interface RemoteUpdateStartResult {
    /** 202 accepted（job 正常非空；异常响应缺少 job 时由状态持有者立即 GET 补查）。 */
    data class Accepted(val job: RemoteUpdateJob?) : RemoteUpdateStartResult
    /** 409：已有任务（job 可能为 null，表示安装锁被其他进程占用）。 */
    data class Conflict(val job: RemoteUpdateJob?, val error: String?) : RemoteUpdateStartResult
    /** 200 accepted:false / reason up_to_date。 */
    data class UpToDate(val current: String?, val latest: String?) : RemoteUpdateStartResult
    data object Unauthorized : RemoteUpdateStartResult
    data object Unsupported : RemoteUpdateStartResult
    data class HttpError(val status: Int, val message: String? = null) : RemoteUpdateStartResult
    data object Invalid : RemoteUpdateStartResult
    data class NetworkError(val kind: RemoteUpdateNetworkFailure) : RemoteUpdateStartResult
}

/** 规范拼接 `<baseUrl>/__dshctl/v1/dsh/update`：去尾斜杠、忽略 query/fragment，不把 token 拼进 URL。 */
object RemoteUpdateEndpoint {
    const val PATH = "/__dshctl/v1/dsh/update"

    fun resolve(baseUrl: String): String? {
        val uri = try {
            URI(baseUrl.trim())
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.rawUserInfo != null) return null
        val authority = uri.rawAuthority ?: return null
        val basePath = (uri.rawPath ?: "").trimEnd('/')
        return "$scheme://$authority$basePath$PATH"
    }
}

/**
 * 原生 HttpURLConnection 实现：
 * - 只把设备令牌放在内存 `Authorization: Bearer` 头里，不写日志、不拼 URL、不携带 WebView Cookie；
 * - 连接/读取超时均为 5 秒（测试可注入更短值）；
 * - 严格校验 HTTP 200 + JSON + `protocol == 1` + `supported == true`；
 * - 不跟随重定向，避免 Bearer 头被带给其他地址。
 */
class HttpRemoteUpdateClient(
    private val connectTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteUpdateClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetch(request: RemoteUpdateRequest): RemoteUpdateFetchResult =
        withContext(ioDispatcher) {
            val url = RemoteUpdateEndpoint.resolve(request.profile.baseUrl) ?: return@withContext RemoteUpdateFetchResult.Invalid
            var connection: HttpURLConnection? = null
            try {
                connection = open(url, "GET", request.token)
                request.checkAllowed()
                val status = connection.responseCode
                when (status) {
                    200 -> {
                        val body = readLimited(connection.inputStream)
                        parseStatus(body, connection.contentType.orEmpty())
                    }
                    401 -> RemoteUpdateFetchResult.Unauthorized
                    404 -> RemoteUpdateFetchResult.Unsupported
                    else -> RemoteUpdateFetchResult.HttpError(status)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: SocketTimeoutException) {
                RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT)
            } catch (_: IOException) {
                RemoteUpdateFetchResult.NetworkError(RemoteUpdateNetworkFailure.NETWORK)
            } catch (_: Exception) {
                RemoteUpdateFetchResult.Invalid
            } finally {
                connection?.disconnect()
            }
        }

    override suspend fun start(request: RemoteUpdateRequest): RemoteUpdateStartResult =
        withContext(ioDispatcher) {
            val url = RemoteUpdateEndpoint.resolve(request.profile.baseUrl) ?: return@withContext RemoteUpdateStartResult.Invalid
            var connection: HttpURLConnection? = null
            try {
                connection = open(url, "POST", request.token).apply {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                val body = "{}".toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(body.size)
                request.checkAllowed()
                connection.outputStream.use { it.write(body) }
                val status = connection.responseCode
                when (status) {
                    202 -> {
                        val dto = decodeStart(readLimited(responseStream(connection, status))) ?: return@withContext RemoteUpdateStartResult.Invalid
                        if (dto.accepted != true) return@withContext RemoteUpdateStartResult.Invalid
                        RemoteUpdateStartResult.Accepted(dto.job?.toDomain())
                    }
                    200 -> {
                        val dto = decodeStart(readLimited(responseStream(connection, status))) ?: return@withContext RemoteUpdateStartResult.Invalid
                        if (dto.accepted == true) RemoteUpdateStartResult.Accepted(dto.job?.toDomain())
                        else RemoteUpdateStartResult.UpToDate(dto.current, dto.latest)
                    }
                    409 -> {
                        val dto = decodeStart(readLimited(responseStream(connection, status)))
                            ?: return@withContext RemoteUpdateStartResult.HttpError(status)
                        RemoteUpdateStartResult.Conflict(dto.job?.toDomain(), dto.error)
                    }
                    401 -> RemoteUpdateStartResult.Unauthorized
                    404 -> RemoteUpdateStartResult.Unsupported
                    else -> {
                        val dto = decodeStart(readLimited(responseStream(connection, status)))
                        if (status == 400 && dto?.reason == "unsupported") {
                            RemoteUpdateStartResult.Unsupported
                        } else {
                            RemoteUpdateStartResult.HttpError(status, dto?.error ?: dto?.reason)
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: SocketTimeoutException) {
                RemoteUpdateStartResult.NetworkError(RemoteUpdateNetworkFailure.TIMEOUT)
            } catch (_: IOException) {
                RemoteUpdateStartResult.NetworkError(RemoteUpdateNetworkFailure.NETWORK)
            } catch (_: Exception) {
                RemoteUpdateStartResult.Invalid
            } finally {
                connection?.disconnect()
            }
        }

    private fun open(url: String, method: String, token: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", USER_AGENT)
        return connection
    }

    private fun responseStream(connection: HttpURLConnection, status: Int): InputStream? =
        if (status in 200..299) connection.inputStream else connection.errorStream

    private fun parseStatus(body: String, contentType: String): RemoteUpdateFetchResult {
        val trimmed = body.trimStart()
        if (contentType.contains("html", ignoreCase = true) || trimmed.startsWith("<")) {
            return RemoteUpdateFetchResult.Unsupported
        }
        if (trimmed.isEmpty()) return RemoteUpdateFetchResult.Invalid
        val dto = try {
            json.decodeFromString(RemoteUpdateStatusDto.serializer(), body)
        } catch (_: Exception) {
            return RemoteUpdateFetchResult.Invalid
        }
        // 缺少必需字段不是“旧网关”，而是无效响应；明确的非 1 协议/ supported=false 才算不支持。
        val protocol = dto.protocol ?: return RemoteUpdateFetchResult.Invalid
        val supported = dto.supported ?: return RemoteUpdateFetchResult.Invalid
        if (protocol != SUPPORTED_PROTOCOL) return RemoteUpdateFetchResult.Unsupported
        if (!supported) return RemoteUpdateFetchResult.Unsupported
        val current = dto.current ?: return RemoteUpdateFetchResult.Invalid
        val updateAvailable = dto.updateAvailable ?: return RemoteUpdateFetchResult.Invalid
        val job = dto.job?.let { it.toDomain() ?: return RemoteUpdateFetchResult.Invalid }
        val latest = dto.latest
        return RemoteUpdateFetchResult.Supported(
            RemoteUpdateStatus(
                protocol = protocol,
                current = current,
                channel = dto.channel,
                latest = latest,
                updateAvailable = updateAvailable && !latest.isNullOrBlank(),
                checkedAt = dto.checkedAt,
                job = job,
            )
        )
    }

    private fun decodeStart(body: String): RemoteUpdateStartDto? {
        val trimmed = body.trimStart()
        if (trimmed.isEmpty() || trimmed.startsWith("<")) return null
        return try {
            json.decodeFromString(RemoteUpdateStartDto.serializer(), body)
        } catch (_: Exception) {
            null
        }
    }

    private fun readLimited(input: InputStream?): String {
        if (input == null) return ""
        return input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (output.size() < MAX_BODY_BYTES) {
                val wanted = minOf(buffer.size, MAX_BODY_BYTES - output.size())
                val read = stream.read(buffer, 0, wanted)
                if (read < 0) break
                output.write(buffer, 0, read)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }

    @Serializable
    internal data class RemoteUpdateJobDto(
        val id: String = "",
        val state: String = "",
        val target: String? = null,
        val previous: String? = null,
        val updated: Boolean? = null,
        val restarted: Boolean? = null,
        val error: String? = null,
        val startedAt: Long? = null,
        val finishedAt: Long? = null,
    ) {
        fun toDomain(): RemoteUpdateJob? {
            val normalized = state.trim().lowercase(Locale.ROOT)
            if (normalized !in RemoteUpdateJob.ALL_STATES) return null
            return RemoteUpdateJob(
                id = id,
                state = normalized,
                target = target,
                previous = previous,
                updated = updated,
                restarted = restarted,
                error = error,
                startedAt = startedAt,
                finishedAt = finishedAt,
            )
        }
    }

    @Serializable
    internal data class RemoteUpdateStatusDto(
        val protocol: Int? = null,
        val supported: Boolean? = null,
        val current: String? = null,
        val channel: String? = null,
        val latest: String? = null,
        val updateAvailable: Boolean? = null,
        val checkedAt: Long? = null,
        val job: RemoteUpdateJobDto? = null,
    )

    @Serializable
    internal data class RemoteUpdateStartDto(
        val accepted: Boolean? = null,
        val reason: String? = null,
        val job: RemoteUpdateJobDto? = null,
        val error: String? = null,
        val current: String? = null,
        val latest: String? = null,
    )

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000
        const val SUPPORTED_PROTOCOL = 1
        const val USER_AGENT = "DSH-Connect-Android"
        private const val MAX_BODY_BYTES = 512 * 1024
    }
}
