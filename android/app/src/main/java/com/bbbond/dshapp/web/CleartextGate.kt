package com.bbbond.dshapp.web

import com.bbbond.dshapp.token.CleartextPolicy
import com.bbbond.dshapp.token.UrlNormalizer
import java.net.URI

/**
 * 承载前的明文 HTTP 闸门（设计 §4.3 / §11.2）。
 *
 * - https：放行；
 * - 回环地址（127.0.0.0/8、::1、localhost）：视为设备内部地址，不要求明文 HTTP 开关；
 * - 其他 http：必须显式勾选 `allowPrivateHttp`；授权后不限制 IP 范围或域名。
 *
 * Android 的系统配置提供明文传输能力，连接入口和 WebView 请求使用此策略判断。
 */
object CleartextGate {
    fun allowed(baseUrl: String, allowPrivateHttp: Boolean): Boolean {
        return when (UrlNormalizer.cleartextPolicy(baseUrl, allowPrivateHttp)) {
            CleartextPolicy.secure,
            CleartextPolicy.allowedHttp -> true
            CleartextPolicy.blockedNotConfirmed -> isLoopbackHost(hostOf(baseUrl))
            CleartextPolicy.blockedInvalid -> false
        }
    }

    /** WebView 中的明文请求必须与已选连接精确同源。 */
    fun allowsWebRequest(url: String, scope: TrustScope?, allowPrivateHttp: Boolean): Boolean {
        val scheme = schemeOf(url) ?: return false
        if (scheme != "http") return true
        return scope?.sameOrigin(url) == true && allowed(url, allowPrivateHttp)
    }

    fun isLoopbackHost(host: String?): Boolean {
        val value = host?.trim()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')?.lowercase() ?: return false
        if (value == "localhost" || value.endsWith(".localhost")) return true
        if (value == "::1" || value == "0:0:0:0:0:0:0:1") return true
        val octets = value.split('.')
        if (octets.size == 4 && octets.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) }) {
            val first = octets[0].toIntOrNull() ?: return false
            return first == 127
        }
        return false
    }

    private fun schemeOf(url: String): String? =
        runCatching { URI(url.trim()).scheme?.lowercase() }.getOrNull()

    private fun hostOf(url: String): String? =
        runCatching { URI(url.trim()).host }.getOrNull()
}
