package com.bbbond.dshapp

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.openProfile
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.TokenUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 主闭环（设计 §7.3）：空列表→添加→保存→工作台→系统返回→列表→再次打开同一连接。
/// 不依赖任何原生工具栏；工作台是纯 WebView。
@RunWith(AndroidJUnit4::class)
class NavigationSmokeInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>NAV-OK</h1></body></html>") }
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
    fun addConnection_opensWorkspace_backToList_reopenWithoutReadding() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("还没有连接")
        compose.onNodeWithText("添加连接", useUnmergedTree = true).performClick()
        compose.waitForTag("bind_save")
        val full = TokenUrl.assemble("${stub!!.origin}/ui/", "token", "nav-token")
        compose.onNodeWithTag("bind_url").performTextReplacement(full)
        compose.onNodeWithTag("bind_name").performTextReplacement("导航态")
        compose.onNodeWithTag("bind_default").performScrollTo().performClick()
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()

        // 用户取消默认后，「保存并打开」仍立即进入工作台。
        compose.waitForTag("web_content")
        val saved = TestSupport.repo().profiles.single()
        assertEquals(null, TestSupport.repo().defaultProfile)
        assertEquals("导航态", saved.name)
        assertEquals("${stub!!.origin}/ui/", saved.baseUrl)
        assertEquals("nav-token 不得落在 Profile", null, saved.token)

        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.waitForText("导航态")
        assertEquals(1, TestSupport.repo().profiles.size)

        compose.openProfile(saved.id)
        compose.waitForTag("web_content")
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.waitForText("导航态")
        assertEquals("重复打开不得新增连接", 1, TestSupport.repo().profiles.size)
    }

    @Test
    fun returningFromWorkspace_restoresListScrollPosition() {
        val profiles = (0..13).map { index ->
            val suffix = index.toString().padStart(2, '0')
            TestSupport.profile("p$suffix", "连接$suffix", "${stub!!.origin}/$suffix/", favorite = index < 10)
        }
        TestSupport.seed(*profiles.toTypedArray())
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("profile_grid")
        val grid = compose.onNodeWithTag("profile_grid")
        grid.performScrollToIndex(10)
        fun scrollPosition(): Float = grid.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val position = scrollPosition()
        assertTrue(position >= 8f)
        compose.openProfile("p10")
        compose.waitForTag("web_content")

        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        assertTrue("列表应回到之前滚动过的位置", scrollPosition() >= position - 1f)
    }
}
