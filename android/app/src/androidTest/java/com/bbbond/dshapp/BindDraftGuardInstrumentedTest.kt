package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.fillField
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.sendBackKey
import com.bbbond.dshapp.TestSupport.textOf
import com.bbbond.dshapp.TestSupport.waitForCondition
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.CredentialEditPolicy
import com.bbbond.dshapp.token.TokenUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 绑定页返回确认与换 Origin 令牌策略的端到端契约（debug 包）。 */
@RunWith(AndroidJUnit4::class)
class BindDraftGuardInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null
    private var other: StubHttpServer? = null
    private val base get() = "${stub!!.origin}/ui/"
    private val destination get() = "${other!!.origin}/ui/"

    @Before fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>BIND-GUARD-OK</h1></body></html>") }
            start()
        }
        other = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>OTHER-OK</h1></body></html>") }
            start()
        }
    }

    @After fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); other?.stop()
        stub = null; other = null
        TestSupport.resetVault()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun openEdit() {
        compose.waitForTag("web_content")
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_edit").performClick()
        compose.waitForTag("bind_save")
    }

    @Test fun backWithoutChangesDoesNotAskToDiscard() {
        TestSupport.seed(TestSupport.profile("a", "甲", base), defaultId = "a")
        launch()
        openEdit()

        TestSupport.sendBackKey()

        compose.waitForTag("profile_grid")
        compose.onAllNodesWithTag("discard_cancel").assertCountEquals(0)
    }

    @Test fun dirtyDraftIsConfirmedBeforeDiscarding_andContinueKeepsEditing() {
        TestSupport.seed(TestSupport.profile("a", "甲", base), defaultId = "a")
        launch()
        openEdit()
        compose.fillField("bind_name", "未保存的新名")

        TestSupport.sendBackKey()
        compose.waitForTag("discard_cancel")
        compose.onNodeWithTag("discard_cancel").performClick()
        compose.onAllNodesWithTag("discard_cancel").assertCountEquals(0)
        assertEquals("未保存的新名", compose.textOf("bind_name"))

        TestSupport.sendBackKey()
        compose.waitForTag("discard_return")
        compose.onNodeWithTag("discard_return").performClick()
        compose.waitForTag("profile_grid")
        assertEquals("甲", TestSupport.repo().profiles.single().name)
    }

    @Test fun savingFromBackPrompt_persistsDraftAndLeaves() {
        TestSupport.seed(TestSupport.profile("a", "甲", base), defaultId = "a")
        launch()
        openEdit()
        compose.fillField("bind_name", "弹框保存的新名")

        TestSupport.sendBackKey()
        compose.waitForTag("discard_save")
        compose.onNodeWithTag("discard_save").performClick()

        compose.waitForTag("profile_grid")
        compose.onAllNodesWithTag("discard_cancel").assertCountEquals(0)
        TestSupport.waitForCondition { TestSupport.repo().profiles.single().name == "弹框保存的新名" }
    }

    @Test fun savingDirtyDraftLeavesPageWithoutDiscardPrompt() {
        TestSupport.seed(TestSupport.profile("a", "甲", base), defaultId = "a")
        launch()
        openEdit()
        compose.fillField("bind_name", "已保存的新名")

        compose.onNodeWithTag("bind_save").performClick()

        compose.waitForTag("profile_grid")
        compose.onAllNodesWithTag("discard_cancel").assertCountEquals(0)
        TestSupport.waitForCondition { TestSupport.repo().profiles.single().name == "已保存的新名" }
    }

    @Test fun changedOriginWithSavedTokenRequiresExplicitChoice() {
        TestSupport.seed(
            TestSupport.profile("a", "甲", base),
            defaultId = "a",
            tokens = mapOf("a" to "old-secret"),
        )
        launch()
        openEdit()
        compose.fillField("bind_url", destination)

        compose.onNodeWithTag("bind_save").performClick()

        compose.waitForText(CredentialEditPolicy.ORIGIN_CHANGED_MESSAGE)
        assertEquals(base, TestSupport.repo().profiles.single().baseUrl)
        assertTrue(TestSupport.repo().hasSavedToken("a"))
        assertEquals("old-secret", TestSupport.repo().savedEntryUrl("a")?.let { TokenUrl.parse(it)?.token })

        // 显式清除后才允许继续原有改地址二次确认流程。
        compose.onNodeWithTag("bind_clear_token").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        // 该确认框暂无 testTag；按当前应用语言的资源文案定位，不写死中文。
        val reauth = TestSupport.target.resources.getString(R.string.bind_screen_save_and_sign_in_again)
        compose.waitForText(reauth)
        compose.onNodeWithText(reauth, useUnmergedTree = true).performClick()
        compose.waitForTag("web_content")
        TestSupport.waitForCondition { TestSupport.repo().profiles.single().baseUrl == destination }
        assertFalse(TestSupport.repo().hasSavedToken("a"))
    }

    @Test fun explicitClearOnSameOriginDeletesSavedToken() {
        TestSupport.seed(
            TestSupport.profile("a", "甲", base),
            defaultId = "a",
            tokens = mapOf("a" to "old-secret"),
        )
        launch()
        openEdit()
        compose.onNodeWithTag("bind_clear_token").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()

        TestSupport.waitForCondition { !TestSupport.repo().hasSavedToken("a") }
        assertEquals(base, TestSupport.repo().profiles.single().baseUrl)
    }
}
