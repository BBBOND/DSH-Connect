package com.bbbond.dshapp.stub

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

/** 请求快照。headers 的 key 一律小写。 */
data class StubRequest(
    val method: String,
    val path: String,
    val query: String,
    val headers: Map<String, String>,
) {
    fun queryParam(name: String): String? =
        query.split('&').filter { it.isNotEmpty() }
            .map { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
            .toMap()[name]

    fun header(name: String): String? = headers[name.lowercase()]
}

data class StubResponse(
    val status: Int = 200,
    val body: String = "",
    val contentType: String = "text/html; charset=utf-8",
    val headers: List<Pair<String, String>> = emptyList(),
    /** 非空表示 SSE：逐行 data: 推送（每行间隔 400ms），随后断开。 */
    val sseLines: List<String>? = null,
)

/**
 * 仪器测试用的最小 HTTP(S) 服务：127.0.0.1 回环、逐请求 Connection: close。
 * 每个用例注入 handler 模拟 DSH 入口/页面/错误响应，并记录收到的请求供断言。
 */
class StubHttpServer(
    private val tls: SSLContext? = null,
    private val bindHost: String = "127.0.0.1",
    private val originHost: String = bindHost,
) {
    private var server: ServerSocket? = null
    var handler: (StubRequest) -> StubResponse = { StubResponse() }
    val requests = CopyOnWriteArrayList<StubRequest>()
    val port: Int get() = server?.localPort ?: -1
    val origin: String get() = (if (tls != null) "https" else "http") + "://$originHost:$port"

    fun start() {
        val socket = if (tls == null) {
            ServerSocket(0, 50, InetAddress.getByName(bindHost))
        } else {
            tls.serverSocketFactory.createServerSocket(0, 50, InetAddress.getByName(bindHost)) as SSLServerSocket
        }
        server = socket
        Thread {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                Thread { handle(client) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true; name = "stub-http" }.start()
    }

    fun stop() {
        server?.close()
        server = null
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val target = parts[1]
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "")
            val request = StubRequest(parts[0], path, query, headers)
            requests += request
            val response = handler(request)
            val bodyBytes = response.body.toByteArray(Charsets.UTF_8)
            val head = StringBuilder("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
                .append("Content-Type: ${response.contentType}\r\n")
                .append("Cache-Control: no-store\r\n")
                .append(if (response.sseLines == null) "Content-Length: ${bodyBytes.size}\r\n" else "")
                .apply { response.headers.forEach { (k, v) -> append("$k: $v\r\n") } }
                .append("Connection: close\r\n\r\n")
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            output.write(bodyBytes)
            output.flush()
            response.sseLines?.forEach { line ->
                output.write("data: $line\n\n".toByteArray(Charsets.UTF_8))
                output.flush()
                Thread.sleep(400)
            }
        } catch (_: Exception) {
            // 客户端提前断开等场景忽略
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buffer.isEmpty()) null else buffer.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) buffer.append(b.toChar())
        }
        return buffer.toString()
    }

    companion object {
        private fun reason(status: Int): String = when (status) {
            200 -> "OK"; 204 -> "No Content"; 302 -> "Found"; 303 -> "See Other"
            401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 500 -> "Internal Server Error"
            else -> "Status"
        }

        /** 从 androidTest assets 的 PKCS12 读取自签证书，构造 HTTPS 用 SSLContext。 */
        fun selfSignedContext(instrumentationContext: Context, assetName: String = "selfsigned.p12", password: String = "dshpass"): SSLContext {
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                instrumentationContext.assets.open(assetName).use { load(it, password.toCharArray()) }
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password.toCharArray())
            }
            return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        }

        /** 从 keystore 读取证书 DER 的 SHA-256（用于断言 UI 展示的指纹）。 */
        fun selfSignedFingerprint(instrumentationContext: Context, assetName: String = "selfsigned.p12", password: String = "dshpass"): String {
            val keyStore = KeyStore.getInstance("PKCS12").apply {
                instrumentationContext.assets.open(assetName).use { load(it, password.toCharArray()) }
            }
            val cert = keyStore.getCertificate(keyStore.aliases().nextElement())
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
