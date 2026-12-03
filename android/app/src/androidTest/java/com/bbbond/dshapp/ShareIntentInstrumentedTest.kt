package com.bbbond.dshapp

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForFieldText
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.fillField
import com.bbbond.dshapp.TestSupport.textOf
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.token.TokenUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 分享入口（设计 §7.3 / 安全）：ACTION_SEND 的启动 URL 预填添加页；
/// 令牌只进入密码框内部值，不得出现在可见文本或已保存 Profile。
@RunWith(AndroidJUnit4::class)
class ShareIntentInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() = TestSupport.resetVault()

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        TestSupport.resetVault()
    }

    @Test
    fun sharedLaunchUrl_prefillsAddScreen_withoutExposingToken() {
        val launchUrl = TokenUrl.assemble("https://dsh.example.com:8443/ui/", "token", "shared-token")
        val intent = Intent(TestSupport.target, MainActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "DSH 启动地址 $launchUrl")
        }
        scenario = ActivityScenario.launch(intent)
        compose.waitForText("添加连接")
        compose.waitForText("https://dsh.example.com:8443/ui/")
        assertTrue(
            "完整启动 URL（含 token）不得残留于地址框",
            compose.onAllNodes(hasText(launchUrl, substring = true)).fetchSemanticsNodes().isEmpty(),
        )
        val visibleTokenNodes = compose.onAllNodes(
            hasText("shared-token", substring = true) and
                androidx.compose.ui.test.SemanticsMatcher.keyNotDefined(
                    androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                ),
        ).fetchSemanticsNodes()
        assertTrue("token 不得出现在可见文本节点（仅密码框掩码显示）", visibleTokenNodes.isEmpty())
        assertTrue(TestSupport.repo().profiles.isEmpty())

        // 保存后令牌单独加密落盘；Profile 和私有目录不得出现明文。
        compose.fillField("bind_name", "分享连接")
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForTag("web_content")
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.waitForText("分享连接")
        val saved = TestSupport.repo().profiles.single()
        assertTrue(saved.token == null)
        assertTrue(TestSupport.repo().hasSavedToken(saved.id))
        assertTrue(TestSupport.repo().savedEntryUrl(saved.id)?.let { TokenUrl.parse(it)?.token } == "shared-token")
        assertTrue(!TestSupport.privateFilesContain("shared-token"))
    }

    @Test
    fun newShareDuringDraft_requiresConfirmationBeforeReplacingForm() {
        val original = "https://draft.example.com/ui/"
        val incoming = "https://shared.example.com/ui/"
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("还没有连接")
        compose.onNodeWithText("添加连接", useUnmergedTree = true).performClick()
        compose.waitForTag("bind_url")
        compose.fillField("bind_url", original)
        compose.fillField("bind_name", "正在编辑")

        fun sendShare() {
            scenario!!.onActivity { activity ->
                activity.startActivity(Intent(activity, MainActivity::class.java).apply {
                    action = Intent.ACTION_SEND
                    type = "text/plain"
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(Intent.EXTRA_TEXT, incoming)
                })
            }
            compose.waitForText("打开新分享的连接？")
        }

        sendShare()
        compose.onNodeWithText("继续编辑").performClick()
        assertEquals(original, compose.textOf("bind_url"))
        assertEquals("正在编辑", compose.textOf("bind_name"))

        sendShare()
        compose.onNodeWithText("放弃修改并打开链接").performClick()
        compose.waitForFieldText("bind_url", incoming)
        assertEquals("", compose.textOf("bind_name"))
        assertTrue(TestSupport.repo().profiles.isEmpty())
    }
}
