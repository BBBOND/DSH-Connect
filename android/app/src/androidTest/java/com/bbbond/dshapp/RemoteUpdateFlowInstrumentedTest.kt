package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 真机上的远程更新冒烟：真实加密凭据 → 原生 Bearer GET/POST → 确认弹窗 → 轮询完成 → 清除蓝点。
 * 本机回环上的 [StubHttpServer] 扮演新版网关；不访问任何真实桌面端。
 */
@RunWith(AndroidJUnit4::class)
class RemoteUpdateFlowInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val id = "remote-ui"
    private val token = "device-token-remote-ui"
    private lateinit var server: StubHttpServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val stagingSent = AtomicBoolean(false)
    private val posts = AtomicInteger(0)

    private val availableJson =
        """{"protocol":1,"supported":true,"current":"0.3.0-rc.3","channel":"rc","latest":"0.3.0-rc.4",""" +
            """"updateAvailable":true,"checkedAt":1766000000,"job":null}"""
    private val stagingJson =
        """{"protocol":1,"supported":true,"current":"0.3.0-rc.3","channel":"rc","latest":"0.3.0-rc.4",""" +
            """"updateAvailable":true,"checkedAt":1766000005,"job":{"id":"job-ui","state":"staging",""" +
            """"target":"0.3.0-rc.4","previous":"0.3.0-rc.3","updated":false,"restarted":false,"error":null,""" +
            """"startedAt":1766000001,"finishedAt":null}}"""
    private val completedJson =
        """{"protocol":1,"supported":true,"current":"0.3.0-rc.4","channel":"rc","latest":"0.3.0-rc.4",""" +
            """"updateAvailable":false,"checkedAt":1766000010,"job":{"id":"job-ui","state":"completed",""" +
            """"target":"0.3.0-rc.4","previous":"0.3.0-rc.3","updated":true,"restarted":true,"error":null,""" +
            """"startedAt":1766000001,"finishedAt":1766000010}}"""
    private val acceptedJson =
        """{"accepted":true,"job":{"id":"job-ui","state":"queued","target":"0.3.0-rc.4",""" +
            """"previous":"0.3.0-rc.3","updated":false,"restarted":false,"error":null,""" +
            """"startedAt":1766000001,"finishedAt":null}}"""

    @Before
    fun setUp() {
        TestSupport.resetVault()
        // 已关闭提醒的 ack 会持久化；测试复用固定 profileId/jobId，必须先清掉才能重复运行。
        TestSupport.target.getSharedPreferences("remote_update_notices", Context.MODE_PRIVATE)
            .edit().clear().commit()
        server = StubHttpServer()
        server.handler = { request ->
            if (request.path != RemoteUpdateEndpointPath) {
                StubResponse(404, "not found", "text/plain")
            } else {
                when (request.method) {
                    "GET" -> {
                        val body = when {
                            posts.get() == 0 -> availableJson
                            !stagingSent.getAndSet(true) -> stagingJson
                            else -> completedJson
                        }
                        StubResponse(200, body, "application/json")
                    }
                    "POST" -> {
                        posts.incrementAndGet()
                        StubResponse(202, acceptedJson, "application/json")
                    }
                    else -> StubResponse(405, "method not allowed", "text/plain")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        scenario = null
        server.stop()
        TestSupport.target.getSharedPreferences("remote_update_notices", Context.MODE_PRIVATE)
            .edit().clear().commit()
        TestSupport.resetVault()
    }

    private fun baseUrl() = "http://127.0.0.1:${server.port}/"

    @Test
    fun badgeConfirmThenPollingCompletionShowsSnackbarAndClearsBadge() {
        TestSupport.seed(
            TestSupport.profile(id, "远程更新测试", baseUrl()),
            tokens = mapOf(id to token),
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)

        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("profile_menu_$id").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("update_badge_$id", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val firstGet = server.requests.firstOrNull { it.method == "GET" && it.path == RemoteUpdateEndpointPath }
        assertTrue("首页出现后应向网关请求更新状态", firstGet != null)
        assertEquals("Bearer $token", firstGet!!.header("authorization"))
        assertNull("原生更新请求不能携带 WebView Cookie", firstGet.header("cookie"))

        // 点更新先弹确认；取消不发 POST。
        compose.onNodeWithTag("profile_menu_$id").performClick()
        compose.onNodeWithTag("menu_update").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_confirm").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("remote_update_cancel").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_confirm").fetchSemanticsNodes().isEmpty()
        }
        assertEquals("取消确认不应触发更新", 0, posts.get())

        // 再次打开菜单，确认后 POST 202 → 状态 updating → 轮询到 completed。
        compose.onNodeWithTag("profile_menu_$id").performClick()
        compose.onNodeWithTag("menu_update").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_confirm").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("remote_update_confirm").performClick()
        compose.waitUntil(10_000) { posts.get() == 1 }
        val post = server.requests.firstOrNull { it.method == "POST" && it.path == RemoteUpdateEndpointPath }
        assertTrue(post != null)
        assertEquals("Bearer $token", post!!.header("authorization"))
        assertNull(post.header("cookie"))

        // POST 被接受后立刻：Snackbar 反馈 + 首页固定区域的进行中横幅（不再只依赖菜单或一次性事件）。
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("已开始更新桌面端 DSH 至 0.3.0-rc.4", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_progress_banner_$id").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("正在更新 远程更新测试", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("目标版本：0.3.0-rc.4", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("remote_update_progress_indicator_$id", useUnmergedTree = true).assertExists()
        // 第一次轮询拿到 staging：仍是同一进行中横幅，阶段文案更新。
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("正在下载安装", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_progress_banner_$id").fetchSemanticsNodes().isNotEmpty()
        }

        // completed 后：持久结果横幅（新版本 + 重新加载 + 关闭），进行中横幅/蓝点消失，菜单不再出现更新项。
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("remote_update_result_banner_$id").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("桌面端 DSH 已更新到 0.3.0-rc.4。", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("update_badge_$id", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("remote_update_progress_banner_$id").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("remote_update_result_reload_$id").assertExists()
        compose.onNodeWithTag("remote_update_result_dismiss_$id").assertExists()
        // 不自动消失：停留一段时间后完成通知仍在。
        Thread.sleep(1_200)
        compose.waitForIdle()
        compose.onNodeWithTag("remote_update_result_banner_$id").assertExists()

        // 用户手动关闭才消失；之后同一 completed 任务不再复发。
        compose.onNodeWithTag("remote_update_result_dismiss_$id").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTag("remote_update_result_banner_$id").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("profile_menu_$id").performClick()
        compose.onNodeWithTag("menu_update").assertDoesNotExist()
        compose.onNodeWithTag("menu_update_progress").assertDoesNotExist()
        compose.onNodeWithTag("menu_update_retry").assertDoesNotExist()
        compose.onNodeWithTag("menu_open").assertExists()

        // 关闭后模拟 Activity/进程重建：已确认的 job key 从 SharedPreferences 读回，
        // 服务端仍返回同一 completed job 时，完成横幅不得再次出现。
        val getsBeforeRestart = server.requests.count {
            it.method == "GET" && it.path == RemoteUpdateEndpointPath
        }
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("profile_menu_$id").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(10_000) {
            server.requests.count { it.method == "GET" && it.path == RemoteUpdateEndpointPath } > getsBeforeRestart
        }
        Thread.sleep(800)
        compose.waitForIdle()
        assertTrue(
            "已关闭的同一 job 在重建后不得再次显示完成横幅",
            compose.onAllNodesWithTag("remote_update_result_banner_$id").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            compose.onAllNodesWithTag("update_badge_$id", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
    }

    private companion object {
        const val RemoteUpdateEndpointPath = "/__dshctl/v1/dsh/update"
    }
}
