package com.bbbond.dshapp.web

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import com.bbbond.dshapp.model.ConnectionProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 会话隔离策略（设计 §6.4）：能力探测结果决定 MULTI_PROFILE / SHARED；
/// Profile 名稳定且不含连接 id/URL；共享模式下只有同 site 多连接才提示限制。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class WebViewSessionPolicyTest {
    private fun profile(id: String, host: String, port: Int = 443) = ConnectionProfile(
        id = id, name = "n-$id", baseUrl = "https://$host:$port/ui/",
        createdAt = "x", updatedAt = "x",
    )

    @Test
    fun profileNamesAreDeterministicAndDoNotExposeIdentity() {
        val name = WebViewSessionPolicy.profileNameFor("home-profile-id")
        assertEquals(name, WebViewSessionPolicy.profileNameFor("home-profile-id"))
        assertTrue(name.startsWith("dshp_"))
        assertEquals("dshp_".length + 24, name.length)
        assertFalse(name.contains("home"))
        assertNotEquals(name, WebViewSessionPolicy.profileNameFor("another-profile-id"))
    }

    @Test
    fun capabilitySelectsStrategyAndLabel() {
        val isolated = WebViewSessionPolicy.capability(true, "156.0.0.0")
        assertEquals(IsolationStrategy.MULTI_PROFILE, isolated.strategy)
        assertTrue(isolated.label.contains("MULTI_PROFILE"))
        assertTrue(isolated.multiProfileSupported)

        val shared = WebViewSessionPolicy.capability(false, null)
        assertEquals(IsolationStrategy.SHARED, shared.strategy)
        assertEquals("共享 WebView 存储", shared.label)
    }

    @Test
    fun planOnlyBindsProfileNameWhenIsolated() {
        val isolated = WebViewSessionPolicy.plan(WebViewSessionPolicy.capability(true, null), "id-1")
        assertEquals(WebViewSessionPolicy.profileNameFor("id-1"), isolated.profileName)
        assertEquals(IsolationStrategy.MULTI_PROFILE, isolated.strategy)

        val shared = WebViewSessionPolicy.plan(WebViewSessionPolicy.capability(false, null), "id-1")
        assertNull(shared.profileName)
        assertEquals(IsolationStrategy.SHARED, shared.strategy)
    }

    @Test
    fun sharedNoticeOnlyForSameSiteSecondConnection() {
        val a = profile("a", "dsh.example.com")
        val same = profile("b", "dsh.example.com")
        val other = profile("c", "other.example.com")
        assertEquals(2, WebViewSessionPolicy.sameOriginProfileCount(listOf(a, same, other), a))
        assertTrue(WebViewSessionPolicy.sharedLimitationNotice(listOf(a, same), a)!!.contains("共用登录状态"))
        assertNull(WebViewSessionPolicy.sharedLimitationNotice(listOf(a, other), a))
        assertNull(WebViewSessionPolicy.sharedLimitationNotice(listOf(a), a))
    }
}