package com.bbbond.dshapp.token

import org.junit.Assert.*
import org.junit.Test

class NavigationPolicyTest {
    @Test fun comparesSchemeHostAndEffectivePort() {
        assertTrue(NavigationPolicy.sameOrigin("https://EXAMPLE.com/ui/a", "https://example.com:443/ui/"))
        assertFalse(NavigationPolicy.sameOrigin("https://example.com:8443/ui/", "https://example.com/ui/"))
        assertFalse(NavigationPolicy.sameOrigin("http://example.com/ui/", "https://example.com/ui/"))
        assertFalse(NavigationPolicy.sameOrigin("https://example.com.evil.test/ui/", "https://example.com/ui/"))
    }
    @Test fun entryComparisonRespectsPrefixAndPort() {
        assertTrue(NavigationPolicy.isEntry("https://e.com:8443/prefix/?token=t", "https://e.com:8443/prefix/"))
        assertFalse(NavigationPolicy.isEntry("https://e.com:8443/api/", "https://e.com:8443/prefix/"))
        assertFalse(NavigationPolicy.isEntry("https://e.com/prefix/", "https://e.com:8443/prefix/"))
    }
    @Test fun externalLinksStripCredentialAndNeverCopyToken() {
        assertEquals("https://outside.test/path?x=1#section", NavigationPolicy.externalUrl("https://outside.test/path?token=sensitive&x=1#section", "token", "sensitive"))
        assertEquals("https://outside.test/", NavigationPolicy.externalUrl("https://outside.test/?custom=sensitive", "custom", "sensitive"))
        assertNull(NavigationPolicy.externalUrl("https://outside.test/sensitive", "token", "sensitive"))
        assertNull(NavigationPolicy.externalUrl("javascript:alert(1)", "token", "sensitive"))
        assertNull(NavigationPolicy.externalUrl("intent://evil/", "token", "sensitive"))
        assertEquals("mailto:someone@example.com", NavigationPolicy.externalUrl("mailto:someone@example.com", "token", "sensitive"))
    }
}
