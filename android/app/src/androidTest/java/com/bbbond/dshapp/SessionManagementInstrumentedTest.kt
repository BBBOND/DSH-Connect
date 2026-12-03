package com.bbbond.dshapp

import android.webkit.CookieManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.waitForCondition
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.ui.WebViewSessions
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 连接级会话管理（P0-18/19）：删除或“清除登录状态”不得全局清 Cookie，
/// 共享存储下必须明示无法按连接清理；MULTI_PROFILE 下只清理该连接自己的 Profile。
@RunWith(AndroidJUnit4::class)
class SessionManagementInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { req ->
                when (req.path) {
                    "/ui/a/" -> StubResponse(200, "<html><body><h1>A-SESSION</h1></body></html>")
                    "/ui/b/" -> StubResponse(200, "<html><body><h1>B-SESSION</h1></body></html>")
                    else -> StubResponse(404, "not found", contentType = "text/plain")
                }
            }
            start()
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        WebViewSessions.resetForTesting()
        TestSupport.resetVault()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun backToList() {
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
    }

    private fun setSharedCookie(value: String) = TestSupport.instrumentation.runOnMainSync {
        CookieManager.getInstance().setCookie(stub!!.origin, "sid=$value; Path=/")
        CookieManager.getInstance().flush()
    }

    @Test
    fun sharedMode_deleteDoesNotClearOtherConnectionLogin() {
        WebViewSessions.setMultiProfileOverrideForTesting(false)
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/ui/a/"),
            TestSupport.profile("b", "乙", "${stub!!.origin}/ui/b/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        setSharedCookie("keep")
        backToList()

        compose.openMenu("a")
        compose.onNodeWithTag("menu_delete").performClick()
        compose.waitForText("删除连接？")
        compose.onNodeWithText("删除").performClick()
        compose.waitForText("配置已删除；共享网页数据未清理", substring = true)
        TestSupport.waitForCondition(10_000) {
            CookieManager.getInstance().getCookie(stub!!.origin)?.contains("sid=keep") == true
        }

        compose.openMenu("b")
        compose.onNodeWithTag("menu_open").performClick()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("B-SESSION")), 20_000))
        TestSupport.waitForCondition(10_000) {
            stub!!.requests.any { it.path == "/ui/b/" && it.header("cookie")?.contains("sid=keep") == true }
        }
    }

    @Test
    fun sharedMode_clearSessionExplainsCannotTargetSingleConnection() {
        WebViewSessions.setMultiProfileOverrideForTesting(false)
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/ui/a/"),
            TestSupport.profile("b", "乙", "${stub!!.origin}/ui/b/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        setSharedCookie("keep")
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_clear_session").performClick()
        compose.waitForText("无法只清除此连接")
        compose.waitForText("强制清理会同时退出同主机", substring = true)
        compose.onNodeWithText("取消").performClick()
        TestSupport.waitForCondition(5_000) {
            CookieManager.getInstance().getCookie(stub!!.origin)?.contains("sid=keep") == true
        }
    }

    @Test
    fun multiProfile_deleteOnlyAffectsItsOwnProfile() {
        assumeTrue("设备不支持 MULTI_PROFILE 时由共享回退用例覆盖", WebViewSessions.supportsMultiProfile(TestSupport.target))
        val second = StubHttpServer(bindHost = "localhost").apply {
            handler = { StubResponse(200, "<html><body><h1>OTHER-SESSION</h1></body></html>") }
            start()
        }
        try {
            TestSupport.seed(
                TestSupport.profile("a", "甲", "${stub!!.origin}/ui/a/"),
                TestSupport.profile("b", "乙", "${second.origin}/ui/"),
                defaultId = "a",
            )
            launch()
            compose.waitForTag("web_content")
            // 先打开 B 建立独立 Profile 的 Cookie，再回列表删除 A。
            backToList()
            compose.openMenu("b")
            compose.onNodeWithTag("menu_open").performClick()
            compose.waitForTag("web_content")
            assertTrue(TestSupport.device().wait(Until.hasObject(By.text("OTHER-SESSION")), 20_000))
            backToList()
            compose.openMenu("a")
            compose.onNodeWithTag("menu_delete").performClick()
            compose.waitForText("删除连接？")
            compose.onNodeWithText("删除").performClick()
            compose.waitForText("已删除「甲」", substring = true)

            compose.openMenu("b")
            compose.onNodeWithTag("menu_open").performClick()
            compose.waitForTag("web_content")
            assertTrue(TestSupport.device().wait(Until.hasObject(By.text("OTHER-SESSION")), 20_000))
        } finally {
            second.stop()
        }
    }

    @Test
    fun cleartextWithoutConsent_isBlockedBeforeAnyRequest() {
        TestSupport.seed(
            // 非回环私网地址：即使 WebView 共享存储，也必须先得到用户的明文 HTTP 同意。
            TestSupport.profile("a", "明文", "http://192.168.1.10:9/ui/").copy(allowPrivateHttp = false),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_cleartext_blocked")
        compose.waitForText("已阻止明文 HTTP 连接")
        assertTrue("未同意明文时不得发起网页请求", stub!!.requests.isEmpty())
    }
}
