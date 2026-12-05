package com.bbbond.dshapp.web

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

enum class DownloadAction { SAVE, REFUSE }

enum class DownloadReason { SAME_SCOPE, BLOB, DATA_URL, OUTSIDE_SCOPE, UNSAFE_SCHEME, INVALID }

/** 一次下载请求的判定结果；纯数据，可在单测里直接断言。 */
data class DownloadSpec(
    val action: DownloadAction,
    val reason: DownloadReason,
    val url: String?,
    val suggestedName: String,
    val mimeType: String,
)

data class RedirectCheck(val allowed: Boolean, val target: String?, val reason: DownloadReason?)

/**
 * 下载策略（设计 §7.3「下载的特殊边界」）：
 * - 只有与 Profile 精确同源的 http(s) 下载才进入原生保存流程；DSH 的下载/API 端点可能位于挂载前缀之外，
 * - 每一次重定向都重新校验，跳出可信范围立即拒绝，绝不把 Cookie 带过去；
 * - 原始 `blob:` / `data:` 地址不交给外部应用；内容只经同源消息桥进入 SAF；
 * - 文件名来自页面时按白名单清洗，防路径穿越与控制字符。
 */
object DownloadPolicy {
    private const val MAX_NAME_LENGTH = 120
    private val MIME_PATTERN = Regex("^[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*$")
    private val CONTROL_CHARS = Regex("[\\u0000-\\u001f\\u007f]")

    fun plan(
        rawUrl: String?,
        contentDisposition: String?,
        mimeType: String?,
        scope: TrustScope?,
    ): DownloadSpec {
        val name = suggestFileName(rawUrl, contentDisposition, mimeType)
        val mime = normalizeMime(mimeType)
        if (rawUrl.isNullOrBlank()) {
            return DownloadSpec(DownloadAction.REFUSE, DownloadReason.INVALID, null, name, mime)
        }
        return when (schemeOf(rawUrl)) {
            "blob" -> DownloadSpec(DownloadAction.REFUSE, DownloadReason.BLOB, null, name, mime)
            "data" -> DownloadSpec(DownloadAction.REFUSE, DownloadReason.DATA_URL, null, name, mime)
            "http", "https" ->
                if (scope?.sameOrigin(rawUrl) == true) {
                    DownloadSpec(DownloadAction.SAVE, DownloadReason.SAME_SCOPE, rawUrl, name, mime)
                } else {
                    DownloadSpec(DownloadAction.REFUSE, DownloadReason.OUTSIDE_SCOPE, null, name, mime)
                }
            else -> DownloadSpec(DownloadAction.REFUSE, DownloadReason.UNSAFE_SCHEME, null, name, mime)
        }
    }

    /** 每次重定向后重新判定：只允许同源目标；跨源立即拒绝，不携带 Cookie。 */
    fun redirect(currentUrl: String, location: String?, scope: TrustScope?): RedirectCheck {
        if (location.isNullOrBlank()) return RedirectCheck(false, null, DownloadReason.INVALID)
        val target = runCatching { URI(currentUrl).resolve(location.trim()).toString() }.getOrNull()
            ?: return RedirectCheck(false, null, DownloadReason.INVALID)
        if (schemeOf(target) !in setOf("http", "https")) {
            return RedirectCheck(false, target, DownloadReason.UNSAFE_SCHEME)
        }
        if (scope == null || !scope.sameOrigin(target)) {
            return RedirectCheck(false, target, DownloadReason.OUTSIDE_SCOPE)
        }
        return RedirectCheck(true, target, null)
    }

    /** 只有与 Profile 同源的 URL 才允许附上对应 Profile 的 Cookie；下载端点可位于挂载前缀之外。 */
    fun canSendCookie(url: String?, scope: TrustScope?): Boolean = scope?.sameOrigin(url) == true

    fun normalizeMime(mimeType: String?): String {
        val candidate = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (MIME_PATTERN.matches(candidate)) candidate else "application/octet-stream"
    }

    fun suggestFileName(rawUrl: String?, contentDisposition: String?, mimeType: String?): String {
        val fromHeader = contentDisposition?.let { header ->
            // RFC 5987: filename*=UTF-8''name
            val extended = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
            val plain = Regex("filename\\s*=\\s*(\"[^\"]*\"|[^;]+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)
            (extended ?: plain)?.let { decodeHeaderValue(it) }
        }
        val fromPath = rawUrl?.let { raw ->
            runCatching { URI(raw).rawPath }.getOrNull()
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() }
                ?.let { decode(it) }
        }
        val base = sanitizeFileName(fromHeader) ?: sanitizeFileName(fromPath) ?: "download"
        return ensureExtension(base, mimeType)
    }

    fun sanitizeFileName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var name = raw.substringAfterLast('/').substringAfterLast('\\')
        name = CONTROL_CHARS.replace(name, "_")
            .replace(':', '_')
            .replace('*', '_')
            .replace('?', '_')
            .replace('"', '_')
            .replace('<', '_')
            .replace('>', '_')
            .replace('|', '_')
            .trim()
            .trim('.')
            .trim('_', ' ', '.')
            .trim()
        if (name.isEmpty()) return null
        val dot = name.lastIndexOf('.')
        if (name.length > MAX_NAME_LENGTH || dot in 1 until name.length - 1 && name.length - dot > 16) {
            name = if (dot in 1 until name.length - 1) {
                val extension = unicodePrefix(name.substring(dot), 16)
                unicodePrefix(name.substring(0, dot), MAX_NAME_LENGTH - extension.length) + extension
            } else {
                unicodePrefix(name, MAX_NAME_LENGTH)
            }
        }
        return name.ifEmpty { null }
    }

    private fun unicodePrefix(value: String, limit: Int): String {
        var end = minOf(value.length, limit)
        if (end > 0 && end < value.length && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
        return value.substring(0, end)
    }

    fun schemeOf(url: String?): String? {
        val value = url?.trim().orEmpty()
        val colon = value.indexOf(':')
        if (colon <= 0) return null
        val scheme = value.substring(0, colon).lowercase(Locale.ROOT)
        return if (scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) scheme else null
    }

    private fun decodeHeaderValue(value: String): String {
        val unquoted = value.trim().removeSurrounding("\"")
        // filename*=UTF-8''%E4%B8%AD
        val charsetSeparated = unquoted.split("''", limit = 2)
        return if (charsetSeparated.size == 2) decode(charsetSeparated[1]) else decode(unquoted)
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)

    /** 已经清洗过的文件名，缺扩展名时按 MIME 补一个。 */
    fun ensureExtension(name: String, mimeType: String?): String {
        if (name.contains('.')) return name
        val extension = extensionForMime(mimeType)
        return if (extension.isBlank()) name else "${unicodePrefix(name, MAX_NAME_LENGTH - extension.length - 1)}.$extension"
    }

    private fun extensionForMime(mimeType: String?): String = when (normalizeMime(mimeType)) {
        "text/plain" -> "txt"
        "text/csv" -> "csv"
        "application/json" -> "json"
        "application/pdf" -> "pdf"
        "application/zip" -> "zip"
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> ""
    }
}
