package com.bbbond.dshapp.web

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import com.bbbond.dshapp.model.ConnectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 故障映射（设计 §9.2）：DNS/TLS/连接/超时/HTTP 状态各自可由标题区分；
/// TLS 不提供继续入口；Tailscale/VPN 给对应诊断。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class FailureMessagesTest {
    @Test fun unsupportedHttpAuthenticationDoesNotSuggestRebindingTheToken() {
        val failure = Failure(FailureKind.HTTP_AUTH_UNSUPPORTED)
        assertEquals(HttpAuthentication.UNSUPPORTED_MESSAGE, FailureMessages.title(failure, ConnectionMode.direct))
        assertTrue(FailureMessages.hint(failure, ConnectionMode.direct)!!.contains("不会弹出 HTTP 用户名、密码框"))
        assertFalse(FailureMessages.offersNetworkSettings(failure))
        assertFalse(FailureMessages.offersVpnSettings(failure, ConnectionMode.systemVpn))
    }

    @Test
    fun webViewErrorCodesMapToDistinctKinds() {
        assertEquals(FailureKind.DNS, FailureClassifier.fromWebViewError(-2, "net::ERR_NAME_NOT_RESOLVED").kind)
        assertEquals(FailureKind.CONNECT, FailureClassifier.fromWebViewError(-6, "net::ERR_CONNECTION_REFUSED").kind)
        assertEquals(FailureKind.TIMEOUT, FailureClassifier.fromWebViewError(-8, "net::ERR_TIMED_OUT").kind)
        assertEquals(FailureKind.TLS, FailureClassifier.fromWebViewError(-11, "net::ERR_SSL_PROTOCOL_ERROR").kind)
        assertEquals(FailureKind.REDIRECT_LOOP, FailureClassifier.fromWebViewError(-9, "net::ERR_TOO_MANY_REDIRECTS").kind)
        assertEquals(FailureKind.SERVER, FailureClassifier.fromWebViewError(-15, "net::ERR_TOO_MANY_REQUESTS").kind)
        assertEquals(FailureKind.CLEARTEXT_BLOCKED, FailureClassifier.fromWebViewError(-1, "net::ERR_CLEARTEXT_NOT_PERMITTED").kind)
    }

    @Test
    fun httpStatusMappingCoversAuthForbiddenNotFoundServer() {
        assertEquals(FailureKind.AUTH, FailureClassifier.fromHttpStatus(401)!!.kind)
        assertEquals(FailureKind.AUTH, FailureClassifier.fromHttpStatus(407)!!.kind)
        assertEquals(FailureKind.FORBIDDEN, FailureClassifier.fromHttpStatus(403)!!.kind)
        assertEquals(FailureKind.NOT_FOUND, FailureClassifier.fromHttpStatus(404)!!.kind)
        assertEquals(FailureKind.NOT_FOUND, FailureClassifier.fromHttpStatus(410)!!.kind)
        assertEquals(FailureKind.SERVER, FailureClassifier.fromHttpStatus(503)!!.kind)
        assertNull(FailureClassifier.fromHttpStatus(204))
    }

    @Test
    fun titlesDistinguishNetworkTlsAndAuth() {
        val dns = Failure(FailureKind.DNS)
        val tls = Failure(FailureKind.TLS)
        val auth = Failure(FailureKind.AUTH)
        val connect = Failure(FailureKind.CONNECT)
        assertEquals("无法解析此域名", FailureMessages.title(dns, ConnectionMode.direct))
        assertEquals("无法验证服务器身份。为保护会话凭据，已阻止连接", FailureMessages.title(tls, ConnectionMode.direct))
        assertEquals("连接可用，但登录状态已失效", FailureMessages.title(auth, ConnectionMode.direct))
        assertTrue(FailureMessages.title(connect, ConnectionMode.direct).contains("网络不可达"))
        assertTrue(FailureMessages.hint(tls, ConnectionMode.direct)!!.contains("不提供"))
        assertFalse(FailureMessages.offersVpnSettings(connect, ConnectionMode.direct))
        assertTrue(FailureMessages.offersVpnSettings(connect, ConnectionMode.tailscale))
        assertTrue(FailureMessages.offersVpnSettings(connect, ConnectionMode.systemVpn))
        assertTrue(FailureMessages.offersNetworkSettings(connect))
    }
}
