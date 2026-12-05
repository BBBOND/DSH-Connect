package com.bbbond.dshapp

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.web.DownloadCoordinator
import com.bbbond.dshapp.web.DownloadOutcome
import com.bbbond.dshapp.web.DownloadPolicy
import com.bbbond.dshapp.web.TrustScope
import com.bbbond.dshapp.web.HttpAuthentication
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/// 认证下载执行器（设计 §7.3 特殊边界）：重定向跳出可信范围立即中止，
/// Cookie 只出现在可信 URL；同源下载内容写入注入 sink。文件目标由 SAF 选择，这里注入。
@RunWith(AndroidJUnit4::class)
class DownloadInstrumentedTest {
    private lateinit var trusted: StubHttpServer
    private lateinit var foreign: StubHttpServer

    private fun fileSpec() = DownloadPolicy.plan("${trusted.origin}/ui/file", null, "text/plain", TrustScope.from(trusted.origin))

    private suspend fun assertRejectedChallenge(challenge: String) {
        trusted.handler = { StubResponse(401, headers = listOf("WWW-Authenticate" to challenge)) }
        val result = coordinator(TrustScope.from(trusted.origin)!!).save(fileSpec(), Uri.parse("content://dsh.test/out"), null)
        assertEquals(DownloadOutcome.FAILED, result.outcome)
        assertEquals(HttpAuthentication.UNSUPPORTED_MESSAGE, result.message)
        assertEquals(1, trusted.requests.size)
        assertEquals(null, trusted.requests.single().header("authorization"))
        assertEquals("sid=A", trusted.requests.single().header("cookie"))
        assertTrue(foreign.requests.isEmpty())
    }

    @Test fun basicChallengeFailsWithoutSubmittingCredentialsOrRetrying() = runBlocking {
        assertRejectedChallenge("Basic realm=\"files\"")
    }

    @Test fun digestChallengeFailsWithoutSubmittingCredentialsOrRetrying() = runBlocking {
        assertRejectedChallenge("Digest realm=\"files\", nonce=\"test-nonce\", qop=\"auth\"")
    }

    @Test fun expiredCookieFailsOnceAndRequestsWorkspaceLogin() = runBlocking {
        trusted.handler = { StubResponse(401) }
        val result = coordinator(TrustScope.from(trusted.origin)!!).save(fileSpec(), Uri.parse("content://dsh.test/out"), null)
        assertEquals(DownloadOutcome.FAILED, result.outcome)
        assertTrue(result.message.contains("确认登录状态"))
        assertEquals(1, trusted.requests.size)
        assertEquals(null, trusted.requests.single().header("authorization"))
    }

    @Test fun sameOriginRedirectThenPasswordChallengeDoesNotSubmitCredentials() = runBlocking {
        trusted.handler = { request ->
            if (request.path == "/ui/file") StubResponse(302, headers = listOf("Location" to "/actual"))
            else StubResponse(401, headers = listOf("WWW-Authenticate" to "Basic realm=\"files\""))
        }
        val result = coordinator(TrustScope.from(trusted.origin)!!).save(fileSpec(), Uri.parse("content://dsh.test/out"), null)
        assertEquals(DownloadOutcome.FAILED, result.outcome)
        assertEquals(HttpAuthentication.UNSUPPORTED_MESSAGE, result.message)
        assertEquals(2, trusted.requests.size)
        assertTrue(trusted.requests.all { it.header("authorization") == null && it.header("cookie") == "sid=A" })
        assertTrue(foreign.requests.isEmpty())
    }

    @Before
    fun setUp() {
        TestSupport.resetVault()
        trusted = StubHttpServer().apply { start() }
        foreign = StubHttpServer(bindHost = "localhost").apply {
            handler = { StubResponse(200, "LEAKED", contentType = "text/plain") }
            start()
        }
    }

    @After
    fun tearDown() {
        trusted.stop()
        foreign.stop()
        TestSupport.resetVault()
    }

    private fun coordinator(scope: TrustScope): DownloadCoordinator = DownloadCoordinator(
        resolver = TestSupport.target.contentResolver,
        scope = scope,
        cookieProvider = { url -> if (DownloadPolicy.canSendCookie(url, scope)) "sid=A" else null },
        sink = { input, _ -> input.copyTo(ByteArrayOutputStream()) },
    )

    @Test
    fun crossOriginRedirect_isRefused_andNeverRequestsForeignHost() = runBlocking {
        trusted.handler = { req ->
            if (req.path == "/ui/file") StubResponse(
                302, "", headers = listOf("Location" to "${foreign.origin}/out"),
            ) else StubResponse(404, "not found", contentType = "text/plain")
        }
        val scope = TrustScope.from("${trusted.origin}/ui/")!!
        val spec = DownloadPolicy.plan("${trusted.origin}/ui/file", null, "text/plain", scope)
        val buffer = ByteArrayOutputStream()
        val coordinator = DownloadCoordinator(
            resolver = TestSupport.target.contentResolver,
            scope = scope,
            cookieProvider = { url -> if (DownloadPolicy.canSendCookie(url, scope)) "sid=A" else null },
            sink = { input, _ -> input.copyTo(buffer) },
        )

        val result = coordinator.save(spec, Uri.parse("content://dsh.test/out"), "DSHApp-test")

        assertEquals(DownloadOutcome.REFUSED, result.outcome)
        assertTrue("外域重定向不得发起请求", foreign.requests.isEmpty())
        assertTrue("可信首跳应携带 Cookie", trusted.requests.any { it.path == "/ui/file" && it.header("cookie") == "sid=A" })
        assertEquals(0, buffer.size())
    }

    @Test
    fun sameScopeDownload_isSavedToInjectedSink() = runBlocking {
        trusted.handler = { req ->
            when (req.path) {
                "/ui/file" -> StubResponse(200, "hello-download", contentType = "text/plain")
                else -> StubResponse(404, "not found", contentType = "text/plain")
            }
        }
        val scope = TrustScope.from("${trusted.origin}/ui/")!!
        val spec = DownloadPolicy.plan("${trusted.origin}/ui/file", "attachment; filename=note.txt", "text/plain", scope)
        assertEquals("note.txt", spec.suggestedName)

        val buffer = ByteArrayOutputStream()
        val coordinator = DownloadCoordinator(
            resolver = TestSupport.target.contentResolver,
            scope = scope,
            cookieProvider = { url -> if (DownloadPolicy.canSendCookie(url, scope)) "sid=A" else null },
            sink = { input, _ -> input.copyTo(buffer) },
        )
        val result = coordinator.save(spec, Uri.parse("content://dsh.test/out"), "DSHApp-test")

        assertEquals(DownloadOutcome.SAVED, result.outcome)
        assertEquals("hello-download", buffer.toString(Charsets.UTF_8.name()))
        val request = trusted.requests.single { it.path == "/ui/file" }
        assertEquals("sid=A", request.header("cookie"))
        assertEquals(null, request.header("authorization"))
        assertEquals("DSHApp-test", request.header("user-agent"))
        assertEquals("*/*", request.header("accept"))
    }

    @Test
    fun refusedSpec_doesNotTouchNetwork() = runBlocking {
        val scope = TrustScope.from("${trusted.origin}/ui/")!!
        val spec = DownloadPolicy.plan("${foreign.origin}/out", null, null, scope)
        assertEquals(DownloadOutcome.REFUSED, coordinator(scope).save(spec, Uri.parse("content://dsh.test/out"), null).outcome)
        assertTrue(trusted.requests.isEmpty())
        assertTrue(foreign.requests.isEmpty())
    }

    @Test
    fun rawBlobUrlIsRefusedWithoutLeavingTheApp() = runBlocking {
        val scope = TrustScope.from("${trusted.origin}/ui/")!!
        val spec = DownloadPolicy.plan("blob:${trusted.origin}/uuid", null, null, scope)
        val result = coordinator(scope).save(spec, Uri.parse("content://dsh.test/out"), null)
        assertEquals(DownloadOutcome.REFUSED, result.outcome)
        assertTrue(trusted.requests.isEmpty())
    }
}
