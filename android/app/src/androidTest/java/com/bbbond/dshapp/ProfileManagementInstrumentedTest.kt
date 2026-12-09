package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.fillField
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.CredentialEditPolicy
import com.bbbond.dshapp.token.TokenUrl
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 连接管理（设计 §5 / 管理页契约）：令牌单独加密保存，Profile 不含明文、编辑/默认/删除/重绑、
/// HTTP 明文需显式同意、同主机端口冲突提示、改 origin 需确认。
@RunWith(AndroidJUnit4::class)
class ProfileManagementInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null
    private var other: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>MGMT-OK</h1></body></html>") }
            start()
        }
        other = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body><h1>OTHER-OK</h1></body></html>") }
            start()
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        other?.stop(); other = null
        TestSupport.resetVault()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun backToList() {
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
    }

    @Test
    fun pasteFullLaunchUrl_savesEncryptedTokenOutsideProfile() {
        launch()
        compose.waitForText("还没有连接")
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
        compose.fillField("bind_url", TokenUrl.assemble("${stub!!.origin}/ui/", "token", "tkn-1"))
        compose.fillField("bind_name", "办公网")
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitForTag("web_content")
        backToList()

        val saved = TestSupport.repo().profiles.single()
        assertEquals("办公网", saved.name)
        assertEquals("${stub!!.origin}/ui/", saved.baseUrl)
        assertNull("Profile 不得含令牌明文", saved.token)
        assertTrue(TestSupport.repo().hasSavedToken(saved.id))
        assertEquals("tkn-1", TestSupport.repo().savedEntryUrl(saved.id)?.let { TokenUrl.parse(it)?.token })
        assertFalse("DataStore/私有文件不得出现 token 明文", TestSupport.privateFilesContain("tkn-1"))
        scenario?.close()
        scenario = null
        com.bbbond.dshapp.token.TransientEntries.clear()
        com.bbbond.dshapp.store.ProfileRepository.resetSingletonForTesting()
        assertEquals("绑定后重建仓库应能恢复已加密保存的令牌", "tkn-1",
            TestSupport.repo().savedEntryUrl(saved.id)?.let { TokenUrl.parse(it)?.token })
        assertTrue(
            "首个连接应自动设为默认",
            TestSupport.repo().state.value.defaultProfileId == saved.id,
        )
    }

    @Test
    fun publicHttpCanBeSavedAfterExplicitConsent() {
        launch()
        compose.waitForTag("add_connection_toolbar")
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
        compose.fillField("bind_url", "http://public-http.example.test/ui/")
        compose.fillField("bind_name", "HTTP 授权测试")
        // This verifies the HTTP policy through the button's accessibility action.
        // Avoid screen-coordinate clicks while the form is settling after the IME closes.
        compose.onNodeWithTag("bind_save").assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.waitForTag("bind_error")
        assertTrue(TestSupport.repo().profiles.isEmpty())
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        TestSupport.waitForCondition { TestSupport.repo().profiles.size == 1 }
        val saved = TestSupport.repo().profiles.single()
        assertEquals("http://public-http.example.test/ui/", saved.baseUrl)
        assertTrue(saved.allowPrivateHttp)
    }

    @Test
    fun separateTokenInput_savedEncryptedWithoutPlaintext() {
        TestSupport.seed(TestSupport.profile("seed", "已有", "${other!!.origin}/ui/"))
        launch()
        compose.waitForText("连接")
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
        compose.fillField("bind_url", "${stub!!.origin}/ui/")
        compose.fillField("bind_token", "typed-token")
        compose.fillField("bind_name", "手工")
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        TestSupport.waitForCondition(15_000) { TestSupport.repo().profiles.any { it.name == "手工" } }
        val added = TestSupport.repo().profiles.single { it.name == "手工" }
        assertNull(added.token)
        assertTrue(TestSupport.repo().hasSavedToken(added.id))
        assertEquals("typed-token", TestSupport.repo().savedEntryUrl(added.id)?.let { TokenUrl.parse(it)?.token })
        assertFalse(TestSupport.privateFilesContain("typed-token"))
        assertNull("非首个连接未勾选默认时不得改变默认", TestSupport.repo().state.value.defaultProfileId)
    }

    @Test
    fun editRenamesProfileThroughMenu() {
        TestSupport.seed(TestSupport.profile("a", "旧名", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_edit").performClick()
        compose.waitForText("编辑连接")
        compose.fillField("bind_name", "新名")
        compose.onNodeWithTag("bind_save").performClick()
        // 不能等文本：编辑页的输入框本身也有「新名」，会提前匹配。等仓库状态落定。
        TestSupport.waitForCondition(15_000) { TestSupport.repo().profiles.single().name == "新名" }
    }

    @Test
    fun setDefaultFromMenuMovesMarker() {
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/a/"),
            TestSupport.profile("b", "乙", "${other!!.origin}/b/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.openMenu("b")
        compose.onNodeWithTag("menu_default").performClick()
        TestSupport.waitForCondition { TestSupport.repo().state.value.defaultProfileId == "b" }
        compose.waitForText("默认连接")
        assertEquals("b", TestSupport.repo().state.value.defaultProfileId)
    }

    @Test
    fun deleteDefault_transfersToRemaining_andDeletingLastShowsEmptyList() {
        TestSupport.seed(
            TestSupport.profile("a", "甲", "${stub!!.origin}/a/"),
            TestSupport.profile("b", "乙", "${other!!.origin}/b/"),
            defaultId = "a",
        )
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_delete").performClick()
        compose.waitForText("删除连接？")
        compose.onNodeWithText("删除").performClick()
        compose.waitForText("乙")
        assertEquals("b", TestSupport.repo().state.value.defaultProfileId)
        assertEquals(listOf("b"), TestSupport.repo().profiles.map { it.id })

        compose.openMenu("b")
        compose.onNodeWithTag("menu_delete").performClick()
        compose.waitForText("删除连接？")
        compose.onNodeWithText("删除").performClick()
        compose.waitForText("还没有连接")
        assertTrue(TestSupport.repo().profiles.isEmpty())
    }

    @Test
    fun httpWithoutConsent_isRejected_thenExplicitConsentPersistsFlag() {
        TestSupport.seed(TestSupport.profile("seed", "已有", "${other!!.origin}/ui/"))
        launch()
        compose.waitForText("连接")
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
        compose.fillField("bind_url", "http://127.0.0.1:${stub!!.port}/ui/")
        compose.fillField("bind_name", "内网 HTTP")
        compose.waitForTag("bind_http_consent")
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForText("HTTP", substring = true)
        assertEquals(1, TestSupport.repo().profiles.size)

        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForTag("web_content")
        backToList()
        compose.waitForText("内网 HTTP")
        val saved = TestSupport.repo().profiles.single { it.name == "内网 HTTP" }
        assertTrue(saved.allowPrivateHttp)
        assertTrue(saved.baseUrl.startsWith("http://127.0.0.1:"))
    }

    @Test
    fun duplicateOrigin_showsPortIsolationWarning() {
        TestSupport.seed(TestSupport.profile("a", "已有", "${stub!!.origin}/ui/"), defaultId = "a")
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
        compose.fillField("bind_url", "${stub!!.origin}/another/")
        compose.waitForText("已有连接使用相同主机和端口", substring = true)
        compose.fillField("bind_name", "同源")
        compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        // 相同 Origin 提示不阻止保存和打开。
        compose.waitForTag("web_content")
        backToList()
        compose.waitForText("同源")
    }

    @Test
    fun editingOriginRequiresConfirmation() {
        TestSupport.seed(
            TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"),
            defaultId = "a",
            tokens = mapOf("a" to "saved-old-token"),
        )
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_edit").performClick()
        compose.waitForText("编辑连接")
        compose.fillField("bind_url", "${other!!.origin}/ui/")
        // 换 Origin 且本机有已保存令牌：必须先由用户显式清除或替换，不能静默沿用旧令牌。
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForText(CredentialEditPolicy.ORIGIN_CHANGED_MESSAGE)
        assertEquals("${stub!!.origin}/ui/", TestSupport.repo().profiles.single().baseUrl)
        assertTrue(TestSupport.repo().hasSavedToken("a"))
        compose.onNodeWithTag("bind_clear_token").performScrollTo().performClick()
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForText("地址已变更", substring = true)
        // 页面上同时有一张同名警告卡，必须等真正的确认弹窗按钮出现再点。
        compose.waitForText("保存并重新认证")
        compose.onNodeWithText("保存并重新认证", useUnmergedTree = true).performClick()
        compose.waitForTag("web_content")
        backToList()
        compose.waitForText("家里")
        assertEquals("${other!!.origin}/ui/", TestSupport.repo().profiles.single().baseUrl)
        assertFalse("地址变更后旧保存令牌必须失效", TestSupport.repo().hasSavedToken("a"))
    }

    @Test
    fun rebindInvalidProfile_keepsNameAndDefault_resetsStatus() {
        TestSupport.seed(
            TestSupport.profile("a", "家里", "${stub!!.origin}/ui/", status = ProfileStatus.invalid),
            defaultId = "a",
            tokens = mapOf("a" to "old-saved-token"),
        )
        launch()
        compose.waitForTag("web_content")
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_edit").performClick()
        compose.waitForText("重新绑定「家里」")
        compose.fillField("bind_url", "${other!!.origin}/ui/")
        compose.fillField("bind_token", "new-token")
        compose.onNodeWithTag("bind_save").performClick()
        compose.waitForTag("web_content")
        val p = TestSupport.repo().state.value.profiles.single()
        assertEquals("家里", p.name)
        assertEquals(ProfileStatus.ok, p.status)
        assertEquals("a", TestSupport.repo().state.value.defaultProfileId)
        assertNull(p.token)
        assertEquals("new-token", TestSupport.repo().savedEntryUrl(p.id)?.let { TokenUrl.parse(it)?.token })
        assertFalse(TestSupport.privateFilesContain("old-saved-token"))
        assertFalse(TestSupport.privateFilesContain("new-token"))
    }
}
