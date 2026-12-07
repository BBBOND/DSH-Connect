package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.waitForTag
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 列表三点菜单必须开在按钮附近，不能退回卡片左上角。
 *
 * DropdownMenu 渲染在独立的 Popup 窗口里，Compose 的 boundsInWindow 相对 Popup 自身，
 * 因此这里用 UiAutomator 读取菜单项的屏幕坐标，检查菜单落在屏幕右侧区域。
 */
@RunWith(AndroidJUnit4::class)
class OverflowMenuPositionInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        TestSupport.resetVault()
        TestSupport.seed(TestSupport.profile("a", "NAS", "https://dsh.example.com:8443/"))
    }

    @After fun tearDown() {
        scenario?.close()
        scenario = null
        TestSupport.resetVault()
    }

    @Test
    fun menuOpensOnTheRightSideNearOverflowButton() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.openMenu("a")
        compose.waitForTag("menu_open")
        Thread.sleep(1_000)
        TestSupport.device().executeShellCommand("screencap -p /sdcard/dsh-m3-list.png")

        val device = TestSupport.device()
        val copyAddress = device.wait(Until.findObject(By.text("复制地址")), 5_000)
        assertNotNull("点击三点后应弹出菜单", copyAddress)
        // Text 的 bounds 只覆盖左对齐的字形，不能代表菜单的位置。
        // 找到包住文字的可点击菜单项，用整行范围判断弹层是否贴近右侧按钮。
        var menuRow = requireNotNull(copyAddress)
        while (!menuRow.isClickable && menuRow.parent != null) {
            menuRow = requireNotNull(menuRow.parent)
        }
        assertTrue("应找到可点击的菜单项", menuRow.isClickable)
        val bounds = menuRow.visibleBounds
        val screenWidth = device.displayWidth
        // 菜单锚在右侧三点按钮附近时，其中心应落在屏幕右半侧；锚到卡片左上角的旧实现会落在左侧。
        val center = (bounds.left + bounds.right) / 2
        assertTrue(
            "菜单应出现在右侧，实际中心=$center / 屏幕宽 $screenWidth（left=${bounds.left}, right=${bounds.right}）",
            center > screenWidth / 2,
        )
    }
}
