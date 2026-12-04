package com.bbbond.dshapp.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemeColorTest {

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun parsesHexForms() {
        assertEquals(argb(0xFF, 0xFF, 0xFF, 0xFF), ThemeColor.parse("#fff"))
        assertEquals(argb(0xFF, 0x11, 0x22, 0x33), ThemeColor.parse("#112233"))
        assertEquals(argb(0x80, 0x11, 0x22, 0x33), ThemeColor.parse("#11223380"))
        assertEquals(argb(0xFF, 0x11, 0x22, 0x33), ThemeColor.parse("  #112233  "))
        assertEquals(argb(0xFF, 0xAA, 0xBB, 0xCC), ThemeColor.parse("#AABBCC"))
    }

    @Test
    fun parsesRgbForms() {
        assertEquals(argb(0xFF, 255, 0, 0), ThemeColor.parse("rgb(255, 0, 0)"))
        assertEquals(argb(0x80, 0, 0, 0), ThemeColor.parse("rgba(0, 0, 0, 0.5)"))
        assertEquals(argb(0xFF, 255, 255, 255), ThemeColor.parse("rgb(100%, 100%, 100%)"))
    }

    @Test
    fun rejectsUnsupportedValues() {
        assertNull(ThemeColor.parse(null))
        assertNull(ThemeColor.parse(""))
        assertNull(ThemeColor.parse("   "))
        assertNull(ThemeColor.parse("red"))
        assertNull(ThemeColor.parse("#12"))
        assertNull(ThemeColor.parse("#gggggg"))
        assertNull(ThemeColor.parse("rgb(1, 2)"))
        assertNull(ThemeColor.parse("hsl(0, 0%, 0%)"))
    }

    @Test
    fun rejectsOutOfRangeComponents() {
        // 超出 0–255 的通道按上限截断，而不是返回异常颜色。
        assertEquals(argb(0xFF, 255, 255, 255), ThemeColor.parse("rgb(300, 300, 300)"))
    }

    @Test
    fun scriptMentionsMetaTagAndBridge() {
        val script = ThemeColorBridge.SCRIPT
        assert(script.contains("meta[name=\"theme-color\"]"))
        assert(script.contains("window." + ThemeColorBridge.BRIDGE_NAME))
        assert(script.contains("MutationObserver"))
    }
}
