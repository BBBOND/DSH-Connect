package com.bbbond.dshapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.TestSupport.textOf
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.TokenUrl
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 剪贴板隐私（设计 §11）：进入添加页不得自动读取剪贴板；
/// 只有用户点“从剪贴板粘贴启动链接”才读取，token 保存到独立加密仓库，不进入普通 Profile。
@RunWith(AndroidJUnit4::class)
class ClipboardInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>CLIP-OK</h1></body></html>") }
            start()
        }
        val url = TokenUrl.assemble("${stub!!.origin}/ui/", "token", "clip-token")
        val clipboard = TestSupport.target.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("DSH", url))
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        TestSupport.resetVault()
    }

    @Test
    fun clipboardIsReadOnlyAfterExplicitPasteButton() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("还没有连接")
        compose.onNodeWithText("添加连接", useUnmergedTree = true).performClick()
        compose.waitForTag("bind_save")

        // 页面组合完成后不得自动填入剪贴板内容。
        Thread.sleep(500)
        assertFalse(
            "未点击粘贴按钮前不得读取剪贴板",
            compose.textOf("bind_url").contains(stub!!.origin),
        )
        assertTrue(compose.textOf("bind_token").isEmpty())

        compose.onNodeWithTag("bind_paste").performClick()
        TestSupport.waitForCondition(5_000) {
            compose.textOf("bind_url") == "${stub!!.origin}/ui/"
        }

        // 粘贴令牌首次导航使用，另行加密保存；Profile/磁盘不得出现明文。
        compose.waitForTag("bind_http_consent")
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForTag("web_content")
        TestSupport.waitForCondition(15_000) {
            stub!!.requests.any { it.path == "/ui/" && it.queryParam("token") == "clip-token" }
        }
        val saved = TestSupport.repo().profiles.single()
        assertNull(saved.token)
        assertTrue(TestSupport.repo().hasSavedToken(saved.id))
        assertTrue(TestSupport.repo().savedEntryUrl(saved.id)?.let { TokenUrl.parse(it)?.token } == "clip-token")
        assertFalse(TestSupport.privateFilesContain("clip-token"))
    }
}