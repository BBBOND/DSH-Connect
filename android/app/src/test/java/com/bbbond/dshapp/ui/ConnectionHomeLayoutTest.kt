package com.bbbond.dshapp.ui

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接主页布局决策的纯 JVM 契约：全部只吃 dp，不依赖设备型号、屏幕像素或 Compose 运行时。
 *
 * 覆盖：宽/高等阈值、无折痕双栏、纵向分离折痕（两侧各 12dp 安全边、间隙含折痕宽）、
 * 折痕放不下时收进较宽一侧（绝不跨折痕）、横向折痕保留双栏且详情避让较高侧、
 * 大字号最小宽、空间不足时安全降级、过期/非法折痕几何的安全降级，以及 px→dp 换算。
 */
class ConnectionHomeLayoutTest {

    // ---------- 模式判定 ----------

    @Test
    fun widthBelow600IsCompact() {
        val plan = resolveHomeLayout(widthDp = 599.9f, heightDp = 800f)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertEquals(0f, plan.sidebarWidthDp, 0.001f)
        assertEquals(0f, plan.detailWidthDp, 0.001f)
        assertEquals(0f, plan.columnGapDp, 0.001f)
        assertFalse(plan.isDualPane)
        // 无折痕时内容仍铺满整个窗口。
        assertEquals(0f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(0f, plan.contentBounds.topDp, 0.001f)
        assertEquals(599.9f, plan.contentBounds.rightDp, 0.001f)
        assertEquals(800f, plan.contentBounds.bottomDp, 0.001f)
    }

    @Test
    fun heightBelow480IsCompactEvenWhenWide() {
        val plan = resolveHomeLayout(widthDp = 1200f, heightDp = 479.9f)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertFalse(plan.isDualPane)
    }

    @Test
    fun exactThresholdIsNotCompact() {
        val plan = resolveHomeLayout(widthDp = 600f, heightDp = 480f)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
    }

    @Test
    fun wideWindowWithoutFoldUsesDualPaneAndFitsExactly() {
        val plan = resolveHomeLayout(widthDp = 900f, heightDp = 700f)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
        assertTrue(plan.sidebarWidthDp >= HomeLayoutSpec.MIN_SIDEBAR_WIDTH_DP)
        assertTrue(plan.detailWidthDp >= HomeLayoutSpec.MIN_DETAIL_WIDTH_DP)
        assertEquals(
            900f,
            plan.sidebarWidthDp + plan.columnGapDp + plan.detailWidthDp + 2 * plan.horizontalPaddingDp,
            0.001f,
        )
    }

    @Test
    fun dualPaneSidebarIsClampedBetweenMinimumAndMaximum() {
        val narrow = resolveHomeLayout(widthDp = 620f, heightDp = 700f)
        val wide = resolveHomeLayout(widthDp = 2000f, heightDp = 900f)
        assertTrue(narrow.sidebarWidthDp >= HomeLayoutSpec.MIN_SIDEBAR_WIDTH_DP)
        assertTrue(wide.sidebarWidthDp <= HomeLayoutSpec.MAX_SIDEBAR_WIDTH_DP)
        assertTrue(wide.detailWidthDp >= HomeLayoutSpec.MIN_DETAIL_WIDTH_DP)
    }

    // ---------- 纵向分离折痕 ----------

    @Test
    fun verticalFoldUsesEqualPanesAndKeepsTwelveDpClearance() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 396f,
            hingeEndDp = 404f,
            windowWidthDp = 800f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 800f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.FoldDualPane, plan.mode)
        assertEquals(368f, plan.sidebarWidthDp, 0.001f)
        assertEquals(plan.sidebarWidthDp, plan.detailWidthDp, 0.001f)
        assertEquals(8f + 24f, plan.columnGapDp, 0.001f)
        assertEquals(
            800f,
            plan.sidebarWidthDp + plan.columnGapDp + plan.detailWidthDp + 2 * plan.horizontalPaddingDp,
            0.001f,
        )
        val sidebarRight = plan.horizontalPaddingDp + plan.sidebarWidthDp
        assertEquals(396f - 12f, sidebarRight, 0.001f)
        val detailLeft = plan.horizontalPaddingDp + plan.sidebarWidthDp + plan.columnGapDp
        assertEquals(404f + 12f, detailLeft, 0.001f)
    }

    @Test
    fun verticalFoldEqualPanesStillSplitWhenMinimumWidthFits() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 346f,
            hingeEndDp = 354f,
            windowWidthDp = 700f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 700f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.FoldDualPane, plan.mode)
        assertEquals(318f, plan.sidebarWidthDp, 0.001f)
        assertEquals(318f, plan.detailWidthDp, 0.001f)
        assertTrue(plan.sidebarWidthDp >= HomeLayoutSpec.MIN_SIDEBAR_WIDTH_DP)
        assertTrue(plan.detailWidthDp >= HomeLayoutSpec.MIN_DETAIL_WIDTH_DP)
    }

    @Test
    fun verticalFoldTooNarrowForSidebarFallsBackToWiderSide() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 217.9f,
            hingeEndDp = 225.9f,
            windowWidthDp = 600f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 600f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertFalse(plan.isDualPane)
        assertEquals(0f, plan.sidebarWidthDp, 0.001f)
        assertEquals(225.9f + 12f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(600f, plan.contentBounds.rightDp, 0.001f)
    }

    @Test
    fun verticalFoldDetailTooNarrowFallsBackToWiderSide() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 550f,
            hingeEndDp = 558f,
            windowWidthDp = 720f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 720f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertEquals(0f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(550f - 12f, plan.contentBounds.rightDp, 0.001f)
    }

    @Test
    fun verticalFoldBelowWidthThresholdStillMustNotCrossFold() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 260f,
            hingeEndDp = 268f,
            windowWidthDp = 540f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 540f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertEquals(268f + 12f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(540f, plan.contentBounds.rightDp, 0.001f)
    }

    // ---------- 横向分离折痕 ----------

    @Test
    fun horizontalFoldKeepsDualPaneAndDetailAvoidsLowerSide() {
        val fold = HomeFoldSpan(
            vertical = false,
            hingeStartDp = 260f,
            hingeEndDp = 272f,
            windowWidthDp = 900f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 900f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
        assertTrue(plan.isDualPane)
        // 列表与 Scaffold 仍铺满窗口，不因横向折痕缩成单栏。
        assertEquals(0f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(900f, plan.contentBounds.rightDp, 0.001f)
        assertEquals(0f, plan.contentBounds.topDp, 0.001f)
        assertEquals(700f, plan.contentBounds.bottomDp, 0.001f)
        // 下侧更高：详情内容从折痕下方 12dp 开始，上下避让只作用于详情栏。
        assertEquals(272f + 12f, plan.detailTopInsetDp, 0.001f)
        assertEquals(0f, plan.detailBottomInsetDp, 0.001f)
    }

    @Test
    fun horizontalFoldDetailUsesTopSideWhenTaller() {
        val fold = HomeFoldSpan(
            vertical = false,
            hingeStartDp = 600f,
            hingeEndDp = 612f,
            windowWidthDp = 900f,
            windowHeightDp = 800f,
        )
        val plan = resolveHomeLayout(widthDp = 900f, heightDp = 800f, fold = fold)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
        assertEquals(0f, plan.contentBounds.topDp, 0.001f)
        assertEquals(800f, plan.contentBounds.bottomDp, 0.001f)
        assertEquals(0f, plan.detailTopInsetDp, 0.001f)
        assertEquals(800f - (600f - 12f), plan.detailBottomInsetDp, 0.001f)
    }

    @Test
    fun horizontalFoldTooNarrowFallsBackToCompactOnTallerSide() {
        val fold = HomeFoldSpan(
            vertical = false,
            hingeStartDp = 260f,
            hingeEndDp = 272f,
            windowWidthDp = 560f,
            windowHeightDp = 700f,
        )
        val plan = resolveHomeLayout(widthDp = 560f, heightDp = 700f, fold = fold)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertFalse(plan.isDualPane)
        assertEquals(272f + 12f, plan.contentBounds.topDp, 0.001f)
        assertEquals(700f, plan.contentBounds.bottomDp, 0.001f)
        assertEquals(0f, plan.detailTopInsetDp, 0.001f)
        assertEquals(0f, plan.detailBottomInsetDp, 0.001f)
    }

    @Test
    fun horizontalFoldWithoutEnoughDetailWidthAtLargeFontFallsBackSafely() {
        val fold = HomeFoldSpan(
            vertical = false,
            hingeStartDp = 200f,
            hingeEndDp = 212f,
            windowWidthDp = 620f,
            windowHeightDp = 700f,
        )
        // 默认字号放得下两栏；大字号需要 230/360dp，620dp 不足，必须收进折痕一侧。
        assertEquals(HomeLayoutMode.DualPane, resolveHomeLayout(620f, 700f, fold).mode)
        val plan = resolveHomeLayout(620f, 700f, fold, fontScale = 1.3f)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertEquals(212f + 12f, plan.contentBounds.topDp, 0.001f)
        assertEquals(700f, plan.contentBounds.bottomDp, 0.001f)
    }

    // ---------- 大字号最小宽 ----------

    @Test
    fun largeFontScaleRaisesMinimumPaneWidths() {
        val plan = resolveHomeLayout(widthDp = 720f, heightDp = 800f, fontScale = 1.3f)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
        assertTrue(plan.sidebarWidthDp >= HomeLayoutSpec.ACCESSIBILITY_MIN_SIDEBAR_WIDTH_DP)
        assertTrue(plan.detailWidthDp >= HomeLayoutSpec.ACCESSIBILITY_MIN_DETAIL_WIDTH_DP)
        // 默认字号仍沿用原来的 190dp 下限。
        val normal = resolveHomeLayout(widthDp = 620f, heightDp = 800f)
        assertTrue(normal.sidebarWidthDp < HomeLayoutSpec.ACCESSIBILITY_MIN_SIDEBAR_WIDTH_DP)
    }

    @Test
    fun verticalFoldUsesAccessibilityMinimumsAtLargeFontScale() {
        val fold = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 376f,
            hingeEndDp = 384f,
            windowWidthDp = 760f,
            windowHeightDp = 800f,
        )
        // 默认字号可等宽分栏；大字号要求两栏各 360dp，760dp 不足，安全收进较宽一侧。
        assertEquals(HomeLayoutMode.FoldDualPane, resolveHomeLayout(760f, 800f, fold).mode)
        val plan = resolveHomeLayout(760f, 800f, fold, fontScale = 1.3f)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        // 折痕居中时两侧等宽；largerSideBounds 取左侧并保留 12dp 安全边。
        assertEquals(0f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(376f - 12f, plan.contentBounds.rightDp, 0.001f)
    }

    // ---------- 过期/非法折痕的安全降级 ----------

    @Test
    fun staleFoldWindowSizeIsIgnored() {
        val stale = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 300f,
            hingeEndDp = 308f,
            windowWidthDp = 1200f,
            windowHeightDp = 800f,
        )
        val plan = resolveHomeLayout(widthDp = 900f, heightDp = 700f, fold = stale)
        assertEquals(HomeLayoutMode.DualPane, plan.mode)
        assertEquals(0f, plan.contentBounds.leftDp, 0.001f)
        assertEquals(900f, plan.contentBounds.rightDp, 0.001f)
    }

    @Test
    fun invalidHingeSpanIsIgnored() {
        val outside = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 900f,
            hingeEndDp = 908f,
            windowWidthDp = 900f,
            windowHeightDp = 700f,
        )
        assertEquals(HomeLayoutMode.DualPane, resolveHomeLayout(widthDp = 900f, heightDp = 700f, fold = outside).mode)

        val inverted = HomeFoldSpan(
            vertical = true,
            hingeStartDp = 400f,
            hingeEndDp = 400f,
            windowWidthDp = 900f,
            windowHeightDp = 700f,
        )
        assertEquals(HomeLayoutMode.DualPane, resolveHomeLayout(widthDp = 900f, heightDp = 700f, fold = inverted).mode)
    }

    @Test
    fun zeroGeometryReturnsZeroSizeCompactPlan() {
        val plan = resolveHomeLayout(widthDp = 0f, heightDp = 0f)
        assertEquals(HomeLayoutMode.Compact, plan.mode)
        assertEquals(0f, plan.contentBounds.widthDp, 0.001f)
        assertEquals(0f, plan.contentBounds.heightDp, 0.001f)
    }

    // ---------- px → dp 换算 ----------

    @Test
    fun foldPixelsConvertToDpUsingDensity() {
        val fold = FoldInfo(
            vertical = true,
            hingeStartPx = 600,
            hingeEndPx = 620,
            windowWidthPx = 1600,
            windowHeightPx = 1200,
        )
        val span = fold.toHomeFoldSpan(Density(2f))
        assertTrue(span.vertical)
        assertEquals(300f, span.hingeStartDp, 0.001f)
        assertEquals(310f, span.hingeEndDp, 0.001f)
        assertEquals(800f, span.windowWidthDp, 0.001f)
        assertEquals(600f, span.windowHeightDp, 0.001f)
    }
}
