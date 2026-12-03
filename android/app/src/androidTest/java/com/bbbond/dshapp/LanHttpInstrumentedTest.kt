package com.bbbond.dshapp

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.fillField
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.TestSupport.waitForFieldText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.TokenUrl
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanHttpInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before fun setUp() {
        TestSupport.resetVault()
        val address = NetworkInterface.getNetworkInterfaces()?.let { interfaces ->
            Collections.list(interfaces).asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
        }
        assumeTrue("The test device needs an active RFC1918 IPv4 address", address != null)
        stub = StubHttpServer(bindHost = "0.0.0.0", originHost = checkNotNull(address)).apply { start() }
    }

    @After fun tearDown() {
        scenario?.close()
        stub?.stop()
        TestSupport.resetVault()
    }

    @Test fun privateIpv4WithConsent_loadsGatewayRedirectAndCookie() {
        val server = checkNotNull(stub)
        val base = "${server.origin}/"
        val token = "lan-fixture-token"
        val cookie = "dshctl_session=lan-fixture-session"
        server.handler = { request ->
            when {
                request.path == "/" && request.queryParam("token") == token -> StubResponse(
                    303,
                    headers = listOf(
                        "Location" to "./",
                        "Set-Cookie" to "$cookie; Path=/; HttpOnly; SameSite=Strict",
                    ),
                )
                request.path == "/" && request.header("cookie") == cookie ->
                    StubResponse(200, "<html><body>LAN-HTTP-OK</body></html>")
                request.path == "/favicon.ico" -> StubResponse(204)
                else -> StubResponse(401)
            }
        }
        val share = Intent(TestSupport.target, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, TokenUrl.assemble(base, "token", token))
        }
        scenario = ActivityScenario.launch(share)
        compose.waitForFieldText("bind_url", base)
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForTag("web_content")
        TestSupport.waitForCondition {
            server.requests.any { it.path == "/" && it.query.isEmpty() && it.header("cookie") == cookie } &&
                TestSupport.webViewUrl() == base &&
                TestSupport.js("document.body.textContent.trim()") == "\"LAN-HTTP-OK\""
        }
        assertEquals(1, server.requests.count { it.path == "/" && it.queryParam("token") == token })
    }

    @Test fun privateIpv4WithoutConsent_cannotBeSavedFromBindForm() {
        val server = checkNotNull(stub)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("还没有连接")
        compose.onNodeWithText("添加连接", useUnmergedTree = true).performClick()
        compose.waitForTag("bind_url")
        compose.fillField("bind_url", "${server.origin}/")
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForText("HTTP 不加密", substring = true)

        assertTrue(TestSupport.repo().profiles.isEmpty())
        assertTrue(server.requests.isEmpty())
    }
}
