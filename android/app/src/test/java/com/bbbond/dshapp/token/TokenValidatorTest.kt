package com.bbbond.dshapp.token

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

/// 任务 6.1 验证：注入桩函数模拟状态码与网络异常，逐类断言校验分类。
class TokenValidatorTest {
    private fun validator(statusOrThrow: (String) -> Int) = TokenValidator(fetchStatus = statusOrThrow)

    @Test
    fun reachableOn200andRedirect() = runBlocking {
        assertTrue(validator { 200 }.validate("https://e.com/ui/").isReachable)
        assertTrue(validator { 302 }.validate("https://e.com/ui/").isReachable)
    }

    @Test
    fun rejectedOn401BlockedOn403() = runBlocking {
        assertEquals(ValidationResultKind.rejected, validator { 401 }.validate("https://e.com/").kind)
        assertEquals(ValidationResultKind.blocked, validator { 403 }.validate("https://e.com/").kind)
    }

    @Test
    fun notFoundOn404() = runBlocking {
        assertEquals(ValidationResultKind.notFound, validator { 404 }.validate("https://e.com/").kind)
    }

    @Test
    fun untrustedTlsOnSslHandshakeFailure() = runBlocking {
        val result = validator { throw SSLHandshakeException("PKIX path building failed") }
            .validate("https://self-signed.example/")
        assertEquals(ValidationResultKind.untrustedTls, result.kind)
    }

    @Test
    fun networkUnreachableOnTimeoutAndIo() = runBlocking {
        assertEquals(
            ValidationResultKind.networkUnreachable,
            validator { throw SocketTimeoutException("timeout") }.validate("https://e.com/").kind
        )
        assertEquals(
            ValidationResultKind.networkUnreachable,
            validator { throw IOException("Connection refused") }.validate("https://e.com/").kind
        )
    }

    @Test
    fun invalidUrlOnNonHttpOrGarbage() = runBlocking {
        assertEquals(ValidationResultKind.invalidUrl, validator { 200 }.validate("ftp://e.com/").kind)
        assertEquals(ValidationResultKind.invalidUrl, validator { 200 }.validate("not a url").kind)
        assertFalse(validator { 200 }.validate("").isReachable)
    }

    @Test
    fun performsPrivateHttpValidationOnlyWithConsent() = runBlocking {
        var connectionAttempts = 0
        val probe = validator { connectionAttempts++; 200 }
        val lan = "http://192.168.1.42:8048/"
        assertEquals(ValidationResultKind.blocked, probe.validate(lan).kind)
        assertEquals(ValidationResultKind.blocked, probe.validate("http://example.test/", allowPrivateHttp = true).kind)
        assertEquals(0, connectionAttempts)
        assertTrue(probe.validate(lan, allowPrivateHttp = true).isReachable)
        assertEquals(1, connectionAttempts)
    }

    @Test
    fun classifyStatusPureMapping() {
        assertEquals(ValidationResultKind.reachable, TokenValidator.classifyStatus(200).kind)
        assertEquals(ValidationResultKind.rejected, TokenValidator.classifyStatus(401).kind)
        assertEquals(ValidationResultKind.blocked, TokenValidator.classifyStatus(403).kind)
        assertEquals(ValidationResultKind.notFound, TokenValidator.classifyStatus(404).kind)
        assertEquals(ValidationResultKind.networkUnreachable, TokenValidator.classifyStatus(500).kind)
    }
}
