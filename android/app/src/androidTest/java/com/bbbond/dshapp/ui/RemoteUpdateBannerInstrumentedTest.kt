package com.bbbond.dshapp.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bbbond.dshapp.R
import com.bbbond.dshapp.TestSupport
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.remoteupdate.RemoteUpdateJob
import com.bbbond.dshapp.remoteupdate.RemoteUpdateNotice
import com.bbbond.dshapp.remoteupdate.RemoteUpdateRecord
import com.bbbond.dshapp.remoteupdate.RemoteUpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 首页固定更新提示的 Compose 仪器测试：进行中横幅（名称/目标版本/阶段/进度/重连）、
 * 完成横幅（版本/重新加载/关闭/重组后仍在）、失败横幅（错误摘要/重试/关闭）与无提示时空态。
 */
@RunWith(AndroidJUnit4::class)
class RemoteUpdateBannerInstrumentedTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun str(id: Int, vararg args: Any?): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    @Before
    fun setUp() {
        TestSupport.setTestLanguage("zh-Hans")
    }

    private fun profile(id: String = "a", name: String = "甲") = ConnectionProfile(
        id = id,
        name = name,
        baseUrl = "https://$id.example.com/",
        createdAt = "2026-12-18T00:00:00Z",
        updatedAt = "2026-12-18T00:00:00Z",
    )

    private fun job(state: String, target: String = "0.3.0-rc.4") = RemoteUpdateJob(
        id = "job-1",
        state = state,
        target = target,
        previous = "0.3.0-rc.3",
    )

    private fun setBanners(
        records: State<Map<String, RemoteUpdateRecord>>,
        notices: State<Map<String, RemoteUpdateNotice>>,
        onReloadWorkspace: ((String) -> Unit)? = {},
        onRetryUpdate: (String) -> Unit = {},
        onDismissNotice: (String) -> Unit = {},
    ) {
        compose.setContent {
            DSHAppTheme(UiSettings()) {
                RemoteUpdateBannerHost(
                    profiles = listOf(profile()),
                    records = records.value,
                    notices = notices.value,
                    onReloadWorkspace = onReloadWorkspace,
                    onRetryUpdate = onRetryUpdate,
                    onDismissNotice = onDismissNotice,
                )
            }
        }
    }

    @Test
    fun updatingBanner_showsNameTargetStageProgressAndReconnecting() {
        val records = mutableStateOf(
            mapOf(
                "a" to RemoteUpdateRecord(
                    state = RemoteUpdateState.Updating(
                        job = job("staging"),
                        currentVersion = "0.3.0-rc.3",
                        latestVersion = "0.3.0-rc.4",
                        updateAvailable = true,
                        reconnecting = true,
                    ),
                    lastCheckedAt = 1_000L,
                ),
            ),
        )
        val notices = mutableStateOf(emptyMap<String, RemoteUpdateNotice>())
        setBanners(records, notices)

        compose.onNodeWithTag("remote_update_progress_banner_a").assertIsDisplayed()
        compose.onNodeWithTag("remote_update_progress_indicator_a", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_banner_updating_s, "甲")).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_banner_target_s, "0.3.0-rc.4"), substring = true).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_stage_staging), substring = true).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_stage_reconnecting), substring = true).assertExists()
        compose.onAllNodesWithTag("remote_update_result_banner_a").fetchSemanticsNodes().isEmpty()

        // 同一横幅随阶段/重连状态更新（重组不丢失）。
        records.value = mapOf(
            "a" to RemoteUpdateRecord(
                state = RemoteUpdateState.Updating(
                    job = job("switching"),
                    currentVersion = "0.3.0-rc.3",
                    latestVersion = "0.3.0-rc.4",
                    reconnecting = false,
                ),
            ),
        )
        compose.waitForIdle()
        compose.onNodeWithTag("remote_update_progress_banner_a").assertExists()
        compose.onNodeWithText(str(R.string.remote_update_stage_switching), substring = true).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_stage_staging), substring = true).assertDoesNotExist()
        compose.onNodeWithText(str(R.string.remote_update_stage_reconnecting), substring = true).assertDoesNotExist()
    }

    @Test
    fun completedBanner_showsVersionReloadDismissAndStaysUntilClosed() {
        var reloads = 0
        var dismissals = 0
        val records = mutableStateOf(
            mapOf(
                "a" to RemoteUpdateRecord(
                    state = RemoteUpdateState.UpToDate("0.3.0-rc.4", "0.3.0-rc.4"),
                ),
            ),
        )
        val notices = mutableStateOf<Map<String, RemoteUpdateNotice>>(
            mapOf(
                "a" to RemoteUpdateNotice.Completed(
                    profileId = "a",
                    version = "0.3.0-rc.4",
                    targetVersion = "0.3.0-rc.4",
                    jobId = "job-1",
                ),
            ),
        )
        setBanners(
            records,
            notices,
            onReloadWorkspace = { reloads += 1 },
            onDismissNotice = { dismissals += 1 },
        )

        compose.onNodeWithTag("remote_update_result_banner_a").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.remote_update_completed_s, "0.3.0-rc.4")).assertExists()
        compose.onNodeWithText(str(R.string.remote_update_result_completed_hint)).assertExists()
        compose.onNodeWithTag("remote_update_result_reload_a").assertExists()
        compose.onNodeWithTag("remote_update_result_dismiss_a").assertExists()
        compose.onAllNodesWithTag("remote_update_progress_banner_a").fetchSemanticsNodes().isEmpty()

        // 无关重组后仍保留，直到用户手点关闭。
        records.value = records.value + ("a" to RemoteUpdateRecord(RemoteUpdateState.UpToDate("0.3.0-rc.4", "0.3.0-rc.4"), 2_000L))
        compose.waitForIdle()
        compose.onNodeWithTag("remote_update_result_banner_a").assertExists()

        compose.onNodeWithTag("remote_update_result_reload_a").performClick()
        compose.waitForIdle()
        assertEquals(1, reloads)
        compose.onNodeWithTag("remote_update_result_banner_a").assertExists()

        compose.onNodeWithTag("remote_update_result_dismiss_a").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissals)
        compose.onNodeWithTag("remote_update_result_banner_a").assertExists() // 由 Store 清掉 notice 后才消失
    }

    @Test
    fun failedBanner_showsErrorRetryAndDismiss_andRetryOnlyWhenActionable() {
        var retries = 0
        var dismissals = 0
        val failedState = RemoteUpdateState.Failed(
            message = "rollback failed",
            currentVersion = "0.3.0-rc.3",
            latestVersion = "0.3.0-rc.4",
            updateAvailable = true,
        )
        val records = mutableStateOf(mapOf("a" to RemoteUpdateRecord(failedState)))
        val notices = mutableStateOf<Map<String, RemoteUpdateNotice>>(
            mapOf(
                "a" to RemoteUpdateNotice.Failed(
                    profileId = "a",
                    message = "rollback failed",
                    targetVersion = "0.3.0-rc.4",
                    jobId = "job-1",
                ),
            ),
        )
        setBanners(
            records,
            notices,
            onRetryUpdate = { retries += 1 },
            onDismissNotice = { dismissals += 1 },
        )

        compose.onNodeWithTag("remote_update_result_banner_a").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.remote_update_failed_title)).assertExists()
        compose.onNodeWithText("rollback failed").assertExists()
        compose.onNodeWithTag("remote_update_result_retry_a").assertExists()
        compose.onNodeWithTag("remote_update_result_dismiss_a").assertExists()
        compose.onAllNodesWithTag("remote_update_result_reload_a").fetchSemanticsNodes().isEmpty()
        compose.onAllNodesWithTag("remote_update_progress_banner_a").fetchSemanticsNodes().isEmpty()

        compose.onNodeWithTag("remote_update_result_retry_a").performClick()
        compose.waitForIdle()
        assertEquals(1, retries)

        // 状态变为不可重试（例如刷新后已无可用更新）时仍可看到错误与关闭，但不给无效重试。
        records.value = mapOf("a" to RemoteUpdateRecord(RemoteUpdateState.Unknown))
        compose.waitForIdle()
        compose.onNodeWithTag("remote_update_result_banner_a").assertExists()
        compose.onNodeWithTag("remote_update_result_retry_a").assertDoesNotExist()

        compose.onNodeWithTag("remote_update_result_dismiss_a").performClick()
        compose.waitForIdle()
        assertEquals(1, dismissals)
    }

    @Test
    fun bannerHost_isAbsentWhenNothingIsUpdatingOrNotified() {
        val records = mutableStateOf(
            mapOf("a" to RemoteUpdateRecord(RemoteUpdateState.Available("0.3.0-rc.3", "0.3.0-rc.4"))),
        )
        val notices = mutableStateOf(emptyMap<String, RemoteUpdateNotice>())
        setBanners(records, notices)

        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("remote_update_progress_banner_a").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("remote_update_result_banner_a").fetchSemanticsNodes().isEmpty())
        assertTrue(
            compose.onAllNodesWithText(str(R.string.remote_update_banner_updating_s, "甲"), substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
    }
}
