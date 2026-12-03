package com.bbbond.dshapp

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.ui.ConnectionHomeDualPane
import com.bbbond.dshapp.ui.HomeContentBounds
import com.bbbond.dshapp.ui.HomeLayoutMode
import com.bbbond.dshapp.ui.HomeLayoutPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 连接主页双栏的交互契约：用固定宽度骨架验证
 * 「点击行只选中、详情里点打开才打开」以及详情动作标签齐全。
 * 布局决策的纯函数覆盖见 JVM 测试 ConnectionHomeLayoutTest。
 */
@RunWith(AndroidJUnit4::class)
class ConnectionHomeDualPaneInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    // ---------- 双栏交互 ----------

    private fun paneLayout() = HomeLayoutPlan(
        mode = HomeLayoutMode.DualPane,
        windowWidthDp = 340f,
        windowHeightDp = 720f,
        sidebarWidthDp = 140f,
        detailWidthDp = 176f,
        columnGapDp = 8f,
        horizontalPaddingDp = 8f,
        contentBounds = HomeContentBounds(0f, 0f, 340f, 720f),
    )

    private fun foldPaneLayout() = paneLayout().copy(
        mode = HomeLayoutMode.FoldDualPane,
        windowWidthDp = 800f,
        sidebarWidthDp = 220f,
        detailWidthDp = 340f,
        columnGapDp = 32f,
        horizontalPaddingDp = 16f,
        contentBounds = HomeContentBounds(0f, 0f, 800f, 720f),
    )

    private fun profile(id: String, name: String): ConnectionProfile = ConnectionProfile(
        id = id,
        name = name,
        baseUrl = "https://$id.example.com/",
        createdAt = "2026-11-17T00:00:00Z",
        updatedAt = "2026-11-17T00:00:00Z",
    )

    private fun setDualPane(
        onSelect: (String) -> Unit = {},
        onOpen: (String) -> Unit = {},
        onEdit: (String) -> Unit = {},
        onCopyAddress: (ConnectionProfile) -> Unit = {},
        onToggleFavorite: (ConnectionProfile) -> Unit = {},
        onSetDefault: (ConnectionProfile) -> Unit = {},
        onClearSession: (ConnectionProfile) -> Unit = {},
        onDelete: (ConnectionProfile) -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                ConnectionHomeDualPane(
                    layout = paneLayout(),
                    profiles = listOf(profile("a", "甲"), profile("b", "乙")),
                    defaultProfileId = "a",
                    selectedProfileId = "a",
                    onSelect = onSelect,
                    onOpen = onOpen,
                    onEdit = onEdit,
                    onCopyAddress = onCopyAddress,
                    onToggleFavorite = onToggleFavorite,
                    onSetDefault = onSetDefault,
                    onClearSession = onClearSession,
                    onDelete = onDelete,
                )
            }
        }
    }

    @Test
    fun sidebarClickSelectsWithoutOpening() {
        var selectedId: String? = null
        var openedId: String? = null
        setDualPane(onSelect = { selectedId = it }, onOpen = { openedId = it })
        compose.onNodeWithTag("sidebar_row_b").performClick()
        assertEquals("b", selectedId)
        assertNull(openedId)
    }

    @Test
    fun detailOpenButtonIsTheOnlyOpenEntry() {
        var openedId: String? = null
        setDualPane(onOpen = { openedId = it })
        compose.onNodeWithTag("detail_open").performClick()
        assertEquals("a", openedId)
    }

    @Test
    fun detailPaneExposesAllActionsAndLoginHint() {
        var cleared: ConnectionProfile? = null
        var deleted: ConnectionProfile? = null
        var copied: ConnectionProfile? = null
        setDualPane(
            onCopyAddress = { copied = it },
            onClearSession = { cleared = it },
            onDelete = { deleted = it },
        )
        compose.onNodeWithTag("detail_edit").assertExists()
        compose.onNodeWithTag("detail_default").assertExists()
        compose.onNodeWithTag("detail_favorite").assertExists()
        compose.onNodeWithTag("detail_clear_session").assertExists()
        compose.onNodeWithTag("detail_delete").assertExists()
        compose.onNodeWithText("首次连接可能需要在 DSH Web 中完成登录").assertExists()
        compose.onNodeWithTag("detail_copy_address").performClick()
        assertEquals("a", copied?.id)

        // 清除登录 / 删除只回调弹出确认对话框，不在详情内直接执行。
        compose.onNodeWithTag("detail_clear_session").performScrollTo().performClick()
        assertEquals("a", cleared?.id)
        compose.onNodeWithTag("detail_delete").performScrollTo().performClick()
        assertEquals("a", deleted?.id)
        assertNotNull(cleared)
        assertNotNull(deleted)
    }

    @Test
    fun foldDualPaneShowsSidebarSettings() {
        var settingsClicked = false
        compose.setContent {
            MaterialTheme {
                ConnectionHomeDualPane(
                    layout = foldPaneLayout(),
                    profiles = listOf(profile("a", "甲")),
                    defaultProfileId = "a",
                    selectedProfileId = "a",
                    onSelect = {},
                    onOpen = {},
                    onEdit = {},
                    onCopyAddress = {},
                    onToggleFavorite = {},
                    onSetDefault = {},
                    onClearSession = {},
                    onDelete = {},
                    onSettings = { settingsClicked = true },
                )
            }
        }
        compose.onNodeWithTag("sidebar_settings").assertExists()
        compose.onNodeWithText("DSH Connect").assertExists()
        compose.onNodeWithTag("sidebar_settings").performClick()
        assertTrue(settingsClicked)
    }
}
