package com.bbbond.dshapp.token

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 启动 URL 解析结果。
 *
 * [baseUrl] 是可持久化的非敏感入口：已剥离凭据参数、全部已知敏感参数与 fragment，
 * 保留路径（含结尾斜杠）与非敏感 query 的原始编码。
 */
data class ParsedLaunchUrl(
    val baseUrl: String,
    val credentialParamName: String?,
    val token: String?,
    /** 被移除的敏感参数名（已小写），供 UI 提示“已丢弃敏感参数”。 */
    val strippedSensitiveParams: List<String> = emptyList(),
    /** 输入里是否带过 fragment；fragment 一律不进入 baseUrl。 */
    val hadFragment: Boolean = false,
)

/**
 * Token URL 解析与组装（纯 JDK，便于 JVM 单测）。
 * 规则见 docs/shared/token-url.md 与设计文档 §4.3：规范化、去 fragment、去敏感参数、
 * 保留合法路径前缀与结尾斜杠；返回的明文 token 只允许由凭据库加密后保存。
 */
object TokenUrl {
    const val CREDENTIAL_PARAM = UrlNormalizer.CREDENTIAL_PARAM

    /** 解析完整启动 URL。非法（非 http(s)、含 userInfo、重复 token、非法端口）返回 null。 */
    fun parse(raw: String): ParsedLaunchUrl? {
        val normalized = UrlNormalizer.normalize(raw) ?: return null
        return ParsedLaunchUrl(
            baseUrl = normalized.baseUrl,
            credentialParamName = normalized.credentialParamName,
            token = normalized.token,
            strippedSensitiveParams = normalized.strippedSensitiveParams,
            hadFragment = normalized.hadFragment,
        )
    }

    /** 组装启动 URL：token 插在 fragment 之前（正常 baseUrl 已无 fragment）。 */
    fun assemble(baseUrl: String, credentialParamName: String?, token: String?): String {
        if (credentialParamName.isNullOrEmpty() || token.isNullOrEmpty()) return baseUrl
        val encoded = encodeToken(token)
        val hashIndex = baseUrl.indexOf('#')
        val beforeFragment = if (hashIndex >= 0) baseUrl.substring(0, hashIndex) else baseUrl
        val fragment = if (hashIndex >= 0) baseUrl.substring(hashIndex) else ""
        val separator = if (beforeFragment.contains('?')) "&" else "?"
        return "$beforeFragment$separator$credentialParamName=$encoded$fragment"
    }

    /** 是否为含凭据参数的 http(s) URL（剪贴板检测用）。非法 URL 返回 false。 */
    fun isCredentialUrl(raw: String): Boolean = UrlNormalizer.isCredentialUrl(raw)

    /** 防止将令牌误当成普通路径或其他查询参数写入入口地址。 */
    internal fun containsTokenInPathOrQuery(baseUrl: String, token: String): Boolean {
        if (token.isBlank()) return false
        val uri = runCatching { URI(baseUrl) }.getOrNull() ?: return true
        return decode(uri.rawPath.orEmpty()).contains(token) || decode(uri.rawQuery.orEmpty()).contains(token)
    }

    private fun decode(raw: String): String =
        runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    /** RFC 3986 query 编码：URLEncoder 是 form 编码（空格为 +），转换为 %20。 */
    internal fun encodeToken(token: String): String =
        URLEncoder.encode(token, "UTF-8").replace("+", "%20")
}
