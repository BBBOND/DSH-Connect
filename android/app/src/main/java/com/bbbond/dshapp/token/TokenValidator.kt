package com.bbbond.dshapp.token

import com.bbbond.dshapp.web.CleartextGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

enum class ValidationResultKind { reachable, rejected, blocked, notFound, untrustedTls, networkUnreachable, invalidUrl }

data class ValidationResult(val kind: ValidationResultKind, val detail: String? = null, val certificateFingerprint: String? = null) {
    val isReachable: Boolean get() = kind == ValidationResultKind.reachable
}

/**
 * GET 入口校验：无 cookie、无跨源重定向、不把凭据带给重定向目标。
 *
 * TLS 策略（设计文档 §5.3 / §11.1）：始终使用系统 TrustManager 与系统 HostnameVerifier，
 * TLS 错误一律归类为 [ValidationResultKind.untrustedTls] 并拒绝；不存在“传入指纹就放行”的路径。
 * 指纹只作为诊断信息返回给 UI，供用户核对服务端证书，不参与信任决策。
 */
class TokenValidator(private val fetchStatus: ((String) -> Int)? = null) {
    suspend fun validate(url: String, allowPrivateHttp: Boolean = false): ValidationResult = withContext(Dispatchers.IO) {
        if (TokenUrl.parse(url) == null) return@withContext ValidationResult(ValidationResultKind.invalidUrl)
        if (!CleartextGate.allowed(url, allowPrivateHttp)) return@withContext ValidationResult(ValidationResultKind.blocked)
        var presentedFingerprint: String? = null
        try {
            if (fetchStatus != null) return@withContext classifyStatus(fetchStatus.invoke(url))
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "DSHApp/0.1")
                if (connection is HttpsURLConnection) {
                    val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                        init(null as KeyStore?)
                    }.trustManagers.filterIsInstance<X509TrustManager>().first()
                    // 只记录诊断指纹，然后把校验完全交给系统信任链；不 pin、不忽略、不提供放行开关。
                    val observing = object : X509TrustManager {
                        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
                        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = system.checkClientTrusted(chain, type)
                        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                            chain.firstOrNull()?.let { presentedFingerprint = fingerprint(it.encoded) }
                            system.checkServerTrusted(chain, type)
                        }
                    }
                    connection.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(observing), null) }.socketFactory
                }
                classifyStatus(connection.responseCode)
            } finally {
                connection.disconnect()
            }
        } catch (_: SSLException) {
            ValidationResult(ValidationResultKind.untrustedTls, certificateFingerprint = presentedFingerprint)
        } catch (_: SocketTimeoutException) {
            ValidationResult(ValidationResultKind.networkUnreachable)
        } catch (_: IOException) {
            ValidationResult(ValidationResultKind.networkUnreachable)
        } catch (_: SecurityException) {
            ValidationResult(ValidationResultKind.networkUnreachable)
        }
    }

    companion object {
        fun fingerprint(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun classifyStatus(code: Int): ValidationResult = when (code) {
            in 200..399 -> ValidationResult(ValidationResultKind.reachable)
            401 -> ValidationResult(ValidationResultKind.rejected)
            403 -> ValidationResult(ValidationResultKind.blocked)
            404 -> ValidationResult(ValidationResultKind.notFound)
            else -> ValidationResult(ValidationResultKind.networkUnreachable)
        }
    }
}
