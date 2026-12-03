package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 新产品契约：加密保存令牌；普通启动先用 Cookie，仅主框架 401 后恢复认证一次。
 * resetSingleton + 清除 TransientEntries 模拟仓库/临时状态重建，不声称真实杀进程验证。
 */
@RunWith(AndroidJUnit4::class)
class SavedTokenInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var server: StubHttpServer
    private val base get() = "${server.origin}/ui/"
    private val secret = "instrumentation-" + "saved-credential-2026"

    @Before fun before() {
        TestSupport.resetVault()
        server = StubHttpServer().apply { start() }
    }

    @After fun after() {
        scenario?.close()
        server.stop()
        TestSupport.resetVault()
    }

    private fun saveToken() {
        val profile = TestSupport.profile("saved", "加密令牌", base)
        assertNotNull(TestSupport.repo().saveProfile(profile, makeDefault = true, newToken = secret))
    }

    private fun rebuildRepository(): ProfileRepository {
        TransientEntries.clear()
        ProfileRepository.resetSingletonForTesting()
        return TestSupport.repo()
    }

    private fun authenticatedServer() {
        server.handler = { req ->
            when {
                req.path == "/ui/" && req.queryParam("token") == secret -> StubResponse(
                    303, "", headers = listOf("Location" to "/ui/clean", "Set-Cookie" to "saved_session=valid; Path=/; HttpOnly"),
                )
                req.path in listOf("/ui/", "/ui/clean") && req.header("cookie")?.contains("saved_session=valid") == true ->
                    StubResponse(200, "<html><body><h1>SAVED-AUTH-OK</h1></body></html>")
                req.path == "/favicon.ico" -> StubResponse(204)
                else -> StubResponse(401, "Unauthorized", contentType = "text/plain")
            }
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("web_content")
    }

    @Test fun repositoryRebuild_recoversEncryptedToken_withoutPlaintextInProfilesOrFiles() {
        saveToken()
        val restored = rebuildRepository()
        assertTrue(restored.hasSavedToken("saved"))
        assertEquals(secret, restored.savedEntryUrl("saved")?.let { TokenUrl.parse(it)?.token })
        assertNull(restored.profiles.single().token)
        assertEquals(base, restored.profiles.single().baseUrl)
        assertFalse("私有文件（含 DataStore）不得含明文令牌", TestSupport.privateFilesContain(secret))
        assertNull(TransientEntries.peek("saved"))
    }

    @Test fun changingOriginOrMount_invalidatesSavedToken_andCannotRestoreItByChangingBack() {
        saveToken()
        var repo = rebuildRepository()
        val original = repo.profiles.single()
        assertNotNull(repo.saveProfile(original.copy(baseUrl = "https://other.example.test/ui/"), true))
        repo = rebuildRepository()
        assertNull(repo.savedEntryUrl("saved"))
        assertFalse(repo.hasSavedToken("saved"))
        assertNotNull(repo.saveProfile(original, true))
        assertNull(rebuildRepository().savedEntryUrl("saved"))

        saveToken()
        repo = rebuildRepository()
        assertNotNull(repo.saveProfile(repo.profiles.single().copy(baseUrl = "${server.origin}/other/"), true))
        assertNull(rebuildRepository().savedEntryUrl("saved"))
    }

    @Test fun renameWithoutNewToken_preservesSavedCredential() {
        saveToken()
        val repo = rebuildRepository()
        assertNotNull(repo.saveProfile(repo.profiles.single().copy(name = "改名"), true))
        val restored = rebuildRepository()
        assertEquals("改名", restored.profiles.single().name)
        assertEquals(secret, restored.savedEntryUrl("saved")?.let { TokenUrl.parse(it)?.token })
    }

    @Test fun deletionAndIdReuse_cannotRecoverPreviousToken() {
        saveToken()
        assertTrue(rebuildRepository().remove("saved"))
        assertNull(rebuildRepository().savedEntryUrl("saved"))
        assertNotNull(TestSupport.repo().saveProfile(TestSupport.profile("saved", "新连接", base), true))
        val restored = rebuildRepository()
        assertFalse(restored.hasSavedToken("saved"))
        assertNull(restored.savedEntryUrl("saved"))
    }

    @Test fun explicitClearToken_preservesProfileAndSurvivesRebuild() {
        saveToken()
        TestSupport.repo().clearToken("saved")
        val restored = rebuildRepository()
        assertEquals("saved", restored.profiles.single().id)
        assertFalse(restored.hasSavedToken("saved"))
        assertNull(restored.savedEntryUrl("saved"))
    }

    @Test fun coldRestart_withExistingCookie_loadsBaseUrlAndDoesNotReplaySavedToken() {
        authenticatedServer()
        saveToken()
        rebuildRepository()
        launch()
        TestSupport.waitForCondition {
            server.requests.any { it.path == "/ui/clean" && it.header("cookie")?.contains("saved_session=valid") == true }
        }
        val tokensBefore = server.requests.count { it.queryParam("token") == secret }
        assertEquals(1, tokensBefore)

        // 关闭 Activity、清掉进程态临时入口并重建仓库，但保留 WebView Cookie/Profile 数据。
        scenario?.close()
        scenario = null
        TransientEntries.clear()
        ProfileRepository.resetSingletonForTesting()
        launch()
        // 第二次冷启动已有 Cookie：直接请求稳定 /ui/ 并返回页面，不会再走 /ui/clean。
        // 第二次冷启动已有 Cookie：最后一次 /ui/ 必须是 cookie 请求且无 token。
        TestSupport.waitForCondition {
            server.requests.count { it.path == "/ui/" } >= 2 &&
                server.requests.lastOrNull { it.path == "/ui/" }
                    ?.header("cookie")?.contains("saved_session=valid") == true
        }
        TestSupport.waitForCondition {
            server.requests.lastOrNull { it.path == "/ui/" }?.header("cookie")?.contains("saved_session=valid") == true
        }
        assertEquals("重启后已有 Cookie 不应主动重放保存令牌", 1,
            server.requests.count { it.queryParam("token") == secret })
    }

    @Test fun mainFrame401_retriesStoredTokenExactlyOnce_andClearsCredentialHistory() {
        authenticatedServer()
        saveToken()
        rebuildRepository()
        launch()
        TestSupport.waitForCondition {
            server.requests.any { it.path == "/ui/clean" && it.header("cookie")?.contains("saved_session=valid") == true }
        }
        TestSupport.waitForCondition { TestSupport.js("document.readyState") == "\"complete\"" }
        val entries = server.requests.filter { it.path == "/ui/" }
        assertEquals("一次 baseUrl 请求 + 一次令牌恢复", 2, entries.size)
        assertNull(entries.first().queryParam("token"))
        assertEquals(secret, entries.last().queryParam("token"))
        TestSupport.waitForCondition {
            TestSupport.webViewHistory()?.let { history -> history.isNotEmpty() && history.none { TokenUrl.parse(it)?.token != null } } == true
        }
    }

    @Test fun existingCookie_reopenUsesBaseUrl_withoutSendingSavedTokenAgain() {
        authenticatedServer()
        saveToken()
        // 模拟本次新绑定，首次允许携带临时入口。
        TransientEntries.put("saved", TokenUrl.assemble(base, "token", secret))
        launch()
        TestSupport.waitForCondition { TestSupport.webViewUrl()?.endsWith("/ui/clean") == true }
        TestSupport.waitForCondition { TestSupport.js("document.readyState") == "\"complete\"" }
        val countBefore = server.requests.size
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.openMenu("saved")
        compose.onNodeWithTag("menu_open").performClick()
        compose.waitForTag("web_content")
        TestSupport.waitForCondition {
            server.requests.drop(countBefore).any { it.path == "/ui/" && it.header("cookie")?.contains("saved_session=valid") == true }
        }
        assertTrue(server.requests.drop(countBefore).none { it.queryParam("token") != null })
        assertEquals(1, server.requests.count { it.queryParam("token") == secret })
    }

    @Test fun second401_stopsAndOffersUpdate_withoutRetryLoop() {
        server.handler = { StubResponse(401, "Unauthorized", contentType = "text/plain") }
        saveToken()
        rebuildRepository()
        launch()
        compose.waitForTag("web_error")
        TestSupport.waitForCondition { server.requests.any { it.queryParam("token") == secret } }
        compose.waitForText("重新绑定")
        // 短观察窗口验证没有立即自动重试；不用于声称长时间网络稳定性。
        Thread.sleep(1_500)
        val entries = server.requests.filter { it.path == "/ui/" }
        assertEquals(2, entries.size)
        assertNull(entries.first().queryParam("token"))
        assertEquals(1, entries.count { it.queryParam("token") == secret })
        assertNull(TestSupport.repo().profiles.single().token)
    }
}
