package com.bbbond.dshapp

import android.content.Intent
import android.webkit.CookieManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.openProfile
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.ui.WebViewSessions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 工作台核心回归（设计 §7 / §8）：token→Cookie 一次性交换、后台/重进不重放、
/// 不同主机隔离、共享回退的明示限制、Origin+挂载路径导航、返回栈、旋转不重载、renderer 恢复、文件选择取消。
@RunWith(AndroidJUnit4::class)
class WebViewHostingInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null
    private var second: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply { start() }
        second = StubHttpServer(bindHost = "localhost").apply { start() }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        second?.stop(); second = null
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

    /** 标准启动握手：/ui/?token=... → 303 + Set-Cookie → /ui/clean 需要 Cookie。 */
    private fun handshake(server: StubHttpServer, token: String, cookie: String, page: String = "CLEAN-OK") {
        server.handler = { req ->
            when {
                req.path == "/ui/" && req.queryParam("token") == token -> StubResponse(
                    303, "", headers = listOf("Location" to "/ui/clean", "Set-Cookie" to "$cookie; Path=/"),
                )
                req.path == "/ui/" && req.header("cookie")?.contains(cookie.substringBefore('=')) == true ->
                    StubResponse(200, "<html><body><h1>$page</h1></body></html>")
                req.path == "/ui/clean" && req.header("cookie")?.contains(cookie.substringBefore('=')) == true ->
                    StubResponse(200, "<html><body><h1>$page</h1></body></html>")
                else -> StubResponse(401, "401 Unauthorized", contentType = "text/plain")
            }
        }
    }

    @Test
    fun tokenHandshake_completes_andCookiePersistsForProfile() {
        handshake(stub!!, "tkn1", "sid=A")
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/", token = "tkn1"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        assertTrue("页面应显示握手后的内容", TestSupport.device().wait(Until.hasObject(By.text("CLEAN-OK")), 20_000))
        TestSupport.waitForCondition(15_000) {
            stub!!.requests.any { it.path == "/ui/clean" && it.header("cookie")?.contains("sid=A") == true }
        }
        TestSupport.waitForCondition(10_000) {
            TestSupport.cookieFor(stub!!.origin)?.contains("sid=A") == true
        }
        assertEquals(1, stub!!.requests.count { it.queryParam("token") == "tkn1" })
        assertTrue(
            "握手成功后不应显示认证失败",
            compose.onAllNodesWithText("登录状态已失效", substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun reenterAndBackgroundReturn_keepCookie_withoutReplayingToken() {
        handshake(stub!!, "tkn1", "sid=A")
        TestSupport.seed(TestSupport.profile("a", "后台保持", "${stub!!.origin}/ui/", token = "tkn1"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("CLEAN-OK")), 20_000))
        val exchanges = stub!!.requests.count { it.queryParam("token") == "tkn1" }
        assertEquals(1, exchanges)

        TestSupport.device().pressHome()
        Thread.sleep(3_000)
        val intent = TestSupport.target.packageManager.getLaunchIntentForPackage(TestSupport.target.packageName)!!
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        TestSupport.target.startActivity(intent)
        assertTrue("回前台应保留页面", TestSupport.device().wait(Until.hasObject(By.text("CLEAN-OK")), 20_000))
        assertEquals("恢复不得重放 token", exchanges, stub!!.requests.count { it.queryParam("token") == "tkn1" })

        backToList()
        compose.openProfile("a")
        compose.waitForTag("web_content")
        TestSupport.waitForCondition(20_000) {
            stub!!.requests.count { it.path == "/ui/" && it.header("cookie")?.contains("sid=A") == true } >= 1
        }
        assertEquals("重进同一连接不得再次交换 token", 1, stub!!.requests.count { it.queryParam("token") == "tkn1" })
    }

    @Test
    fun switchingProfilesOnDifferentHosts_doesNotLeakCookie() {
        handshake(stub!!, "ta", "sid=A", page = "A-OK")
        handshake(second!!, "tb", "sid=B", page = "B-OK")
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/ui/", token = "ta"),
            TestSupport.profile("b", "乙", "${second!!.origin}/ui/", token = "tb"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("A-OK")), 20_000))
        backToList()
        compose.openMenu("b")
        compose.onNodeWithTag("menu_open").performClick()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("B-OK")), 20_000))
        assertTrue(
            "切换到另一主机不得携带上一站 Cookie",
            second!!.requests.none { it.header("cookie")?.contains("sid=A") == true },
        )
        TestSupport.waitForCondition(10_000) {
            second!!.requests.any { it.path == "/ui/clean" && it.header("cookie")?.contains("sid=B") == true }
        }
    }

    @Test
    fun sharedStorageFallback_sameHost_warnsInsteadOfFakeIsolation() {
        WebViewSessions.setMultiProfileOverrideForTesting(false)
        assertFalse(WebViewSessions.supportsMultiProfile(TestSupport.target))
        stub!!.handler = { req ->
            when (req.path) {
                "/ui/a/" -> StubResponse(200, "<html><body><h1>A-SHARED</h1></body></html>")
                "/ui/b/" -> StubResponse(200, "<html><body><h1>B-SHARED</h1></body></html>")
                else -> StubResponse(404, "not found", contentType = "text/plain")
            }
        }
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/ui/a/"),
            TestSupport.profile("b", "乙", "${stub!!.origin}/ui/b/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_session_notice")
        compose.waitForText("共用登录状态", substring = true)
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("A-SHARED")), 20_000))

        // 共享存储下同一主机/端口确实共用 Cookie；UI 必须明示，而不是假装已隔离。
        TestSupport.instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(stub!!.origin, "sid=shared; Path=/")
            CookieManager.getInstance().flush()
        }
        backToList()
        compose.openMenu("b")
        compose.onNodeWithTag("menu_open").performClick()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("B-SHARED")), 20_000))
        compose.waitForTag("web_session_notice")
        TestSupport.waitForCondition(10_000) {
            stub!!.requests.any { it.path == "/ui/b/" && it.header("cookie")?.contains("sid=shared") == true }
        }
    }

    @Test
    fun crossOriginAutomaticRedirect_isBlockedInPlace() {
        stub!!.handler = { req ->
            if (req.path == "/ui/") StubResponse(
                200,
                "<html><body><h1>HOME</h1><script>setTimeout(function(){location.href='https://example.org/out?token=leak'},400)</script></body></html>",
            ) else StubResponse(404, "not found", contentType = "text/plain")
        }
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForText("已阻止跨源自动跳转", substring = true)
        assertTrue(TestSupport.webViewUrl()?.startsWith("${stub!!.origin}/ui/") == true)
    }

    @Test
    fun sameOriginAutomaticRedirectOutsideMount_isBlockedInPlace() {
        stub!!.handler = { req ->
            when (req.path) {
                "/ui/" -> StubResponse(
                    200,
                    "<html><body><h1>MOUNT-HOME</h1><script>setTimeout(function(){location.href='/api/next'},400)</script></body></html>",
                )
                else -> StubResponse(200, "<html><body><h1>ESCAPED</h1></body></html>")
            }
        }
        TestSupport.seed(TestSupport.profile("a", "挂载", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForText("已阻止跳出挂载路径的自动跳转", substring = true)
        assertTrue(TestSupport.webViewUrl()?.endsWith("/ui/") == true)
        assertTrue("挂载路径外的页面不得加载", stub!!.requests.none { it.path == "/api/next" })
    }

    @Test
    fun externalLinkWithExternalDisabled_staysInWorkspace() {
        stub!!.handler = { req ->
            if (req.path == "/ui/") StubResponse(
                200,
                """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                   <body><h1>LINK-PAGE</h1><a href="https://example.org/" style="display:block;padding:32px">OUT-LINK</a></body></html>""".trimIndent(),
            ) else StubResponse(404, "not found", contentType = "text/plain")
        }
        TestSupport.seed(
            TestSupport.profile("a", "外链", "${stub!!.origin}/ui/").copy(openExternalLinksInBrowser = false),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        val link = TestSupport.device().wait(Until.findObject(By.text("OUT-LINK")), 20_000)
        assertTrue("页面应显示外链", link != null)
        link!!.click()
        compose.waitForText("已阻止跨源自动跳转", substring = true)
        assertTrue(TestSupport.webViewUrl()?.startsWith("${stub!!.origin}/ui/") == true)
    }

    @Test
    fun backKey_goesBackInHistory_thenExitsToList() {
        stub!!.handler = { req ->
            when (req.path) {
                "/ui/" -> StubResponse(
                    200,
                    """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                       <body><h1>PAGE-ONE</h1><a href="/ui/next" style="display:block;padding:32px">OPEN-NEXT-PAGE</a></body></html>""".trimIndent(),
                )
                "/ui/next" -> StubResponse(200, "<html><body><h1>PAGE-TWO</h1></body></html>")
                else -> StubResponse(404, "not found", contentType = "text/plain")
            }
        }
        TestSupport.seed(TestSupport.profile("a", "甲", "${stub!!.origin}/ui/"))
        launch()
        compose.waitForText("DSH Connect")
        compose.openProfile("a")
        compose.waitForTag("web_content")
        val next = TestSupport.device().wait(Until.findObject(By.text("OPEN-NEXT-PAGE")), 20_000)
        assertTrue("首页应显示可点击的同源链接", next != null)
        next!!.click()
        TestSupport.waitForCondition(20_000) {
            TestSupport.webViewUrl()?.endsWith("/ui/next") == true && TestSupport.webViewCanGoBack() == true
        }

        TestSupport.sendBackKey()
        assertTrue("第一次返回不应退出工作台", TestSupport.device().wait(Until.hasObject(By.text("PAGE-ONE")), 10_000))
        TestSupport.waitForCondition(10_000) { TestSupport.webViewUrl()?.endsWith("/ui/") == true }

        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        assertTrue(compose.onAllNodesWithText("PAGE-ONE").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun rotation_keepsSameWebViewAndPageState_withoutReload() {
        stub!!.handler = { req ->
            StubResponse(200, "<html><body><h1>ROTATE-PAGE</h1></body></html>")
        }
        TestSupport.seed(TestSupport.profile("a", "旋转", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("ROTATE-PAGE")), 20_000))
        TestSupport.js("window.__dshRotationMarker='kept'; 'ok'")
        val loadsBefore = stub!!.requests.count { it.path == "/ui/" }
        val urlBefore = TestSupport.webViewUrl()
        try {
            TestSupport.device().setOrientationLeft()
            Thread.sleep(1_500)
            assertEquals("旋转不得触发自动 reload", loadsBefore, stub!!.requests.count { it.path == "/ui/" })
            assertEquals("WebView 的导航上下文应保持", urlBefore, TestSupport.webViewUrl())
            assertEquals("同一 WebView 的页面 JS 状态应保留", "\"kept\"", TestSupport.js("window.__dshRotationMarker"))
        } finally {
            TestSupport.device().setOrientationNatural()
            Thread.sleep(800)
        }
    }

    @Test
    fun rendererGone_showsRecovery_andRecreatesWebViewWithoutKillingApp() {
        stub!!.handler = { StubResponse(200, "<html><body><h1>RENDER-PAGE</h1></body></html>") }
        TestSupport.seed(TestSupport.profile("a", "渲染", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("RENDER-PAGE")), 20_000))
        val loadsBefore = stub!!.requests.count { it.path == "/ui/" }

        assertTrue("测试钩子应已绑定当前 WebView", TestSupport.triggerRendererGone())
        compose.waitForTag("web_renderer_gone")
        compose.waitForText("网页渲染进程已退出")
        compose.onNodeWithTag("web_renderer_recover").performClick()
        compose.waitForTag("web_content")
        assertTrue(TestSupport.device().wait(Until.hasObject(By.text("RENDER-PAGE")), 20_000))
        TestSupport.waitForCondition(10_000) { stub!!.requests.count { it.path == "/ui/" } > loadsBefore }
    }

    @Test
    fun fileChooserCancel_returnsToPage_andStaysUsable() {
        stub!!.handler = { req ->
            StubResponse(
                200,
                """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head><body>
                   <h1>FILE-PAGE</h1>
                   <input id="f" type="file" style="display:none">
                   <button style="padding:32px;font-size:18px" onclick="document.getElementById('f').click()">CHOOSE-FILE</button>
                   </body></html>""".trimIndent(),
            )
        }
        TestSupport.seed(TestSupport.profile("a", "文件", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        repeat(2) { attempt ->
            val button = TestSupport.device().wait(Until.findObject(By.text("CHOOSE-FILE")), 20_000)
            assertTrue("第 ${attempt + 1} 次应能点击文件选择", button != null)
            button!!.click()
            assertTrue(
                "应打开系统文档选择器",
                TestSupport.device().wait(Until.hasObject(By.pkg("com.android.documentsui")), 10_000),
            )
            TestSupport.device().pressBack()
            assertTrue(
                "取消选择后页面必须继续可用（第 ${attempt + 1} 次）",
                TestSupport.device().wait(Until.hasObject(By.text("FILE-PAGE")), 10_000),
            )
        }
        assertTrue(TestSupport.webViewUrl()?.endsWith("/ui/") == true)
    }
}
