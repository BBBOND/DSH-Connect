package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 工作台错误栅栏（设计 §9.2）：401 先用加密保存的令牌兜底一次，再失败则提供重新绑定；
/// 403/404 分类正确且不误报登录失效；连接失败可手动重试。
@RunWith(AndroidJUnit4::class)
class WebViewInvalidationInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply { start() }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop()
        stub = null
        TestSupport.resetVault()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @Test
    fun mainFrame401_usesSavedTokenOnce_thenOffersRebind() {
        stub!!.handler = { StubResponse(401, "401 Unauthorized", contentType = "text/plain") }
        TestSupport.seed(
            TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"),
            defaultId = "a",
            tokens = mapOf("a" to "expired"),
        )
        launch()
        compose.waitForTag("web_error")
        compose.waitForText("连接可用，但登录状态已失效", substring = true)
        compose.waitForText("重新绑定")
        val tokenRequests = stub!!.requests.count { it.queryParam("token") == "expired" }
        assertEquals("保存令牌只允许在 401 后回放一次，实际 $tokenRequests", 1, tokenRequests)

        compose.onNodeWithText("重新绑定").performClick()
        // 401 只是当前会话失效；进入编辑页更新入口/令牌，不把 Profile 状态改成 invalid。
        compose.waitForText("编辑连接")
        compose.waitForTag("bind_url")
        assertTrue(compose.onAllNodesWithText("绑定 DSH Web").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun mainFrame403_showsForbidden_notAuthFailure() {
        stub!!.handler = { StubResponse(403, "403 Forbidden", contentType = "text/plain") }
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForText("服务器拒绝此访问地址", substring = true)
        assertTrue(
            "403 不得误报为登录失效",
            compose.onAllNodesWithText("连接可用，但登录状态已失效", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun mainFrame404_showsPathHint() {
        stub!!.handler = { StubResponse(404, "404 Not Found", contentType = "text/plain") }
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/missing/"), defaultId = "a")
        launch()
        compose.waitForText("页面不存在", substring = true)
        compose.waitForText("路径前缀", substring = true)
    }

    @Test
    fun unreachableServer_showsNetworkFailure() {
        // 端口 9 无服务：连接被拒绝 → 网络不可达。
        TestSupport.seed(TestSupport.profile("a", "家里", "http://127.0.0.1:9/ui/"), defaultId = "a")
        launch()
        // 平台对“连接被拒绝”的错误码可能归类为 CONNECT/TIMEOUT/OTHER，但必须显示可重试栅栏且不误报认证失效。
        compose.waitForTag("web_error")
        compose.waitForTag("web_retry")
        assertTrue(
            compose.onAllNodesWithText("登录状态已失效", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun serverError_retryOnlyReloadsOncePerUserAction() {
        stub!!.handler = { StubResponse(500, "500 Server Error", contentType = "text/plain") }
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForText("服务器返回错误", substring = true)
        val before = stub!!.requests.count { it.path == "/ui/" }
        compose.onNodeWithTag("web_retry").performClick()
        TestSupport.waitForCondition(15_000) {
            stub!!.requests.count { it.path == "/ui/" } > before
        }
        Thread.sleep(1_500)
        val after = stub!!.requests.count { it.path == "/ui/" }
        assertTrue("不得自动循环重载：before=$before after=$after", after - before <= 1)
    }
}