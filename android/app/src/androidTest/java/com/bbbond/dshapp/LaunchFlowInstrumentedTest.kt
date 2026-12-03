package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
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

/// 冷启动路由（设计 §7.2 / 管理页契约）：空库→连接列表空态；有连接无默认→列表；
/// 有默认→直达工作台；返回跟历史根→列表。旧“选择要打开的连接”页与首次绑定页假设已移除。
@RunWith(AndroidJUnit4::class)
class LaunchFlowInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>LAUNCH-OK</h1></body></html>") }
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

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @Test
    fun coldStart_withoutProfiles_showsEmptyConnectionList_notBindForm() {
        launch()
        compose.waitForText("还没有连接")
        compose.waitForText("DSH Connect")
        assertTrue(
            "空库首屏应提供添加入口（FAB 文本在未合并语义树中）",
            compose.onAllNodesWithText("添加连接", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        // 点主按钮才进入添加页
        compose.onNodeWithText("添加连接", useUnmergedTree = true).performClick()
        compose.waitForText("添加连接")
        compose.waitForTag("bind_save")
    }

    @Test
    fun coldStart_withProfilesButNoDefault_showsListInsteadOfLegacyPicker() {
        TestSupport.seed(
            TestSupport.profile("a", "配置甲", "https://a.example.test/ui/"),
            TestSupport.profile("b", "配置乙", "https://b.example.test/ui/"),
        )
        launch()
        compose.waitForText("DSH Connect")
        compose.waitForText("配置甲")
        compose.waitForText("配置乙")
        assertTrue(
            "旧选择页必须删除，列表即选择器",
            compose.onAllNodesWithText("选择要打开的连接").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun coldStart_withDefault_opensWebWorkspaceDirectly() {
        TestSupport.seed(
            TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        assertTrue(
            "默认连接应直接进入工作台，而不是连接列表",
            compose.onAllNodesWithText("DSH Connect").fetchSemanticsNodes().isEmpty(),
        )
        TestSupport.waitForCondition(15_000) { TestSupport.webViewUrl()?.startsWith(stub!!.origin) == true }
    }

    @Test
    fun backFromWorkspaceRoot_returnsToList_keepingDefault() {
        TestSupport.seed(
            TestSupport.profile("a", "主环境", "${stub!!.origin}/ui/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.waitForText("DSH Connect")
        compose.waitForText("主环境")
        assertEquals("a", TestSupport.repo().state.value.defaultProfileId)
    }

    @Test
    fun recreate_keepsProfileAndWorkspace() {
        TestSupport.seed(
            TestSupport.profile("a", "主环境", "${stub!!.origin}/ui/"),
            TestSupport.profile("b", "备环境", "${stub!!.origin}/ui/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        scenario?.recreate()
        compose.waitForTag("web_content")
        assertEquals("a", TestSupport.repo().state.value.defaultProfileId)
        assertEquals(2, TestSupport.repo().profiles.size)
        assertTrue(
            "重建后不应回退到旧列表/选择页",
            compose.onAllNodesWithText("还没有连接").fetchSemanticsNodes().isEmpty(),
        )
    }
}