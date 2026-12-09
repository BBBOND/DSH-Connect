package com.bbbond.dshapp

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.LocaleManagerCompat
import androidx.core.os.LocaleListCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.localization.AppLanguage
import com.bbbond.dshapp.localization.AppStrings
import com.bbbond.dshapp.store.ProfileRepository
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalizationInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private lateinit var previousLocales: LocaleListCompat

    @Before fun setUp() {
        previousLocales = LocaleManagerCompat.getApplicationLocales(TestSupport.target)
        TestSupport.resetVault()
        TestSupport.seed(TestSupport.profile("locale-fixture", "Example 工作台", "https://example.com/"))
    }

    @After fun tearDown() {
        scenario?.close()
        TestSupport.resetVault()
        TestSupport.setTestLanguage(previousLocales.toLanguageTags())
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        assertTrue(TestSupport.device().takeScreenshot(File(TestSupport.target.cacheDir, "localization-$name.png")))
    }

    @Test fun pickerChangesLanguagePersistsAcrossRelaunchAndKeepsConnections() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("连接")
        compose.onNodeWithContentDescription("设置").performClick()
        compose.onNodeWithTag("language_english").performClick()
        compose.waitForText("Language")
        compose.waitForText("Appearance")
        capture("settings-en")
        assertEquals("Connections", AppStrings.get(R.string.connections_title))
        assertEquals("en", AppCompatDelegate.getApplicationLocales()[0]?.language)

        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("Connections")
        compose.onNodeWithText("Example 工作台").assertExists()
        capture("home-en")
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onNodeWithTag("language_chinese").performClick()
        compose.waitForText("语言")
        compose.waitForText("外观")
        capture("settings-zh")
        assertEquals("连接", AppStrings.get(R.string.connections_title))
        assertEquals("Example 工作台", ProfileRepository.get(TestSupport.target).state.value.profiles.single().name)

        compose.onNodeWithTag("language_system").performClick()
        compose.waitForIdle()
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current())
    }
}
