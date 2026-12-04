package com.bbbond.dshapp

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForText
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 设置页「关于 → 版本更新」：显示 PackageManager 读到的版本号，点击后进入检查并落到可读结果
///（最新 / 发现新版本 / 可重试的失败，取决于设备网络与当前 release）。
@RunWith(AndroidJUnit4::class)
class UpdateSettingsInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        TestSupport.resetVault()
    }

    @Test
    fun aboutSection_showsVersion_andRunsUpdateCheck() {
        TestSupport.seed(TestSupport.profile("update-source", "更新源", "https://dsh.example.com/ui/"))
        val versionName = TestSupport.target.packageManager
            .getPackageInfo(TestSupport.target.packageName, 0)
            .versionName
            .orEmpty()
        assertTrue("测试包应能读到 versionName", versionName.isNotBlank())

        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("DSH Connect")
        compose.onNodeWithContentDescription("设置").performClick()
        compose.waitForText("设置")
        compose.onNodeWithTag("settings_update_section").performScrollTo()
        compose.waitForText(versionName)
        compose.onNodeWithTag("settings_check_update").performScrollTo().performClick()

        // 真实网络请求在后台完成；30s 覆盖 10s 连接/读取超时。失败态也允许，但不能停在“检查中”。
        compose.waitUntil(timeoutMillis = 30_000) {
            val status = updateStatus()
            status.contains("已是最新版本") || status.contains("发现新版本") || status.contains("检查失败")
        }
        val status = updateStatus()
        assertFalse("检查结束不应停留在检查中: $status", status.contains("正在连接"))
        if (status.contains("检查失败")) {
            // 失败必须可重试。
            compose.onNodeWithTag("settings_retry_update").assertExists()
        }
    }

    private fun updateStatus(): String = compose.onNodeWithTag("settings_update_status")
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }
        .orEmpty()
}
