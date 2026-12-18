package com.bbbond.dshapp

import android.content.Intent
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.jsOn
import com.bbbond.dshapp.TestSupport.onMain
import com.bbbond.dshapp.TestSupport.openMenu
import com.bbbond.dshapp.TestSupport.openProfile
import com.bbbond.dshapp.TestSupport.waitForCondition
import com.bbbond.dshapp.TestSupport.waitForJs
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.TestSupport.webViewFor
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.stub.StubResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceSplitInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val stub = StubHttpServer()
    private val manager get() = checkNotNull(TestSupport.workspaceManager())

    @Before
    fun setUp() {
        TestSupport.resetVault()
        stub.handler = { request ->
            StubResponse(200, """<html><head><link rel="icon" href="data:,"></head>
                <body onclick="document.title='CLICKED'" ontouchstart="document.title='TOUCHED'" style="margin:0;height:100vh">
                <h1>${request.path}</h1><textarea id="draft"></textarea></body></html>""")
        }
        stub.start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        stub.stop()
        TestSupport.resetVault()
    }

    private fun launch(ids: String = "ab") {
        val profiles = ids.map { id ->
            val profile = TestSupport.profile("$id", "$id", "${stub.origin}/ui/$id/")
            if (id == 'v') profile.copy(connectionMode = ConnectionMode.tailscale) else profile
        }
        TestSupport.seed(*profiles.toTypedArray(), defaultId = "a")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("web_content")
        ready("a")
    }

    private fun ready(id: String) = waitForJs(
        id, "document.readyState === 'complete' && document.querySelector('h1').textContent", "\"/ui/$id/\"",
    )

    private fun backToList() {
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
    }

    private fun addFromMenu(id: String) {
        compose.openMenu(id)
        compose.waitForTag("menu_add_split")
        compose.onNodeWithTag("menu_add_split").performClick()
    }

    private fun tap(tag: String) {
        compose.waitForTag(tag)
        compose.onNodeWithTag(tag).assertIsDisplayed().performTouchInput { click() }
        compose.waitForIdle()
    }

    private fun enterSplit() {
        TestSupport.sendBackKey()
        tap("web_enter_split")
        compose.waitForTag("split_main_window")
    }

    private fun choose(id: String) {
        val tag = "split_top_row_$id"
        compose.waitForTag(tag)
        compose.onNodeWithTag(tag).performScrollTo()
        tap(tag)
    }

    private fun assertPrimary(id: String) {
        compose.waitForTag("split_main_window")
        assertEquals(id, manager.primaryId)
        compose.onNodeWithTag("split_overlay_$id").assertDoesNotExist()
        ready(id)
    }

    private fun openPair() {
        launch()
        enterSplit()
        choose("b")
        assertPrimary("b")
        compose.waitForTag("split_overlay_a")
        assertEquals(0, manager.array.secondary("a")?.slot)
    }

    @Test
    fun backDialogEntersSplitWithMainAndThreeEmptySlots() {
        launch()
        assertFalse(manager.splitActive)
        enterSplit()
        assertTrue(manager.splitActive && manager.splitVisible)
        assertPrimary("a")
        repeat(3) { compose.onNodeWithTag("split_empty_slot_$it").assertIsDisplayed() }
        assertEquals(1, stub.requests.count { it.path == "/ui/a/" })
    }

    @Test
    fun emptySlotStoresMainAndShowsHome_occupiedSlotReturnsToMain() {
        launch()
        enterSplit()
        val first = checkNotNull(webViewFor("a"))
        tap("split_empty_slot_2")
        compose.onNodeWithTag("split_main_home").assertIsDisplayed()
        compose.onNodeWithTag("split_main_window").assertDoesNotExist()
        compose.waitForTag("profile_grid")
        compose.onNodeWithTag("profile_item_b").assertIsDisplayed()
        assertNull(manager.primaryId)
        assertEquals(2, manager.array.secondary("a")?.slot)
        tap("split_overlay_a")
        assertPrimary("a")
        compose.onNodeWithTag("split_empty_slot_2").assertIsDisplayed()
        assertSame(first, webViewFor("a"))
        tap("split_empty_slot_1")
        compose.waitForTag("profile_grid")
        compose.openProfile("b")
        assertPrimary("b")
        assertEquals(1, manager.array.secondary("a")?.slot)
    }

    @Test
    fun homePickerOnlyOffersDirectConnectionsAndPreservesHome() {
        launch("abv")
        enterSplit()
        tap("split_empty_slot_2")
        compose.waitForTag("split_main_home")
        tap("split_empty_slot_0")
        compose.waitForTag("split_picker_b")
        compose.onNodeWithTag("split_picker_v").assertDoesNotExist()
        tap("split_picker_b")
        compose.waitForTag("split_overlay_b")
        compose.onNodeWithTag("split_main_home").assertIsDisplayed()
        assertEquals(0, manager.array.secondary("b")?.slot)
        assertEquals(2, manager.array.secondary("a")?.slot)
        choose("b")
        assertPrimary("b")
        compose.onNodeWithTag("split_empty_slot_0").assertIsDisplayed()
        assertEquals(2, manager.array.secondary("a")?.slot)
    }

    @Test
    fun topListScrollsToUnopenedConnectionAndPromotesExistingWindow() {
        launch("abcdefghijklmnop")
        enterSplit()
        assertNull(webViewFor("p"))
        compose.onNodeWithTag("split_top_row_role_p", useUnmergedTree = true).assertDoesNotExist()
        choose("p")
        assertPrimary("p")
        compose.onNodeWithTag("split_top_row_role_p", useUnmergedTree = true).assertExists()
        assertEquals(0, manager.array.secondary("a")?.slot)
        choose("a")
        assertPrimary("a")
        assertEquals(0, manager.array.secondary("p")?.slot)
        assertEquals(2, TestSupport.allWebViews().size)
    }

    @Test
    fun homeMainExitReturnsToConnectionsAndRunningBarReentersHomeWithSlotKept() {
        launch()
        enterSplit()
        tap("split_empty_slot_2")
        compose.waitForTag("split_main_home")
        assertEquals(1, stub.requests.count { it.path == "/ui/a/" })
        tap("split_exit")
        compose.waitForTag("profile_grid")
        compose.onNodeWithText(AppStrings.get(R.string.workspace_split_running_bar, 1)).assertIsDisplayed()
        assertTrue(manager.splitActive)
        assertFalse(manager.splitVisible)
        assertNull(manager.primaryId)
        assertEquals(listOf("a"), manager.array.orderedIds)
        compose.onNodeWithTag("split_main_home").assertDoesNotExist()
        compose.onNodeWithText(AppStrings.get(R.string.workspace_split_running_bar, 1)).performClick()
        compose.waitForTag("split_main_home")
        compose.onNodeWithTag("split_overlay_a").assertIsDisplayed()
        assertEquals(2, manager.array.secondary("a")?.slot)
        assertEquals(1, stub.requests.count { it.path == "/ui/a/" })
    }

    @Test
    fun repeatedOverlaySwapsAndFullscreenKeepBothWebViewsAndDrafts() {
        fun mark(id: String): android.webkit.WebView {
            assertEquals("\"$id\"", jsOn(id, "document.getElementById('draft').value='draft-$id'; window.marker='$id'"))
            return checkNotNull(webViewFor(id))
        }
        launch()
        val first = mark("a")
        enterSplit()
        choose("b")
        assertPrimary("b")
        val originals = mapOf("a" to first, "b" to mark("b"))
        assertEquals(1, stub.requests.count { it.path == "/ui/a/" })
        assertEquals(1, stub.requests.count { it.path == "/ui/b/" })
        val requests = stub.requests.toList()
        fun assertPreserved() {
            originals.forEach { (id, web) ->
                assertSame(id, web, webViewFor(id))
                assertEquals("\"$id\"", jsOn(id, "window.marker"))
                assertEquals("\"draft-$id\"", jsOn(id, "document.getElementById('draft').value"))
                assertEquals("\"\"", jsOn(id, "document.title"))
            }
            assertEquals(requests, stub.requests.toList())
        }
        assertPreserved()
        repeat(6) { index ->
            val target = if (index % 2 == 0) "a" else "b"
            val previous = manager.primaryId
            tap("split_overlay_$target")
            assertPrimary(target)
            compose.onNodeWithTag("split_overlay_$previous").assertIsDisplayed()
            assertPreserved()
        }
        tap("split_exit")
        compose.waitForTag("workspace_fullscreen_window")
        assertFalse(manager.splitVisible)
        assertPreserved()
        enterSplit()
        assertPrimary("b")
        tap("split_overlay_a")
        assertPrimary("a")
        assertPreserved()
    }

    @Test
    fun memoryWarningPausesOnlySecondaryAndPromotionResumesSameWebView() {
        openPair()
        val a = checkNotNull(webViewFor("a"))
        val b = checkNotNull(webViewFor("b"))
        val paused = java.util.concurrent.CopyOnWriteArrayList<android.webkit.WebView>()
        val resumed = java.util.concurrent.CopyOnWriteArrayList<android.webkit.WebView>()
        com.bbbond.dshapp.ui.WebViewHostTestHooks.memoryPauseObserver = { view, pause ->
            (if (pause) paused else resumed).add(view)
        }
        try {
            val workspace = manager
            onMain { workspace.onLowMemory() }
            compose.waitForTag("split_paused_a")
            waitForCondition { a in paused }
            assertFalse(b in paused)
            compose.onNodeWithTag("split_paused_b").assertDoesNotExist()
            tap("split_overlay_a")
            assertPrimary("a")
            waitForCondition { a in resumed && b in paused }
            assertSame(a, webViewFor("a"))
            assertSame(b, webViewFor("b"))
            compose.onNodeWithTag("split_paused_a").assertDoesNotExist()
            assertEquals(1, stub.requests.count { it.path == "/ui/a/" })
        } finally {
            com.bbbond.dshapp.ui.WebViewHostTestHooks.memoryPauseObserver = null
        }
    }

    @Test
    fun inactiveSecondaryRejectsPermissionAndFileChooser() {
        openPair()
        val web = checkNotNull(webViewFor("a"))
        val permission = object : PermissionRequest() {
            var denied = false
            override fun getOrigin(): Uri = Uri.parse(stub.origin)
            override fun getResources() = arrayOf(RESOURCE_VIDEO_CAPTURE)
            override fun grant(resources: Array<out String>) = error("Inactive WebView granted camera")
            override fun deny() { denied = true }
        }
        val params = object : WebChromeClient.FileChooserParams() {
            override fun getMode() = MODE_OPEN
            override fun getAcceptTypes() = arrayOf("image/*")
            override fun isCaptureEnabled() = false
            override fun getTitle(): CharSequence? = null
            override fun getFilenameHint(): String? = null
            override fun createIntent() = Intent(Intent.ACTION_OPEN_DOCUMENT)
        }
        val results = mutableListOf<Array<Uri>?>()
        onMain {
            assertFalse(web.isFocusable)
            assertFalse(web.isFocusableInTouchMode)
            val client = checkNotNull(web.webChromeClient)
            client.onPermissionRequest(permission)
            assertTrue(client.onShowFileChooser(web, { results.add(it) }, params))
        }
        assertTrue(permission.denied)
        assertNull(results.single())
        compose.waitForText(AppStrings.get(R.string.workspace_split_switch_to_main_first))
        assertFalse(TestSupport.documentsUiVisible(1000))
        assertPrimary("b")
    }

    @Test
    fun capacityReplacementEvictsOldestSecondary() {
        launch("abcde")
        enterSplit()
        for (id in listOf("b", "c", "d", "e")) {
            choose(id)
            assertPrimary(id)
        }
        assertEquals(setOf("b", "c", "d", "e"), manager.array.orderedIds.toSet())
        assertNull(webViewFor("a"))
        compose.waitForText(AppStrings.get(R.string.workspace_split_replaced_oldest, "a"))
    }

    @Test
    fun runningBarReturnsToSplitAndKeepsArrayAlive() {
        openPair()
        val requests = stub.requests.toList()
        tap("split_exit")
        compose.waitForTag("workspace_fullscreen_window")
        assertFalse(manager.splitVisible)
        assertTrue(manager.splitActive)
        backToList()
        compose.onNodeWithText(AppStrings.get(R.string.workspace_split_running_bar, 2)).assertIsDisplayed()
        tap("split_running_bar")
        assertPrimary("b")
        compose.waitForTag("split_overlay_a")
        assertEquals(listOf("b", "a"), manager.array.orderedIds)
        assertEquals(requests, stub.requests.toList())
    }

    @Test
    fun splitLayoutGeometryMatchesSpecifiedRatios() {
        launch()
        enterSplit()
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        val main = bounds("split_main_window")
        val slot = bounds("split_empty_slot_0")
        val strip = bounds("split_running_list")
        val host = bounds("workspace_host")
        assertEquals(3f, main.width / slot.width, 0.1f)
        assertEquals(host.height * 0.25f, main.top - host.top, 1f)
        assertEquals(main.top, slot.top, 1f)
        assertEquals(main.bottom, bounds("split_empty_slot_2").bottom, 1f)
        assertTrue(strip.bottom <= main.top && slot.right < main.left)
    }

    @Test
    fun menuAndTopListRejectVpnConnection() {
        launch("av")
        backToList()
        addFromMenu("v")
        val message = AppStrings.get(R.string.workspace_split_direct_only)
        compose.waitForText(message)
        assertFalse(manager.splitActive)
        assertTrue(manager.array.orderedIds.isEmpty())
        addFromMenu("a")
        assertPrimary("a")
        choose("v")
        compose.waitForText(message)
        assertEquals(listOf("a"), manager.array.orderedIds)
        assertNull(webViewFor("v"))
    }

    @Test
    fun deletingConnectionRemovesItFromRunningArray() {
        openPair()
        var removed = false
        onMain { removed = TestSupport.repo().remove("a") }
        assertTrue("已打开的连接应能删除", removed)
        compose.waitForIdle()
        waitForCondition(debug = { "profiles=${TestSupport.repo().profiles.map { it.id }} array=${manager.array} full=${manager.fullscreenId} visible=${manager.splitVisible}" }) {
            manager.array.orderedIds == listOf("b")
        }
        compose.waitForTag("split_empty_slot_0")
        compose.onNodeWithTag("split_top_row_a").assertDoesNotExist()
        assertPrimary("b")
    }

    @Test
    fun openAnotherConnectionWhileSplitRunningJoinsAndPromotesIt() {
        launch()
        enterSplit()
        tap("split_exit")
        compose.waitForTag("workspace_fullscreen_window")
        backToList()
        compose.openProfile("b")
        compose.waitForTag("workspace_fullscreen_window")
        assertEquals("b", manager.primaryId)
        assertEquals(listOf("b", "a"), manager.array.orderedIds)
        assertFalse(manager.splitVisible)
        ready("a")
        backToList()
        tap("split_running_bar")
        assertPrimary("b")
        compose.waitForTag("split_overlay_a")
    }

    @Test
    fun legacyMenuStillOpensWorkspace() {
        launch()
        backToList()
        compose.openMenu("a")
        compose.onNodeWithTag("menu_open").performClick()
        compose.waitForTag("web_content")
        ready("a")
    }
}
