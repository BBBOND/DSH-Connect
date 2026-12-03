package com.bbbond.dshapp.token

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 任务 5.3 / 8.1 验证：解析拆分凭据参数、保留路径前缀与非凭据 query（原始编码）、
/// 组装可逆；严格校验：userInfo / 重复 token / 非法端口拒绝；编码含 + % &。
class TokenUrlTest {
    @Test
    fun parseSplitsCredentialParam() {
        val parsed = TokenUrl.parse("https://dsh.example.com:8443/ui/?token=abc123")!!
        assertEquals("https://dsh.example.com:8443/ui/", parsed.baseUrl)
        assertEquals("token", parsed.credentialParamName)
        assertEquals("abc123", parsed.token)
    }

    @Test
    fun parseKeepsPathPrefixAndOtherQuery() {
        val parsed = TokenUrl.parse("https://example.com/ui/?foo=bar&token=t1&baz=qux")!!
        assertEquals("https://example.com/ui/?foo=bar&baz=qux", parsed.baseUrl)
        assertEquals("t1", parsed.token)
    }

    @Test
    fun parseNormalizesEmptyPath() {
        val parsed = TokenUrl.parse("https://example.com?token=t")!!
        assertEquals("https://example.com/", parsed.baseUrl)
    }

    @Test
    fun parseRejectsNonHttpAndGarbage() {
        assertNull(TokenUrl.parse("ftp://example.com/?token=t"))
        assertNull(TokenUrl.parse("not a url"))
        assertNull(TokenUrl.parse(""))
    }

    @Test
    fun parseUrlWithoutTokenKeepsBaseUrl() {
        val parsed = TokenUrl.parse("https://example.com/ui/")!!
        assertNull(parsed.credentialParamName)
        assertNull(parsed.token)
        assertEquals("https://example.com/ui/", parsed.baseUrl)
    }

    // ---- 严格校验：userInfo / 重复 token / 非法端口 ----

    @Test
    fun parseRejectsUserInfo() {
        assertNull(TokenUrl.parse("https://user:pass@example.com/ui/?token=t"))
        assertNull(TokenUrl.parse("https://user@example.com/ui/?token=t"))
    }

    @Test
    fun parseRejectsDuplicateToken() {
        assertNull(TokenUrl.parse("https://example.com/ui/?token=a&token=b"))
    }

    @Test
    fun parseRejectsInvalidPort() {
        assertNull(TokenUrl.parse("https://example.com:99999/ui/?token=t"))
        assertNull(TokenUrl.parse("https://example.com:-1/ui/?token=t"))
        assertNull(TokenUrl.parse("https://example.com:abc/ui/?token=t"))
        assertNull(TokenUrl.parse("https://example.com:/ui/?token=t"))
    }

    @Test
    fun parseAcceptsValidPortsAndDefault() {
        assertEquals("token", TokenUrl.parse("https://example.com:8443/ui/?token=t")!!.credentialParamName)
        assertEquals("token", TokenUrl.parse("https://[::1]:8443/ui/?token=t")!!.credentialParamName)
        assertEquals("token", TokenUrl.parse("https://example.com/ui/?token=t")!!.credentialParamName)
    }

    @Test
    fun parseTokenWithoutValueTreatedAsMissing() {
        val parsed = TokenUrl.parse("https://example.com/ui/?token")!!
        assertEquals("token", parsed.credentialParamName)
        assertNull(parsed.token)
        val empty = TokenUrl.parse("https://example.com/ui/?token=")!!
        assertNull(empty.token)
    }

    @Test
    fun parseDecodesUrlEncodedTokenValue() {
        val parsed = TokenUrl.parse("https://example.com/ui/?token=a%20b%2Bc%26d%25e")!!
        assertEquals("a b+c&d%e", parsed.token)
    }

    @Test
    fun parsePreservesRawQueryEncoding() {
        // 非凭据参数保留原始编码：+ 不转空格、%XX 不解码
        val parsed = TokenUrl.parse("https://example.com/ui/?q=a+b%26c&token=t")!!
        assertEquals("https://example.com/ui/?q=a+b%26c", parsed.baseUrl)
    }

    @Test
    fun parseRejectsBadPercentEncoding() {
        // 坏 % 序列在 URI 解析层即非法，整个 URL 拒绝
        assertNull(TokenUrl.parse("https://example.com/ui/?token=a%zz"))
    }

    @Test
    fun parseDropsFragmentFromPersistedBaseUrl() {
        val parsed = TokenUrl.parse("https://example.com/ui/?token=t#section")!!
        // fragment 可能带会话信息，绝不能进入可持久化 baseUrl；仅记录曾经出现。
        assertFalse(parsed.baseUrl.contains("#"))
        assertEquals("https://example.com/ui/", parsed.baseUrl)
        assertTrue(parsed.hadFragment)
        // assemble 仍兼容带 fragment 的临时输入：新参数插在 fragment 之前。
        assertEquals(
            "https://example.com/ui/?token=n#section",
            TokenUrl.assemble("https://example.com/ui/#section", "token", "n"),
        )
    }

    @Test
    fun parseStripsOtherSensitiveQueryParams() {
        val parsed = TokenUrl.parse(
            "https://example.com/ui/?access_token=a&code=b&password=c&foo=keep&token=t",
        )!!
        assertEquals("https://example.com/ui/?foo=keep", parsed.baseUrl)
        assertEquals(listOf("access_token", "code", "password"), parsed.strippedSensitiveParams)
        assertEquals("t", parsed.token)
        assertFalse(parsed.baseUrl.contains("access_token="))
        assertFalse(parsed.baseUrl.contains("password="))
    }

    // ---- 组装 ----

    @Test
    fun assembleEncodesPlusPercentAmpersand() {
        val url = TokenUrl.assemble("https://example.com/ui/", "token", "a b&c%d+e")
        assertEquals("https://example.com/ui/?token=a%20b%26c%25d%2Be", url)
    }

    @Test
    fun assembleRebuildsLaunchUrl() {
        val url = TokenUrl.assemble("https://example.com/ui/", "token", "a b&c")
        assertEquals("https://example.com/ui/?token=a%20b%26c", url)
    }

    @Test
    fun assembleKeepsExistingQuery() {
        val url = TokenUrl.assemble("https://example.com/ui/?foo=1", "token", "t")
        assertEquals("https://example.com/ui/?foo=1&token=t", url)
    }

    @Test
    fun assembleEmptyTokenReturnsBaseUrl() {
        assertEquals("https://example.com/ui/", TokenUrl.assemble("https://example.com/ui/", "token", ""))
        assertEquals("https://example.com/ui/", TokenUrl.assemble("https://example.com/ui/", null, "t"))
    }

    @Test
    fun parseAssembleRoundTrip() {
        val original = "https://dsh.example.com:8443/ui/?token=abc123"
        val parsed = TokenUrl.parse(original)!!
        assertEquals(original, TokenUrl.assemble(parsed.baseUrl, parsed.credentialParamName, parsed.token))
    }

    @Test
    fun parseAssembleRoundTripSpecialChars() {
        val rawToken = "p@ss w+rd&sym%40"
        val assembled = TokenUrl.assemble("https://example.com/ui/", "token", rawToken)
        val parsed = TokenUrl.parse(assembled)!!
        assertEquals(rawToken, parsed.token)
    }

    @Test
    fun isCredentialUrlDetection() {
        assertTrue(TokenUrl.isCredentialUrl("https://e.com/ui/?token=1"))
        assertFalse(TokenUrl.isCredentialUrl("https://e.com/ui/"))
        assertFalse(TokenUrl.isCredentialUrl("hello"))
        assertFalse(TokenUrl.isCredentialUrl("https://user@example.com/ui/?token=1"))
    }
}
