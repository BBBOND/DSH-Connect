package com.bbbond.dshapp.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bbbond.dshapp.R
import com.bbbond.dshapp.TestSupport
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.remoteupdate.RemoteUpdateJob
import com.bbbond.dshapp.remoteupdate.RemoteUpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 首页连接行「更多」按钮的蓝点与菜单更新项（Compose 仪器测试）：
 * 只驱动 [ConnectionRow] 的 updateState，不触网；无更新/旧网关/未知与更新中、失败态逐一断言。
 */
@RunWith(AndroidJUnit4::class)
class RemoteUpdateUiInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun str(id: Int, vararg args: Any?): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    @Before
    fun setUp() {
        TestSupport.setTestLanguage("zh-Hans")
    }

    private fun profile(id: String = "a") = ConnectionProfile(
        id = id,
        name = "甲",
        baseUrl = "https://$id.example.com/",
        createdAt = "2026-12-18T00:00:00Z",
        updatedAt = "2026-12-18T00:00:00Z",
    )

    private fun setRow(
        initial: RemoteUpdateState,
        onRequestUpdate: () -> Unit = {},
    ): MutableState<RemoteUpdateState> {
        val state = mutableStateOf(initial)
        compose.setContent {
            DSHAppTheme(UiSettings()) {
                Column {
                    ConnectionRow(
                        profile = profile(),
                        isDefault = true,
                        isFirst = true,
                        isLast = true,
                        onOpen = {},
                        onEdit = {},
                        onCopyAddress = {},
                        onToggleFavorite = {},
                        onSetDefault = {},
                        onClearSession = {},
                        onDelete = {},
                        updateState = state.value,
                        onRequestUpdate = onRequestUpdate,
                    )
                }
            }
        }
        return state
    }

    private fun badge() = compose.onNodeWithTag("update_badge_a", useUnmergedTree = true)

    private fun menuDescription(): List<String> =
        compose.onNodeWithTag("profile_menu_a").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    @Test
    fun availableState_showsBlueBadgeWithAccessibility_andUpdateMenuItemAtTop() {
        var requests = 0
        setRow(
            RemoteUpdateState.Available(
                currentVersion = "0.3.0-rc.3",
                latestVersion = "0.3.0-rc.4",
                checkedAt = 1_766_000_000,
            ),
        ) { requests += 1 }

        badge().assertExists()
        val description = menuDescription()
        assertTrue("保留原“管理”描述: $description", description.contains(str(R.string.profile_list_screen_manage)))
        assertTrue("蓝点需有可用更新描述: $description", description.contains(str(R.string.remote_update_available)))
        // 原 48dp 热区仍是同一个 testTag，蓝点不新增可点击节点。
        compose.onNodeWithTag("profile_menu_a").assertExists()

        compose.onNodeWithTag("profile_menu_a").performClick()
        compose.onNodeWithTag("menu_update").assertExists()
        compose.onNodeWithText(str(R.string.remote_update_menu_update_to_s, "0.3.0-rc.4")).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_menu_current_s, "0.3.0-rc.3")).assertExists()
        compose.onNodeWithTag("menu_update_retry").assertDoesNotExist()
        compose.onNodeWithTag("menu_update_progress").assertDoesNotExist()

        // 菜单点击只请求确认回调（由首页弹 SDialog），本身不发请求。
        compose.onNodeWithTag("menu_update").performClick()
        compose.waitForIdle()
        assertEquals(1, requests)
        compose.onNodeWithTag("menu_update").assertDoesNotExist()
    }

    @Test
    fun unknownUnsupportedAndUpToDate_showNoBadgeAndNoUpdateMenuItems() {
        val state = setRow(RemoteUpdateState.Unknown)
        val hidden = listOf(
            RemoteUpdateState.Unknown,
            RemoteUpdateState.Unsupported,
            RemoteUpdateState.UpToDate(currentVersion = "0.3.0-rc.4", latestVersion = "0.3.0-rc.4"),
        )
        hidden.forEachIndexed { index, value ->
            state.value = value
            compose.waitForIdle()
            badge().assertDoesNotExist()
            assertFalse(
                "没有更新可用时不应宣称有可用更新: ${menuDescription()}",
                menuDescription().contains(str(R.string.remote_update_available)),
            )
            compose.onNodeWithTag("profile_menu_a").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("menu_update").assertDoesNotExist()
            compose.onNodeWithTag("menu_update_progress").assertDoesNotExist()
            compose.onNodeWithTag("menu_update_error").assertDoesNotExist()
            compose.onNodeWithTag("menu_update_retry").assertDoesNotExist()
            // 原有菜单项仍在，更新项只做顶部增量。
            compose.onNodeWithTag("menu_open").assertExists()
            if (index < hidden.lastIndex) {
                compose.onNodeWithTag("menu_open").performClick()
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun updatingState_hidesBadgeAndShowsDisabledProgressWithStage() {
        setRow(
            RemoteUpdateState.Updating(
                job = RemoteUpdateJob(
                    id = "job-1",
                    state = "switching",
                    target = "0.3.0-rc.4",
                    previous = "0.3.0-rc.3",
                ),
                currentVersion = "0.3.0-rc.3",
                latestVersion = "0.3.0-rc.4",
                updateAvailable = true,
            ),
        )
        badge().assertDoesNotExist()
        assertFalse(menuDescription().contains(str(R.string.remote_update_available)))

        compose.onNodeWithTag("profile_menu_a").performClick()
        compose.onNodeWithTag("menu_update_progress").assertExists().assertIsNotEnabled()
        compose.onNodeWithTag("menu_update_stage", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_stage_switching)).assertExists()
        compose.onNodeWithTag("menu_update").assertDoesNotExist()
        compose.onNodeWithTag("menu_update_retry").assertDoesNotExist()
    }

    @Test
    fun failedState_showsErrorAndRetry_andBadgeOnlyWhileUpdateStillAvailable() {
        var retries = 0
        val state = setRow(
            RemoteUpdateState.Failed(
                message = "rollback failed",
                currentVersion = "0.3.0-rc.3",
                latestVersion = "0.3.0-rc.4",
                updateAvailable = true,
            ),
        ) { retries += 1 }
        badge().assertExists()
        assertTrue(menuDescription().contains(str(R.string.remote_update_available)))

        compose.onNodeWithTag("profile_menu_a").performClick()
        compose.onNodeWithTag("menu_update_error").assertExists()
        compose.onNodeWithTag("menu_update_error_detail", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("rollback failed").assertExists()
        compose.onNodeWithTag("menu_update_retry").assertExists()
        compose.onNodeWithText(str(R.string.remote_update_menu_retry_to_s, "0.3.0-rc.4")).assertExists()
        compose.onNodeWithTag("menu_update_retry").performClick()
        compose.waitForIdle()
        assertEquals(1, retries)
        compose.onNodeWithTag("menu_update_retry").assertDoesNotExist()

        // 任务失败但服务端报告已无可用更新：错误与重试仍可看，蓝点消失。
        state.value = RemoteUpdateState.Failed(
            message = "rollback failed",
            currentVersion = "0.3.0-rc.3",
            latestVersion = "0.3.0-rc.4",
            updateAvailable = false,
        )
        compose.waitForIdle()
        badge().assertDoesNotExist()
        compose.onNodeWithTag("profile_menu_a").performClick()
        compose.onNodeWithTag("menu_update_error").assertExists()
        compose.onNodeWithTag("menu_update_retry").assertExists()
    }
}
