package com.bbbond.dshapp.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 可信范围与顶层导航（设计 §6.4 / §7.4）：精确 Origin + 挂载路径；
/// 自动跳转不得越界，用户手势可去外链/同源其他路径，危险 scheme 一律拒绝。
class TrustScopeTest {
    private val scope = TrustScope.from("https://dsh.example.com/ui/")!!

    @Test
    fun fromRequiresHttpAndMountPath() {
        assertNull(TrustScope.from("ftp://dsh.example.com/ui/"))
        assertNull(TrustScope.from("not a url"))
        assertEquals("https://dsh.example.com:443", scope.origin)
        assertEquals("/ui", scope.mountPath)
    }

    @Test
    fun trustedOnlyWithinOriginAndMount() {
        assertTrue(scope.isTrusted("https://dsh.example.com/ui/"))
        assertTrue(scope.isTrusted("https://dsh.example.com/ui/chat/1?x=1"))
        assertFalse("前缀相邻不算挂载内", scope.isTrusted("https://dsh.example.com/uix/"))
        assertFalse(scope.isTrusted("https://dsh.example.com/api/"))
        assertFalse(scope.isTrusted("https://evil.example/ui/"))
        assertFalse(scope.isTrusted("https://dsh.example.com:8443/ui/"))
        assertFalse(scope.isTrusted(null))
    }

    @Test
    fun mountPathTraversalIsRejected() {
        assertFalse(scope.isTrusted("https://dsh.example.com/ui/../api/secret"))
        assertFalse(scope.isTrusted("https://dsh.example.com/ui/%2e%2e/api/secret"))
        assertFalse(scope.isTrusted("https://dsh.example.com/ui/..%2Fapi/secret"))
        assertFalse(scope.isTrusted("https://dsh.example.com/ui/%5c..%5capi"))
    }

    @Test
    fun cleartextRequestsRequireConsentAndTheExactConnectionOrigin() {
        val lan = TrustScope.from("http://192.168.1.42:8048/ui/")!!
        val asset = "http://192.168.1.42:8048/static/app.js"
        assertTrue(CleartextGate.allowsWebRequest(asset, lan, allowPrivateHttp = true))
        assertFalse(CleartextGate.allowsWebRequest(asset, lan, allowPrivateHttp = false))
        assertFalse(CleartextGate.allowsWebRequest("http://192.168.1.42:8080/", lan, true))
        assertFalse(CleartextGate.allowsWebRequest("http://docs.example.test/", lan, true))
        assertFalse(CleartextGate.allowsWebRequest("http://dsh.example.com/ui/", scope, true))
        assertTrue(CleartextGate.allowsWebRequest("https://dsh.example.com/ui/", scope, false))
    }

    @Test
    fun arbitraryHttpOriginsStillCannotShareCookiesOrDownloads() {
        val origin = TrustScope.from("http://public.example.test:8048/ui/")!!
        assertFalse(CleartextGate.allowed("http://public.example.test/", false))
        assertTrue(CleartextGate.allowed("http://public.example.test/", true))
        assertTrue(CleartextGate.allowed("http://8.8.8.8/", true))
        assertTrue(CleartextGate.allowed("http://[2001:db8::1]/", true))
        assertTrue(CleartextGate.allowed("http://127.0.0.1/", false))
        assertTrue(CleartextGate.allowsWebRequest("http://public.example.test:8048/file", origin, true))
        assertFalse(CleartextGate.allowsWebRequest("http://public.example.test:8049/file", origin, true))
        assertFalse(CleartextGate.allowsWebRequest("http://other.example.test:8048/file", origin, true))
        assertFalse(CleartextGate.allowsWebRequest("http://public.example.test:8048/file", origin, false))
        assertFalse(CleartextGate.allowed("http://user:pass@public.example.test/", true))
    }

    @Test
    fun navigationDecisionMatrix() {
        fun decide(url: String, gesture: Boolean = false, mainFrame: Boolean = true, external: Boolean = true) =
            NavigationRules.decide(url, scope, mainFrame, gesture, external)

        assertEquals(NavAction.LOAD, decide("https://dsh.example.com/ui/next").action)
        assertEquals(
            NavDecision(NavAction.BLOCK, NavReason.OUTSIDE_MOUNT),
            decide("https://dsh.example.com/api/next"),
        )
        assertEquals(NavAction.LOAD, decide("https://dsh.example.com/api/next", gesture = true).action)
        assertEquals(
            NavDecision(NavAction.BLOCK, NavReason.EXTERNAL_ORIGIN),
            decide("https://example.org/"),
        )
        assertEquals(NavAction.EXTERNAL, decide("https://example.org/", gesture = true).action)
        assertEquals(NavAction.BLOCK, decide("https://example.org/", gesture = true, external = false).action)
        assertEquals(NavDecision(NavAction.BLOCK, NavReason.UNSAFE_SCHEME), decide("javascript:alert(1)", gesture = true))
        assertEquals(NavAction.BLOCK, decide("intent://evil/", gesture = true).action)
        assertEquals(NavAction.EXTERNAL, decide("mailto:a@example.com", gesture = true).action)
        assertEquals(NavAction.BLOCK, decide("mailto:a@example.com").action)
        // 子框架不承担“离开工作台”的语义。
        assertEquals(NavAction.LOAD, decide("https://example.org/frame", mainFrame = false).action)
        assertEquals(NavDecision(NavAction.BLOCK, NavReason.INVALID), NavigationRules.decide("", null, true, true, true))
    }
}
