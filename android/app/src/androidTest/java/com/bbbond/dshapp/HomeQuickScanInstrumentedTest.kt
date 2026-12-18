package com.bbbond.dshapp

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.token.TokenUrl
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses real long-press input and the scanner ActivityResult contract; only camera results are injected. */
@RunWith(AndroidJUnit4::class)
class HomeQuickScanInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var monitor: Instrumentation.ActivityMonitor? = null
    private val token = "scan-instrumented-fixture"
    private val launch = "https://scan.example.com/ui/?token=$token"

    @Before fun setUp() { TestSupport.resetVault() }
    @After fun tearDown() {
        monitor?.let { TestSupport.instrumentation.removeMonitor(it) }
        scenario?.close()
        TestSupport.resetVault()
    }
    private fun openHome() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("add_connection_toolbar")
    }
    private fun scannerResult(raw: String?) {
        val data = Intent().apply {
            if (raw != null) {
                putExtra("SCAN_RESULT", raw)
                putExtra("SCAN_RESULT_FORMAT", "QR_CODE")
            }
        }
        monitor = TestSupport.instrumentation.addMonitor(
            "com.bbbond.dshapp.localization.LocalizedCaptureActivity",
            Instrumentation.ActivityResult(if (raw == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, data), true,
        )
    }
    private fun hold(tag: String) {
        compose.onNodeWithTag(tag).performTouchInput { longClick(durationMillis = 650) }
    }

    @Test fun populatedListHasNoBottomAddButton_andShortClickStillOpensEditor() {
        TestSupport.seed(TestSupport.profile("a", "已有连接", "https://existing.example.com/"))
        openHome()
        compose.onNodeWithTag("add_connection_empty").assertDoesNotExist()
        compose.onAllNodesWithText("添加连接").assertCountEquals(0)
        compose.onNodeWithTag("add_connection_toolbar").performClick()
        compose.waitForTag("bind_save")
    }

    @Test fun emptyAddButtonLongPressSavesEncryptedConfigurationWithoutOpeningEditorOrWorkspace() {
        scannerResult(launch)
        openHome()
        compose.onNodeWithTag("add_connection_empty").assertExists()
        hold("add_connection_empty")
        TestSupport.waitForCondition { TestSupport.repo().profiles.size == 1 }
        val profile = TestSupport.repo().profiles.single()
        assertEquals("DSH " + profile.id.take(6).uppercase(), profile.name)
        assertEquals("https://scan.example.com/ui/", profile.baseUrl)
        assertNull(profile.token)
        assertNull(TestSupport.repo().state.value.defaultProfileId)
        assertEquals(token, TokenUrl.parse(requireNotNull(TestSupport.repo().savedEntryUrl(profile.id)))?.token)
        assertFalse(TestSupport.privateFilesContain(token))
        assertEquals(1, requireNotNull(monitor).hits)
        compose.onNodeWithTag("bind_save").assertDoesNotExist()
        compose.onNodeWithTag("web_content").assertDoesNotExist()
        compose.onNodeWithTag("add_connection_empty").assertDoesNotExist()
    }

    @Test fun toolbarLongPressSavesConfigurationAndPreservesExistingDefaultSelection() {
        TestSupport.seed(TestSupport.profile("a", "已有连接", "https://existing.example.com/"))
        scannerResult("http://192.168.2.10/ui/?token=$token")
        openHome()
        hold("add_connection_toolbar")
        TestSupport.waitForCondition { TestSupport.repo().profiles.size == 2 }
        val added = TestSupport.repo().profiles.single { it.id != "a" }
        assertFalse(added.allowPrivateHttp)
        assertNull(TestSupport.repo().state.value.defaultProfileId)
        assertEquals(1, requireNotNull(monitor).hits)
        compose.onNodeWithTag("bind_save").assertDoesNotExist()
        compose.onAllNodesWithText("添加连接").assertCountEquals(0)
    }

    @Test fun publicHttpScanSavesButStillRequiresExplicitHttpConsent() {
        scannerResult("http://public-scan.example.test/ui/?token=$token")
        openHome()
        hold("add_connection_empty")
        TestSupport.waitForCondition { TestSupport.repo().profiles.size == 1 }
        val profile = TestSupport.repo().profiles.single()
        assertEquals("http://public-scan.example.test/ui/", profile.baseUrl)
        assertFalse(profile.allowPrivateHttp)
        assertNull(TestSupport.repo().state.value.defaultProfileId)
        compose.waitForText("此地址使用 HTTP", substring = true)
        compose.onNodeWithTag("bind_save").assertDoesNotExist()
        compose.onNodeWithTag("web_content").assertDoesNotExist()
    }

    @Test fun cancellingScannerKeepsEmptyHomeWithoutTriggeringNormalClick() {
        scannerResult(null)
        openHome()
        hold("add_connection_toolbar")
        TestSupport.waitForCondition { requireNotNull(monitor).hits == 1 }
        compose.waitForTag("add_connection_empty")
        compose.onNodeWithTag("bind_save").assertDoesNotExist()
        assertTrue(TestSupport.repo().profiles.isEmpty())
    }

    @Test fun invalidScanDoesNotCreateConfigurationOrOpenEditor() {
        scannerResult("https://scan.example.com/ui/")
        openHome()
        hold("add_connection_empty")
        compose.waitForText("这不是有效的 DSH 启动二维码", substring = true)
        assertTrue(TestSupport.repo().profiles.isEmpty())
        compose.onNodeWithTag("bind_save").assertDoesNotExist()
    }
}
