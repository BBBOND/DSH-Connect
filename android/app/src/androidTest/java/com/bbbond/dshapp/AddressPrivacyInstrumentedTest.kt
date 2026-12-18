package com.bbbond.dshapp

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.ui.UiPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AddressPrivacyInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun legacyHostIsAbsentFromSemanticsAfterBackgroundOrNavigation() {
        TestSupport.resetVault()
        val host = "legacy.invalid"
        TestSupport.seed(TestSupport.profile("legacy", host, "https://$host/"))
        runBlocking { UiPreferences.setHideConnectionAddresses(TestSupport.target, true) }
        lateinit var hiddenLabel: String
        fun masked() {
            compose.waitForTag("toggle_connection_addresses")
            compose.waitForTag("profile_item_legacy")
            compose.waitForText("DSH LEGACY")
            compose.waitForIdle()
            compose.onAllNodesWithText(host, substring = true, useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(host, substring = true, useUnmergedTree = true).assertCountEquals(0)
            compose.onAllNodesWithContentDescription(hiddenLabel, useUnmergedTree = true).assertCountEquals(1)
        }
        fun reveal() {
            compose.onNodeWithTag("toggle_connection_addresses").performClick()
            compose.waitForText("https://$host/")
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { hiddenLabel = it.getString(R.string.profile_list_screen_connection_address_hidden) }
                masked()
                reveal()
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                masked()
                reveal()
                compose.onNodeWithTag("add_connection_toolbar").performClick()
                compose.waitForTag("bind_save")
                TestSupport.sendBackKey()
                masked()
                scenario.recreate()
                masked()
            }
        } finally {
            runBlocking { UiPreferences.setHideConnectionAddresses(TestSupport.target, false) }
            TestSupport.resetVault()
        }
    }
}
