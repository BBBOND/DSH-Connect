package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.TokenValidator
import com.bbbond.dshapp.token.ValidationResultKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 设计约束：自签/不受信任 TLS 一律拒绝，不提供“信任并继续”；校验器仍分类 untrustedTls。
@RunWith(AndroidJUnit4::class)
class SslTrustInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null
    private lateinit var fingerprint: String

    @Before
    fun setUp() {
        TestSupport.resetVault()
        fingerprint = StubHttpServer.selfSignedFingerprint(TestSupport.assets)
        stub = StubHttpServer(StubHttpServer.selfSignedContext(TestSupport.assets)).apply {
            handler = { StubResponse(200, "<html><body><div>TLS-OK</div></body></html>") }
            start()
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop()
        stub = null
        TestSupport.resetVault()
    }

    @Test
    fun validator_reportsUntrustedTlsWithFingerprint() = runBlocking {
        val result = TokenValidator().validate("${stub!!.origin}/ui/")
        assertEquals(ValidationResultKind.untrustedTls, result.kind)
        assertEquals(fingerprint, result.certificateFingerprint)
    }

    @Test
    fun webView_blocksUntrustedTls_withoutTrustOption() {
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"), defaultId = "a")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("无法验证服务器身份", substring = true)
        assertTrue(
            "设计约束：TLS 错误不提供继续/信任入口",
            compose.onAllNodesWithText("信任并继续").fetchSemanticsNodes().isEmpty(),
        )
    }
}
