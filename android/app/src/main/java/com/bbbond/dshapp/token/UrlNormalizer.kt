package com.bbbond.dshapp.token

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * 规范化后的入口 URL。属于可持久化的非敏感数据。
 *
 * 规则（设计文档 §4.3 / §11.1）：
 * - 仅接受 http/https；拒绝 userInfo、非法端口、重复 token；
 * - 丢弃 fragment（fragment 常被 SPA 用来携带会话/跳转信息，不能进 baseUrl）；
 * - 丢弃已知敏感 query 参数（token / access_token / code / password / signature …）；
 * - 保留非敏感 query 的原始顺序与编码；
 * - 保留合法路径与结尾斜杠（`https://host/ui/` 不会被改写成 `/ui`）；
 * - 空路径规范为 `/`。
 */
data class NormalizedUrl(
    val baseUrl: String,
    val credentialParamName: String?,
    val token: String?,
    val strippedSensitiveParams: List<String> = emptyList(),
    val hadFragment: Boolean = false,
)

/** HTTP 明文策略：默认拒绝；仅允许用户显式确认的私有网络 HTTP。 */
enum class CleartextPolicy {
    /** https，正常放行。 */
    secure,

    /** http + 显式 allowPrivateHttp + 私有地址，按用户确认放行。 */
    allowedPrivate,

    /** http 公网地址：即使勾选 allowPrivateHttp 也拒绝。 */
    blockedPublic,

    /** http 私有地址但用户未显式确认。 */
    blockedNotConfirmed,
}

object UrlNormalizer {
    /** 主页展示与复制共用的公开地址。保留端口和路径，移除所有查询参数及片段。 */
    fun displayAddress(raw: String): String? = normalize(raw)?.baseUrl?.substringBefore('?')

    /** DSH 启动凭据参数名固定为 token（docs/shared/token-url.md）。 */
    const val CREDENTIAL_PARAM = "token"

    /**
     * 绝不允许落库/回放的敏感 query 参数（小写比较）。
     * 过宽会破坏正常部署参数，因此只列认证/会话类名称。
     */
    private val SENSITIVE_PARAMS = setOf(
        "token",
        "access_token",
        "refresh_token",
        "id_token",
        "auth",
        "authorization",
        "password",
        "passwd",
        "secret",
        "client_secret",
        "api_key",
        "apikey",
        "session",
        "sessionid",
        "session_id",
        "sig",
        "signature",
        "jwt",
        "credential",
        "code",
        "ticket",
    )

    /** 解析并规范化；非法返回 null。 */
    fun normalize(raw: String): NormalizedUrl? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val authority = uri.rawAuthority ?: return null
        val host = uri.host
        if (host.isNullOrEmpty()) return null
        // 凭据不得出现在 URL 的 user@host 段。
        if (uri.rawUserInfo != null) return null
        if (uri.port == -2) return null
        if (uri.port != -1 && uri.port !in 0..65535) return null
        if (uri.port == -1 && explicitPortWritten(authority)) return null

        val rawPath = uri.rawPath
        val path = if (rawPath.isNullOrEmpty()) "/" else rawPath
        val pairs = uri.rawQuery?.split("&")?.filter { it.isNotEmpty() } ?: emptyList()

        val parsedPairs = pairs.map { pair ->
            val rawName = pair.substringBefore('=')
            val name = decode(rawName) ?: return null
            val hasValue = pair.contains('=')
            val value = if (hasValue) decode(pair.substringAfter('=')) ?: return null else null
            QueryPair(raw = pair, name = name, nameLower = name.lowercase(Locale.ROOT), value = value)
        }
        if (parsedPairs.count { it.nameLower == CREDENTIAL_PARAM } > 1) return null

        val credential = parsedPairs.firstOrNull { it.nameLower == CREDENTIAL_PARAM }
        val stripped = parsedPairs
            .filter { it.nameLower in SENSITIVE_PARAMS && it.nameLower != CREDENTIAL_PARAM }
            .map { it.nameLower }
            .distinct()
        val kept = parsedPairs.filterNot { it.nameLower in SENSITIVE_PARAMS }

        val baseUrl = buildString {
            append(scheme).append("://").append(authority).append(path)
            if (kept.isNotEmpty()) append('?').append(kept.joinToString("&") { it.raw })
        }
        return NormalizedUrl(
            baseUrl = baseUrl,
            credentialParamName = if (credential != null) CREDENTIAL_PARAM else null,
            token = credential?.value?.ifEmpty { null },
            strippedSensitiveParams = stripped,
            hadFragment = uri.rawFragment != null,
        )
    }

    fun isCredentialUrl(raw: String): Boolean = normalize(raw)?.credentialParamName != null

    /** 精确 scheme + host + 有效端口 origin；非法返回 null。 */
    fun origin(url: String): String? {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (uri.rawUserInfo != null || uri.port == -2 || uri.port !in -1..65535) return null
        val port = when {
            uri.port != -1 -> uri.port
            scheme == "https" -> 443
            else -> 80
        }
        return "$scheme://$host:$port"
    }

    fun scheme(url: String): String? = try {
        URI(url).scheme?.lowercase(Locale.ROOT)
    } catch (_: Exception) {
        null
    }

    fun host(url: String): String? = try {
        URI(url).host
    } catch (_: Exception) {
        null
    }

    /**
     * HTTP 明文是否可用：https 恒可用；http 必须显式确认且目标是私有网络地址。
     * 公网 HTTP 无论是否勾选都不放行（设计文档 §11.2）。
     */
    fun cleartextPolicy(url: String, allowPrivateHttp: Boolean): CleartextPolicy {
        val scheme = scheme(url) ?: return CleartextPolicy.blockedPublic
        if (scheme == "https") return CleartextPolicy.secure
        if (scheme != "http") return CleartextPolicy.blockedPublic
        val host = host(url) ?: return CleartextPolicy.blockedPublic
        if (!isPrivateHost(host)) return CleartextPolicy.blockedPublic
        return if (allowPrivateHttp) CleartextPolicy.allowedPrivate else CleartextPolicy.blockedNotConfirmed
    }

    fun allowsCleartext(url: String, allowPrivateHttp: Boolean): Boolean = when (cleartextPolicy(url, allowPrivateHttp)) {
        CleartextPolicy.secure, CleartextPolicy.allowedPrivate -> true
        CleartextPolicy.blockedPublic, CleartextPolicy.blockedNotConfirmed -> false
    }

    /** 是否为禁止持久化/转发的敏感 query 参数名。 */
    fun isSensitiveQueryName(name: String): Boolean = name.lowercase(Locale.ROOT) in SENSITIVE_PARAMS

    /**
     * 最坏情况兜底：即使 URL 语法不合法、[normalize] 拒绝，也绝不把 fragment 或敏感参数原样落库。
     * 只做字符串级剔除，不尝试修正 URL。
     */
    fun stripSensitive(raw: String): String {
        val withoutFragment = raw.substringBefore('#')
        val queryIndex = withoutFragment.indexOf('?')
        if (queryIndex < 0) return withoutFragment
        val head = withoutFragment.substring(0, queryIndex)
        val kept = withoutFragment.substring(queryIndex + 1)
            .split('&')
            .filter { it.isNotEmpty() }
            .filterNot { pair ->
                val name = decode(pair.substringBefore('=')) ?: pair.substringBefore('=')
                isSensitiveQueryName(name)
            }
        return if (kept.isEmpty()) head else "$head?${kept.joinToString("&")}"
    }

    /**
     * 私有/本地网络判定（不做 DNS 解析，只按字面量）。覆盖 RFC1918、回环、链路本地、
     * CGNAT/ Tailscale 100.64/10、IPv6 ULA/链路本地，以及单标签 mDNS 名称与常见内网后缀。
     */
    fun isPrivateHost(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost")) return true
        if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".internal") ||
            host.endsWith(".localdomain") || host.endsWith(".intranet") || host.endsWith(".home.arpa") ||
            host.endsWith(".ts.net") || host.endsWith(".tailnet")
        ) {
            return true
        }
        // 接受单标签内网名，排除可能被浏览器按其他进制解释的数字地址。
        if (!host.contains('.') && !host.contains(':')) {
            return !host.all(Char::isDigit) &&
                !(host.startsWith("0x") && host.drop(2).all { it in '0'..'9' || it in 'a'..'f' })
        }
        parseIpv4(host)?.let { return it.isPrivate }
        return isPrivateIpv6(host)
    }

    private data class QueryPair(val raw: String, val name: String, val nameLower: String, val value: String?)

    private fun decode(encoded: String): String? =
        runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull()

    private data class Ipv4(val octets: IntArray) {
        val isPrivate: Boolean
            get() {
                val a = octets[0]
                val b = octets[1]
                return a == 10 ||
                    (a == 172 && b in 16..31) ||
                    (a == 192 && b == 168) ||
                    a == 127 ||
                    (a == 169 && b == 254) ||
                    (a == 100 && b in 64..127)
            }
    }

    private fun parseIpv4(host: String): Ipv4? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() } ||
                part.length > 1 && part.startsWith('0')
            ) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            octets[index] = value
        }
        return Ipv4(octets)
    }

    private fun isPrivateIpv6(host: String): Boolean {
        if (!host.contains(':')) return false
        val normalized = host.lowercase(Locale.ROOT)
        if (normalized == "::1" || normalized == "0:0:0:0:0:0:0:1") return true
        // 仅按字面量前缀判断，避免任何 DNS 解析。
        val firstGroup = normalized.substringBefore(':').ifEmpty { "0" }
        val first = firstGroup.toIntOrNull(16) ?: return false
        return when {
            first and 0xFE00 == 0xFC00 -> true // fc00::/7 ULA
            first and 0xFFC0 == 0xFE80 -> true // fe80::/10 链路本地
            else -> false
        }
    }

    /** authority 在 host 之后是否显式写了端口但解析不出数字（IPv6 需跳过 ]）。 */
    private fun explicitPortWritten(authority: String): Boolean {
        val afterHost = if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end < 0) return true
            authority.substring(end + 1)
        } else {
            authority
        }
        return afterHost.contains(':')
    }
}
