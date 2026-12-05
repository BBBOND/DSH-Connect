package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HttpAuthenticationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var server: StubHttpServer

    @Before fun setUp() {
        TestSupport.resetVault()
        server = StubHttpServer().apply { start() }
    }

    @After fun tearDown() {
        scenario?.close()
        server.stop()
        TestSupport.resetVault()
    }

    private fun launch(challenge: String, acceptToken: Boolean = false) {
        server.handler = { request ->
            if (acceptToken && request.queryParam("token") == "saved-token") StubResponse(200, "<html><body>TOKEN-OK</body></html>")
            else StubResponse(401, "Authentication required", headers = listOf("WWW-Authenticate" to challenge))
        }
        TestSupport.seed(
            TestSupport.profile("auth", "认证测试", "${server.origin}/"), defaultId = "auth",
            tokens = mapOf("auth" to "saved-token"),
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("web_content")
    }

    private fun assertBlockedWithoutCredentials(requestCount: Int) {
        compose.waitForText("此服务器要求 HTTP 认证，应用不支持此登录方式")
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("http_auth_username").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("http_auth_password").fetchSemanticsNodes().isEmpty())
        assertTrue(server.requests.none { it.header("authorization") != null || it.queryParam("token") != null })
        assertEquals(requestCount, server.requests.count { it.path == "/" })
    }

    @Test fun basicChallengeIsCancelledWithoutPasswordDialogOrTokenReplay() {
        launch("Basic realm=\"DSH\"")
        assertBlockedWithoutCredentials(1)
    }

    @Test fun digestChallengeDoesNotReplayTheDeviceToken() {
        launch("Digest realm=\"DSH\", nonce=\"test-nonce\", qop=\"auth\"")
        assertBlockedWithoutCredentials(1)
    }

    @Test fun bearerChallengeStillRestoresTheSavedDshTokenOnce() {
        launch("Bearer realm=\"DSH\", error=\"invalid_token\"", acceptToken = true)
        TestSupport.waitForCondition(debug = {
            "requests=${server.requests.map { it.path to (it.queryParam("token") != null) }}"
        }) { TestSupport.js("document.body?.textContent")?.contains("TOKEN-OK") == true }
        val entries = server.requests.filter { it.path == "/" }
        assertEquals(2, entries.size)
        assertEquals(null, entries.first().queryParam("token"))
        assertEquals("saved-token", entries.last().queryParam("token"))
        assertTrue(server.requests.none { it.header("authorization") != null })
        assertTrue(compose.onAllNodesWithTag("web_error").fetchSemanticsNodes().isEmpty())
    }

    @Test fun manualRetryStillDoesNotSubmitCredentialsOrReplayTheDeviceToken() {
        launch("Basic realm=\"DSH\"")
        assertBlockedWithoutCredentials(1)
        compose.onNodeWithTag("web_retry").performClick()
        TestSupport.waitForCondition { server.requests.count { it.path == "/" } == 2 }
        assertBlockedWithoutCredentials(2)
    }
}
