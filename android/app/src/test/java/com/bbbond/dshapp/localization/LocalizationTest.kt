package com.bbbond.dshapp.localization

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.bbbond.dshapp.R
import com.bbbond.dshapp.ui.LauncherIconStyle
import com.bbbond.dshapp.ui.smartisan.SmartisanAccent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config
import java.util.Locale

@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35])
class LocalizationTest {
    @Test fun nativeResourcesSupportBothLanguagesAndPreserveArguments() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        for ((tag, expected) in listOf("en" to "Connections", "zh-Hans" to "连接")) {
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val context = app.createConfigurationContext(config)
            assertEquals(expected, context.getString(R.string.connections_title))
            val title = context.getString(R.string.bind_screen_update_s, "Example 工作台")
            assertFalse(title.contains("%1\$s"))
            org.junit.Assert.assertTrue(title.contains("Example 工作台"))
        }
    }

    @Test fun enumLabelsResolveFreshResourcesRatherThanCachingTranslations() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        for ((tag, expected) in listOf("en" to "Dark", "zh-Hans" to "深色", "en" to "Dark")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            })
            // An application context carries the same configuration under Robolectric.
            val original = Configuration(app.resources.configuration)
            @Suppress("DEPRECATION")
            app.resources.updateConfiguration(context.resources.configuration, app.resources.displayMetrics)
            try {
                assertEquals(expected, LauncherIconStyle.dark.label)
                assertEquals(if (tag == "en") "Blue" else "锤子蓝", SmartisanAccent.Blue.label)
            } finally {
                @Suppress("DEPRECATION")
                app.resources.updateConfiguration(original, app.resources.displayMetrics)
            }
        }
    }
}
