package com.bbbond.dshapp.token

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 入口 URL 与明文策略（设计 §4.3 / §11.2）：不信任公网 HTTP、私有网判定按字面量、
/// fragment 与认证类参数不进入可持久化 baseUrl。
class UrlNormalizerTest {
    @Test
    fun cleartextPolicyRequiresExplicitConsentForPrivateHosts() {
        assertEquals(CleartextPolicy.secure, UrlNormalizer.cleartextPolicy("https://dsh.example.com/ui/", false))
        assertEquals(
            CleartextPolicy.blockedNotConfirmed,
            UrlNormalizer.cleartextPolicy("http://192.168.50.9:8017/ui/", false),
        )
        assertEquals(
            CleartextPolicy.allowedPrivate,
            UrlNormalizer.cleartextPolicy("http://192.168.50.9:8017/ui/", true),
        )
    }

    @Test
    fun cleartextPolicyBlocksPublicHttpEvenWithConsent() {
        assertEquals(
            CleartextPolicy.blockedPublic,
            UrlNormalizer.cleartextPolicy("http://dsh.example.com/ui/", true),
        )
        assertEquals(
            CleartextPolicy.blockedPublic,
            UrlNormalizer.cleartextPolicy("http://8.8.8.8/ui/", true),
        )
        assertFalse(UrlNormalizer.allowsCleartext("http://example.com/", true))
    }

    @Test
    fun privateHostClassification() {
        listOf(
            "127.0.0.1", "10.1.2.3", "172.16.0.1", "172.31.255.254", "192.168.1.1",
            "169.254.1.1", "100.64.0.1", "100.127.255.254", "localhost", "dsh",
            "nas.local", "host.lan", "dsh.tailnet.ts.net", "::1", "fd00::1", "fe80::1",
        ).forEach { assertTrue("应为私有地址: $it", UrlNormalizer.isPrivateHost(it)) }
        listOf("8.8.8.8", "100.128.0.1", "172.15.0.1", "172.32.0.1", "example.com", "dsh.example.com", "2001:db8::1")
            .forEach { assertFalse("不应判定为私有: $it", UrlNormalizer.isPrivateHost(it)) }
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
