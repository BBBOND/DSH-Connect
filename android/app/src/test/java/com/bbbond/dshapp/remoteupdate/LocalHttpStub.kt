package com.bbbond.dshapp.remoteupdate

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * JVM 单测用的最小 HTTP 服务（纯 `ServerSocket`，不依赖 `com.sun.net.httpserver`，
 * 因为 Android 单测编译类路径不暴露该模块）。每个连接只处理一个请求并 `Connection: close`。
 */
internal data class StubResponse(
    val status: Int,
    val body: String = "",
    val contentType: String = "application/json",
    val location: String? = null,
)

internal data class StubRecord(
    val method: String,
    val uri: String,
    val authorization: List<String>,
    val cookie: String?,
    val body: String,
    val contentType: String?,
)

internal class LocalHttpStub {
    private var server: ServerSocket? = null
    val requests = CopyOnWriteArrayList<StubRecord>()

    @Volatile
    var responder: (StubRecord) -> StubResponse = { StubResponse(404, "not found") }

    val baseUrl: String get() = "http://127.0.0.1:${server!!.localPort}"

    fun start() {
        val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = socket
        thread(isDaemon = true, name = "local-http-stub") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true, name = "local-http-stub-conn") { serve(client) }
            }
        }
    }

    fun stop() {
        try {
            server?.close()
        } catch (_: Exception) {
            // ignore
        }
        server = null
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val headers = mutableMapOf<String, MutableList<String>>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers.getOrPut(line.substring(0, idx).trim().lowercase()) { mutableListOf() }
                        .add(line.substring(idx + 1).trim())
                }
            }
            val contentLength = headers["content-length"]?.firstOrNull()?.toIntOrNull() ?: 0
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val record = StubRecord(
                method = parts[0],
                uri = parts[1],
                authorization = headers["authorization"].orEmpty(),
                cookie = headers["cookie"]?.firstOrNull(),
                body = bodyBytes.copyOf(read).toString(Charsets.UTF_8),
                contentType = headers["content-type"]?.firstOrNull(),
            )
            requests += record
            val response = responder(record)
            val bytes = response.body.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
                append("Content-Type: ${response.contentType}\r\n")
                append("Content-Length: ${bytes.size}\r\n")
                response.location?.let { append("Location: $it\r\n") }
                append("Connection: close\r\n\r\n")
            }
            output.write(head.toByteArray(Charsets.ISO_8859_1))
            output.write(bytes)
            output.flush()
        } catch (_: Exception) {
            // client timed out / closed early
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
                // ignore
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().removeSuffix("\r")
            sb.append(b.toChar())
        }
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        409 -> "Conflict"
        500 -> "Internal Server Error"
        else -> "Status"
    }
}
