package com.bbbond.dshapp.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分屏网格的纯 JVM 契约：忽略安全区与间距时严格满足 25/75 比例；
 * 落地时减去安全区与 6dp 间距、窗口不重叠、页面保持原始视口等比缩放。
 */
class SplitLayoutTest {

    private val eps = 0.01f

    @Test
    fun phonePortraitBaseline_matchesSpecifiedAlgebra() {
        val plan = resolveSplitLayout(width = 390f, height = 844f)
        // 顶部留白 25%。
        assertEquals(0f, plan.topStrip.left, eps)
        assertEquals(0f, plan.topStrip.top, eps)
        assertEquals(390f, plan.topStrip.width, eps)
        assertEquals(211f, plan.topStrip.height, eps)

        // 主窗：右侧 75% 宽、75% 高。
        assertEquals(97.5f, plan.main.left, eps)
        assertEquals(211f, plan.main.top, eps)
        assertEquals(292.5f, plan.main.width, eps)
        assertEquals(633f, plan.main.height, eps)
        assertEquals(390f, plan.main.right, eps)
        assertEquals(844f, plan.main.bottom, eps)

        // 三个小窗：左侧 25% 宽、每个 25% 高，自上而下。
        assertEquals(3, plan.slots.size)
        plan.slots.forEachIndexed { index, slot ->
            assertEquals(0f, slot.left, eps)
            assertEquals(211f + index * 211f, slot.top, eps)
            assertEquals(97.5f, slot.width, eps)
            assertEquals(211f, slot.height, eps)
        }
        // 主窗与三个小窗高度之和自洽。
        assertEquals(plan.main.height, plan.slots.sumOf { it.height.toDouble() }.toFloat(), eps)
        // 左右两列宽度恰好铺满屏宽。
        assertEquals(390f, plan.slots[0].width + plan.main.width, eps)
        // 顶部留白 + 主窗高度 = 屏高。
        assertEquals(844f, plan.topStrip.height + plan.main.height, eps)
        assertEquals(390, plan.viewportWidth)
        assertEquals(844, plan.viewportHeight)
    }

    @Test
    fun safeAreaAndSixDpGapsShrinkWindowsWithoutOverlap() {
        val width = 390f
        val height = 844f
        val insetLeft = 24f
        val insetTop = 10f
        val insetRight = 8f
        val insetBottom = 16f
        val gap = 6f
        val plan = resolveSplitLayout(width, height, insetLeft, insetTop, insetRight, insetBottom, gap)

        // 全部落在安全区以内。
        val all = listOf(plan.topStrip, plan.main) + plan.slots
        all.forEach { rect ->
            assertTrue("left ${rect.left} >= ${insetLeft}", rect.left >= insetLeft)
            assertTrue("top ${rect.top} >= ${insetTop}", rect.top >= insetTop)
            assertTrue("right ${rect.right} <= ${width - insetRight}", rect.right <= width - insetRight + eps)
            assertTrue("bottom ${rect.bottom} <= ${height - insetBottom}", rect.bottom <= height - insetBottom + eps)
            assertTrue("non-empty rect $rect", rect.width > 0f && rect.height > 0f)
        }

        // 顶部留白仍以 25% 分带为界，与下方窗口之间留 6dp。
        assertEquals(211f - gap, plan.topStrip.bottom, eps)
        assertEquals(211f, plan.slots[0].top, eps)
        assertEquals(gap, plan.slots[0].top - plan.topStrip.bottom, eps)

        // 左列与主窗之间、以及三个小窗之间都恰好是 6dp。
        assertEquals(gap, plan.main.left - plan.slots[0].right, eps)
        for (index in 0 until 2) {
            assertEquals(gap, plan.slots[index + 1].top - plan.slots[index].bottom, eps)
        }
        // 左列三窗 + 主窗共享同一上下边界。
        assertEquals(plan.slots.first().top, plan.main.top, eps)
        assertEquals(plan.slots.last().bottom, plan.main.bottom, eps)
        assertEquals(plan.slots.first().left, plan.slots.last().left, eps)
        assertEquals(plan.slots.first().width, plan.slots.last().width, eps)
        assertEquals(plan.slots.first().height, plan.slots.last().height, eps)

        // 1:3 列宽在减去间距后仍保持。
        assertEquals(plan.slots[0].width * 3f, plan.main.width, eps)
        // 高度分配：三个小窗 + 两条间距 = 主窗高度。
        assertEquals(plan.main.height, plan.slots.sumOf { it.height.toDouble() }.toFloat() + gap * 2f, eps)

        // 原视口不含安全区/间距（全屏画布），容器只做等比缩放。
        assertEquals(390, plan.viewportWidth)
        assertEquals(844, plan.viewportHeight)
    }

    @Test
    fun everyWindowScalesOriginalViewportUniformlyWithoutDistortion() {
        val plan = resolveSplitLayout(390f, 844f, 24f, 10f, 8f, 16f, 6f)
        val vw = plan.viewportWidth
        val vh = plan.viewportHeight
        val windows = listOf("main" to plan.main) + plan.slots.mapIndexed { index, rect -> "slot$index" to rect }
        windows.forEach { (name, rect) ->
            val scale = viewportScale(rect.width, rect.height, vw, vh)
            val scaledWidth = vw * scale
            val scaledHeight = vh * scale
            assertTrue("$name 不应超出窗口宽度", scaledWidth <= rect.width + eps)
            assertTrue("$name 不应超出窗口高度", scaledHeight <= rect.height + eps)
            // 至少一个维度贴满槽位（等比 contain）。
            assertTrue(
                "$name 应贴满一个方向: ${scaledWidth}x${scaledHeight} in ${rect.width}x${rect.height}",
                kotlin.math.abs(scaledWidth - rect.width) <= 0.05f || kotlin.math.abs(scaledHeight - rect.height) <= 0.05f,
            )
            // 等比缩放后宽高比与原始视口一致，不拉伸变形。
            assertEquals(vw.toFloat() / vh.toFloat(), scaledWidth / scaledHeight, 0.001f)
        }
        // 基线（无间距）主窗 0.75、小窗 0.25。
        assertEquals(0.75f, viewportScale(292.5f, 633f, 390, 844), 0.0001f)
        assertEquals(0.25f, viewportScale(97.5f, 211f, 390, 844), 0.0001f)
    }

    @Test
    fun tinyWindowAndLargeInsetsNeverProduceNegativeGeometry() {
        val plan = resolveSplitLayout(
            width = 120f,
            height = 160f,
            insetLeft = 80f,
            insetTop = 70f,
            insetRight = 80f,
            insetBottom = 70f,
            gap = 24f,
        )
        (listOf(plan.topStrip, plan.main) + plan.slots).forEach { rect ->
            assertTrue(rect.width >= 0f)
            assertTrue(rect.height >= 0f)
            assertTrue(rect.left.isFinite() && rect.top.isFinite() && rect.right.isFinite() && rect.bottom.isFinite())
        }
    }

    @Test
    fun viewportScalePicksSmallerOfWidthAndHeightRatios() {
        assertEquals(0.5f, viewportScale(195f, 1000f, 390, 844), 0.0001f)
        assertEquals(0.25f, viewportScale(1000f, 211f, 390, 844), 0.0001f)
        assertEquals(0f, viewportScale(0f, 0f, 390, 844), 0.0001f)
        assertEquals(1f, viewportScale(390f, 844f, 390, 844), 0.0001f)
    }
}
