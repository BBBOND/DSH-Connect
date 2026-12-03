package com.bbbond.dshapp

import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 设置页（设计 §9 / 隐私）：诊断复制不含地址/连接名/Token/Cookie；
/// “清除所有网页数据”是显式全局操作，但不得删除连接配置。
@RunWith(AndroidJUnit4::class)
class SettingsInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body>SETTINGS-OK</body></html>") }
            start()
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        TestSupport.resetVault()
    }

    @Test
    fun diagnosticsCopy_containsNoAddressOrCredentials() {
        TestSupport.seed(TestSupport.profile("a", "秘密连接", "${stub!!.origin}/ui/", token = "secret-token"))
        TestSupport.instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(stub!!.origin, "sid=diagcookie; Path=/")
            CookieManager.getInstance().flush()
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("DSH Connect")
        compose.onNodeWithContentDescription("设置").performClick()
        compose.waitForText("设置")
        compose.onNodeWithTag("settings_copy_diagnostics").performScrollTo().performClick()
        compose.waitForText("诊断信息已复制", substring = true)

        val clipboard = TestSupport.target.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val report = clipboard.primaryClip?.getItemAt(0)?.coerceToText(TestSupport.target)?.toString().orEmpty()
        assertTrue("诊断应包含系统信息", report.contains("DSH Remote 诊断") && report.contains("Android"))
        assertFalse("不得包含连接名", report.contains("秘密连接"))
        assertFalse("不得包含地址/host", report.contains("127.0.0.1"))
        assertFalse("不得包含 token", report.contains("secret-token"))
        assertFalse("不得包含 Cookie", report.contains("diagcookie"))
        assertFalse("不得包含 Cookie 名", report.contains("sid="))
    }

    @Test
    fun clearAllWebData_isExplicitGlobalAction_andKeepsProfiles() {
        TestSupport.seed(TestSupport.profile("a", "家里", "${stub!!.origin}/ui/"))
        TestSupport.instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(stub!!.origin, "sid=to-clear; Path=/")
            CookieManager.getInstance().flush()
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("DSH Connect")
        compose.onNodeWithContentDescription("设置").performClick()
        compose.waitForText("设置")
        compose.onNodeWithTag("settings_clear_web_data").performScrollTo().performClick()
        compose.waitForText("清除所有网页数据？")
        compose.onNodeWithText("全部清除").performClick()
        TestSupport.waitForCondition(10_000) {
            CookieManager.getInstance().getCookie(stub!!.origin) == null
        }
        compose.waitForText("已清除所有连接的网页数据", substring = true)
        assertTrue("清除网页数据不得删除连接配置", TestSupport.repo().profiles.size == 1)
    }
}