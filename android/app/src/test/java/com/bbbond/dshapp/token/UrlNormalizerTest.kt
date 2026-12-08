package com.bbbond.dshapp.token

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// HTTP 由逐连接授权决定；地址规范化与凭据剥离保持独立。
class UrlNormalizerTest {
    @Test
    fun httpConsentAllowsAnyHostWithoutAddressClassification() {
        listOf(
            "192.168.50.9", "10.1.2.3", "100.64.0.1", "nas.local", "dsh",
            "dsh.example.com", "8.8.8.8", "172.32.0.1", "100.128.0.1",
            "192.168.1.1.example.com", "[fd00::1]", "[2001:db8::1]",
        ).forEach { host ->
            val url = "http://$host:8048/ui/"
            assertEquals(host, CleartextPolicy.blockedNotConfirmed, UrlNormalizer.cleartextPolicy(url, false))
            assertEquals(host, CleartextPolicy.allowedHttp, UrlNormalizer.cleartextPolicy(url, true))
            assertTrue(UrlNormalizer.allowsCleartext(url, true))
        }
        assertEquals(CleartextPolicy.secure, UrlNormalizer.cleartextPolicy("https://dsh.example.com/", false))
    }

    @Test
    fun consentDoesNotAllowInvalidURLsOrUnsupportedSchemes() {
        listOf("not a url", "http:///ui/", "file:///tmp/a", "ftp://example.com/",
            "http://user:pass@example.com/", "http://example.com:99999/",
            "http://example.com:/")
            .forEach { url ->
                assertEquals(url, CleartextPolicy.blockedInvalid, UrlNormalizer.cleartextPolicy(url, true))
                assertFalse(UrlNormalizer.allowsCleartext(url, true))
            }
    }

    @Test
    fun httpPolicyDoesNotApplyLaunchTokenParsingToResourceQueries() {
        val resource = "http://public.example.test/api/?token=a&token=b"
        assertEquals(CleartextPolicy.allowedHttp, UrlNormalizer.cleartextPolicy(resource, true))
        assertNull("启动链接仍拒绝重复 Token", UrlNormalizer.normalize(resource))
    }

    @Test
    fun normalizeKeepsTrailingSlashAndNonSensitiveQuery() {
        val normalized = UrlNormalizer.normalize("https://EXAMPLE.com:8443/ui/?foo=a+b%26c&token=t#frag")!!
        assertEquals("https://EXAMPLE.com:8443/ui/?foo=a+b%26c", normalized.baseUrl)
        assertEquals("t", normalized.token)
        assertTrue(normalized.hadFragment)
        assertEquals("https://example.com:8443", UrlNormalizer.origin(normalized.baseUrl))
    }

    @Test
    fun displayAddressRemovesAllQueryAndFragmentWhilePreservingMount() {
        assertEquals(
            "https://example.com:8443/dsh/ui/",
            UrlNormalizer.displayAddress("https://example.com:8443/dsh/ui/?option=value&token=secret#local"),
        )
        assertNull(UrlNormalizer.displayAddress("https://user:password@example.com/"))
    }

    @Test
    fun normalizeRejectsMalformedInputs() {
        assertNull(UrlNormalizer.normalize("ftp://example.com/"))
        assertNull(UrlNormalizer.normalize("https://user:pass@example.com/"))
        assertNull(UrlNormalizer.normalize("https://example.com:99999/"))
        assertNull(UrlNormalizer.normalize("https://example.com:-1/"))
        assertNull(UrlNormalizer.normalize("https://example.com:/"))
        assertNull(UrlNormalizer.normalize("https://example.com/?token=a&token=b"))
    }

    @Test
    fun originComparesEffectivePortsCaseInsensitively() {
        assertEquals(
            UrlNormalizer.origin("https://EXAMPLE.com/ui/"),
            UrlNormalizer.origin("https://example.com:443/ui/"),
        )
        assertFalse(
            UrlNormalizer.origin("https://example.com:8443/ui/") ==
                UrlNormalizer.origin("https://example.com/ui/"),
        )
    }
}
