package com.bbbond.dshapp.ui.smartisan

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartisanPaletteTest {

    @Test
    fun darkPaletteUsesDarkSurfaces() {
        val light = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.Blue)
        val dark = SmartisanPalettes.build(dark = true, accent = SmartisanAccent.Blue)
        assertNotEquals(light.page, dark.page)
        assertTrue(dark.page.luminance() < 0.2f)
        assertTrue(dark.textBody.luminance() > 0.7f)
        assertTrue(light.page.luminance() > 0.8f)
    }

    @Test
    fun accentReplacesPrimaryGradient() {
        val blue = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.Blue)
        val red = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.Red)
        assertNotEquals(blue.blueTop, red.blueTop)
        assertNotEquals(blue.listPressed, red.listPressed)
        assertNotEquals(blue.blueText, red.blueText)
        assertTrue(blue.textBody == red.textBody)
    }

    @Test
    fun systemAccentFallsBackToBlueWithoutDynamicColor() {
        val fallback = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.System, systemPrimary = null)
        val blue = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.Blue)
        assertTrue(fallback.blueBottom == blue.blueBottom)
        assertTrue(fallback.blueTop == blue.blueTop)
    }

    @Test
    fun systemAccentFollowsProvidedDynamicPrimary() {
        val green = androidx.compose.ui.graphics.Color(0xFF3F8F5F)
        val derived = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.System, systemPrimary = green)
        val blue = SmartisanPalettes.build(dark = false, accent = SmartisanAccent.Blue)
        assertTrue(derived.blueBottom == green)
        assertNotEquals(derived.blueTop, blue.blueTop)
        assertNotEquals(derived.blueText, blue.blueText)
        // 灰阶和强调色无关。
        assertTrue(derived.textBody == blue.textBody)
    }

    @Test
    fun systemAccentKeepsDerivedGradientDistinct() {
        val values = deriveSystemAccentForTest(androidx.compose.ui.graphics.Color(0xFF3F8F5F), dark = false)
        assertTrue(values.toSet().size >= 3)
    }

    @Test
    fun accentStorageRoundTrips() {
        SmartisanAccent.entries.forEach { accent ->
            assertTrue(SmartisanAccent.fromStorage(accent.storage) == accent)
        }
        assertTrue(SmartisanAccent.fromStorage(null) == SmartisanAccent.Blue)
        assertTrue(SmartisanAccent.fromStorage("unknown") == SmartisanAccent.Blue)
    }
}
