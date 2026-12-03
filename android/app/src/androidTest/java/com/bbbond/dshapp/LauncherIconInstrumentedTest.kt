package com.bbbond.dshapp

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.ui.LauncherIcon
import com.bbbond.dshapp.ui.LauncherIconStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 桌面图标样式切换（activity-alias 启停）。
 * 只操作 debug 包；用例结束恢复深色，避免把测试包留在浅色入口。
 */
@RunWith(AndroidJUnit4::class)
class LauncherIconInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: StubHttpServer? = null

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub = StubHttpServer().apply {
            handler = { StubResponse(200, "<html><body>ICON-OK</body></html>") }
            start()
        }
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        stub?.stop(); stub = null
        // 恢复默认，避免影响后续用例与桌面入口。
        LauncherIcon.apply(TestSupport.target, LauncherIconStyle.default)
        TestSupport.resetVault()
    }

    private fun launchSettings() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("DSH Connect")
        compose.onNodeWithContentDescription("设置").performClick()
        compose.waitForTag("settings_icon_style", 20_000)
    }

    /// 防止再次踩到「alias 由 namespace 命名、applicationId 带后缀」的坑：
    /// 组件名必须从系统解析，而不是字符串拼接。
    @Test
    fun bothAliasesResolveToDeclaredComponents() {
        val context = TestSupport.target
        val packageManager = context.packageManager
        val expectedName = "DSH Connect"
        assertEquals(expectedName, context.applicationInfo.loadLabel(packageManager).toString())
        val shareTarget = packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(expectedName, shareTarget.loadLabel(packageManager).toString())
        LauncherIconStyle.entries.forEach { style ->
            val component = LauncherIcon.resolve(context, style)
            assertNotNull("无法解析 $style 对应的 activity-alias", component)
            assertEquals(
                "组件必须属于被测应用包",
                TestSupport.target.packageName,
                component!!.packageName,
            )
            assertTrue(
                "组件类名应以 ${style.aliasSuffix} 结尾，实际 ${component.className}",
                component.className.endsWith(style.aliasSuffix),
            )
            val alias = packageManager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(expectedName, alias.loadLabel(packageManager).toString())
        }
    }

    @Test
    fun switchingStyle_enablesExactlyOneAlias() {
        LauncherIcon.apply(TestSupport.target, LauncherIconStyle.dark)
        assertTrue("初始应为深色入口", LauncherIcon.isEnabled(TestSupport.target, LauncherIconStyle.dark))

        launchSettings()

        compose.onNodeWithTag("icon_style_light").performScrollTo().performClick()
        TestSupport.waitForCondition(10_000) {
            LauncherIcon.current(TestSupport.target) == LauncherIconStyle.light
        }
        assertTrue(
            "浅色启用后深色入口必须关闭",
            !LauncherIcon.isEnabled(TestSupport.target, LauncherIconStyle.dark),
        )

        compose.onNodeWithTag("icon_style_dark").performScrollTo().performClick()
        TestSupport.waitForCondition(10_000) {
            LauncherIcon.current(TestSupport.target) == LauncherIconStyle.dark
        }
        assertTrue(
            "深色启用后浅色入口必须关闭",
            !LauncherIcon.isEnabled(TestSupport.target, LauncherIconStyle.light),
        )
    }

    @Test
    fun selectionSurvivesRecreate() {
        LauncherIcon.apply(TestSupport.target, LauncherIconStyle.light)
        launchSettings()
        // 进入设置页时应直接读到系统里的真实状态，而不是只看内存默认值。
        compose.waitForTag("icon_style_light")
        assertEquals(LauncherIconStyle.light, LauncherIcon.current(TestSupport.target))
        scenario?.recreate()
        compose.waitForTag("settings_icon_style", 20_000)
        assertEquals(
            "Activity 重建后仍显示已选择的样式",
            LauncherIconStyle.light,
            LauncherIcon.current(TestSupport.target),
        )
    }
}
