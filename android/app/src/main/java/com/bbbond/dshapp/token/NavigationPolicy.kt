package com.bbbond.dshapp.token

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * 导航边界：可信范围按精确 Origin（scheme + hostname + 有效端口）加允许的挂载路径前缀判定，
 * 不做 `contains(domain)` 这类可被 `example.com.evil.test` 绕过的判断。
 */
object NavigationPolicy {
    fun origin(url: String): String? = UrlNormalizer.origin(url)

    fun sameOrigin(a: String, b: String): Boolean = origin(a)?.let { it == origin(b) } == true

    /** 入口页判定：同源且路径相同（忽略结尾斜杠差异，忽略 query/fragment）。 */
    fun isEntry(target: String, base: String): Boolean = sameOrigin(target, base) && runCatching {
        canonicalPath(target) == canonicalPath(base)
    }.getOrDefault(false)

    /**
     * 是否位于配置的挂载路径内。`/ui` 与 `/ui/` 视为同一挂载点，但 `/uix` 不属于 `/ui`。
     * 路径先做百分号解码、反斜杠归一与 `.`/`..` 消解，避免 `/ui/../admin` 越过挂载边界。
     */
    fun isWithinMount(target: String, base: String): Boolean {
        if (!sameOrigin(target, base)) return false
        val mount = canonicalPath(base)
        val path = canonicalPath(target)
        if (mount == "/") return true
        return path == mount || path.startsWith("$mount/")
    }

    /** 规范化后的挂载路径（不含结尾斜杠，根为 "/"）。供日志/诊断记录匿名路径用。 */
    fun mountPath(base: String): String? = runCatching { canonicalPath(base) }.getOrNull()

    /**
     * 外链：移除凭据参数与全部已知敏感参数；禁止危险 scheme 与 userInfo；
     * URL（含解码后）任何位置出现当前 token 时拒绝。
     */
    fun externalUrl(url: String, credentialName: String, token: String?): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("https", "http", "mailto", "tel", "sms", "geo")) return null
        if (uri.rawUserInfo != null) return null
        val cleanQuery = uri.rawQuery?.split('&')?.filterNot { pair ->
            val name = runCatching { URLDecoder.decode(pair.substringBefore('='), "UTF-8") }.getOrNull()
                ?: pair.substringBefore('=')
            val value = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: ""
            name.equals(credentialName, ignoreCase = true) ||
                UrlNormalizer.isSensitiveQueryName(name) ||
                (!token.isNullOrEmpty() && value.contains(token))
        }?.joinToString("&")?.ifEmpty { null }
        val raw = buildString {
            append(uri.scheme).append(':')
            if (uri.rawAuthority != null) append("//").append(uri.rawAuthority)
            append(uri.rawPath ?: uri.rawSchemeSpecificPart.substringBefore('?').substringBefore('#'))
            cleanQuery?.let { append('?').append(it) }
            uri.rawFragment?.let { append('#').append(it) }
        }
        if (!token.isNullOrEmpty() && (raw.contains(token) || URLDecoder.decode(raw, "UTF-8").contains(token))) null else raw
    }.getOrNull()

    /**
     * 挂载路径规范化：解码后按 `/` 分段并消解 `.`/`..`，反斜杠按 `/` 处理（与 Chromium special URL 一致）。
     * 越界 `..` 被丢弃而不是逃逸到根之上。
     */
    private fun canonicalPath(url: String): String {
        val path = URI(url).path?.takeIf { it.isNotEmpty() } ?: "/"
        val segments = ArrayDeque<String>()
        for (segment in path.replace('\\', '/').split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast()
                else -> segments.addLast(segment)
            }
        }
        return "/" + segments.joinToString("/")
    }
}
