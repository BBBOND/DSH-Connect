package com.bbbond.dshapp.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Density
import kotlin.math.abs

/**
 * 连接主页（Connections Home）的布局形态。
 *
 * - [Compact]：窄窗/短窗，沿用现有卡片网格；若存在真实可分隔折痕，内容只落在折痕一侧。
 * - [DualPane]：没有折痕的宽窗，左侧连接列表 + 右侧详情。
 * - [FoldDualPane]：分离式纵向折痕，左右两个物理区各成一栏。
 *
 * 分离式横向折痕在宽度足够时使用 [DualPane]（列表全高），
 * 只让详情内容避开折痕较大一侧，见 [HomeLayoutPlan.detailTopInsetDp]。
 */
enum class HomeLayoutMode { Compact, DualPane, FoldDualPane }

/**
 * 折痕几何，全部使用 dp。系统 [FoldInfo] 以 px 记录，必须在 Composable 层
 * 通过 LocalDensity 转换后再传入，保证本文件里的决策是纯数值计算。
 */
@Immutable
data class HomeFoldSpan(
    val vertical: Boolean,
    val hingeStartDp: Float,
    val hingeEndDp: Float,
    val windowWidthDp: Float,
    val windowHeightDp: Float,
)

/** 内容可用的矩形区域（dp，窗口坐标；右/下为开区间）。 */
@Immutable
data class HomeContentBounds(
    val leftDp: Float,
    val topDp: Float,
    val rightDp: Float,
    val bottomDp: Float,
) {
    val widthDp: Float get() = (rightDp - leftDp).coerceAtLeast(0f)
    val heightDp: Float get() = (bottomDp - topDp).coerceAtLeast(0f)

    companion object {
        fun full(widthDp: Float, heightDp: Float) = HomeContentBounds(
            leftDp = 0f,
            topDp = 0f,
            rightDp = widthDp.coerceAtLeast(0f),
            bottomDp = heightDp.coerceAtLeast(0f),
        )
    }
}

/**
 * 布局决策的输出：模式 + 两栏宽度 + 间隙 + 水平内边距 + 可用内容区。
 *
 * [detailTopInsetDp] / [detailBottomInsetDp] 只对详情栏生效（横向折痕避让），
 * 侧栏与 Scaffold 仍使用完整的 [contentBounds]，因此列表保持全高。
 */
@Immutable
data class HomeLayoutPlan(
    val mode: HomeLayoutMode,
    val windowWidthDp: Float,
    val windowHeightDp: Float,
    val sidebarWidthDp: Float = 0f,
    val detailWidthDp: Float = 0f,
    val columnGapDp: Float = 0f,
    val horizontalPaddingDp: Float = HomeLayoutSpec.HORIZONTAL_PADDING_DP,
    val contentBounds: HomeContentBounds = HomeContentBounds.full(windowWidthDp, windowHeightDp),
    val detailTopInsetDp: Float = 0f,
    val detailBottomInsetDp: Float = 0f,
) {
    val isDualPane: Boolean get() = mode != HomeLayoutMode.Compact
}

/**
 * 布局常量。全部是 dp 逻辑值，不依赖设备型号、屏幕名或物理像素。
 *
 * 纵向折痕的计算方式（Android 半折叠按等宽分屏）：
 *   pane    = (窗口宽 - 左右内边距 * 2 - 折痕间隙) / 2
 *   gap     = 折痕宽 + 2 * 12dp
 * 两栏等宽；只有这个等宽布局仍能完整避开折痕带时才采用，否则收进较宽一侧。
 * 无折痕宽窗仍使用大屏的左侧列表 + 右侧详情比例。
 */
object HomeLayoutSpec {
    /** 宽度低于该值时不再尝试双栏。 */
    const val COMPACT_WIDTH_DP = 600f

    /** 高度低于该值时优先单列滚动（含横向折痕后的可用高度）。 */
    const val COMPACT_HEIGHT_DP = 480f

    /** 双栏侧栏最小宽度。 */
    const val MIN_SIDEBAR_WIDTH_DP = 190f

    /** 双栏详情区最小宽度。 */
    const val MIN_DETAIL_WIDTH_DP = 300f

    /** 折痕两侧各自保留的安全间距。 */
    const val FOLD_CLEARANCE_DP = 12f

    /** 无折痕双栏的列间距。 */
    const val COLUMN_GAP_DP = 16f

    /** 页面左右外边距（与现有卡片网格的 16dp 保持一致）。 */
    const val HORIZONTAL_PADDING_DP = 16f

    /** 无折痕时侧栏占窗口宽度的比例，并夹在 [MIN_SIDEBAR_WIDTH_DP]..[MAX_SIDEBAR_WIDTH_DP]。 */
    const val SIDEBAR_WIDTH_FRACTION = 0.32f

    /** 侧栏在超宽屏上的上限，避免详情区被挤得过小。 */
    const val MAX_SIDEBAR_WIDTH_DP = 320f

    /** 折痕几何与当前窗口尺寸的一致性容差（dp）。 */
    const val FOLD_WINDOW_TOLERANCE_DP = 1f

    /** 达到该字号缩放后，两栏采用无障碍最小宽（对齐 iOS 无障碍字号的 230/360dp）。 */
    const val ACCESSIBILITY_FONT_SCALE = 1.3f

    /** 大字号下的双栏侧栏最小宽度。 */
    const val ACCESSIBILITY_MIN_SIDEBAR_WIDTH_DP = 230f

    /** 大字号下的双栏详情最小宽度。 */
    const val ACCESSIBILITY_MIN_DETAIL_WIDTH_DP = 360f
}

/**
 * 连接主页布局决策：纯函数，输入全部是 dp，可脱离 Android 设备单元测试。
 *
 * 规则：
 * 1. 宽度 < 600dp 或高度 < 480dp → [HomeLayoutMode.Compact]；
 * 2. 分离式纵向折痕：按 Android 半折叠的等宽分屏处理，两栏各占一半可用宽度，
 *    并完整避开折痕带；折痕明显偏心或空间不足时只落在较宽一侧（不跨折痕）；
 * 3. 分离式横向折痕：宽度够两栏时保持左列表 + 右详情，列表仍全高，详情内容落在折痕较高一侧
 *    （上下各留 12dp 安全边，输出到 [HomeLayoutPlan.detailTopInsetDp] /
 *    [HomeLayoutPlan.detailBottomInsetDp]）；空间不足时退回单侧，绝不跨折痕；
 * 4. 无折痕宽窗：侧栏按比例并夹在最小/最大宽度之间，详情不足最小宽时退回单列；
 * 5. 折痕几何缺失、非法或与当前窗口尺寸不一致（旋转/缩放中的旧值）时忽略折痕，按纯几何决定。
 */
fun resolveHomeLayout(
    widthDp: Float,
    heightDp: Float,
    fold: HomeFoldSpan? = null,
    fontScale: Float = 1f,
): HomeLayoutPlan {
    val width = widthDp.coerceAtLeast(0f)
    val height = heightDp.coerceAtLeast(0f)
    val fullBounds = HomeContentBounds.full(width, height)
    val usableFold = fold?.takeIf { it.isUsableFor(width, height) }
    val minSidebar = if (fontScale >= HomeLayoutSpec.ACCESSIBILITY_FONT_SCALE) {
        HomeLayoutSpec.ACCESSIBILITY_MIN_SIDEBAR_WIDTH_DP
    } else {
        HomeLayoutSpec.MIN_SIDEBAR_WIDTH_DP
    }
    val minDetail = if (fontScale >= HomeLayoutSpec.ACCESSIBILITY_FONT_SCALE) {
        HomeLayoutSpec.ACCESSIBILITY_MIN_DETAIL_WIDTH_DP
    } else {
        HomeLayoutSpec.MIN_DETAIL_WIDTH_DP
    }

    if (width < HomeLayoutSpec.COMPACT_WIDTH_DP || height < HomeLayoutSpec.COMPACT_HEIGHT_DP) {
        val bounds = usableFold?.let { largerSideBounds(it, width, height) } ?: fullBounds
        return compactPlan(width, height, bounds)
    }

    if (usableFold != null) {
        if (usableFold.vertical) {
            val foldWidth = usableFold.hingeEndDp - usableFold.hingeStartDp
            val gap = foldWidth + 2 * HomeLayoutSpec.FOLD_CLEARANCE_DP
            val padding = HomeLayoutSpec.HORIZONTAL_PADDING_DP
            // Android 半折叠窗口两侧通常等宽：两栏平分可用宽度，不按折痕左右实际宽度做不同比例。
            val pane = (width - 2 * padding - gap) / 2f
            val leftEnd = padding + pane
            val rightStart = leftEnd + gap
            val minPane = maxOf(minSidebar, minDetail)
            // 等宽布局仍必须完整避开折痕带；折痕明显偏心时安全收进较宽一侧。
            val avoidsHinge = leftEnd <= usableFold.hingeStartDp - HomeLayoutSpec.FOLD_CLEARANCE_DP &&
                rightStart >= usableFold.hingeEndDp + HomeLayoutSpec.FOLD_CLEARANCE_DP
            if (pane >= minPane && avoidsHinge) {
                return HomeLayoutPlan(
                    mode = HomeLayoutMode.FoldDualPane,
                    windowWidthDp = width,
                    windowHeightDp = height,
                    sidebarWidthDp = pane,
                    detailWidthDp = pane,
                    columnGapDp = gap,
                    horizontalPaddingDp = padding,
                    contentBounds = fullBounds,
                )
            }
            // 物理折痕存在但放不下等宽两栏：必须收进较宽一侧，绝不回退成跨折痕的普通双栏。
            return compactPlan(width, height, largerSideBounds(usableFold, width, height))
        }
        // 横向折痕：宽度足够时保留双栏，只让详情避开折痕；否则仍收进较高一侧。
        val sidebar = (width * HomeLayoutSpec.SIDEBAR_WIDTH_FRACTION).coerceIn(
            minSidebar,
            HomeLayoutSpec.MAX_SIDEBAR_WIDTH_DP,
        )
        val detail = width - 2 * HomeLayoutSpec.HORIZONTAL_PADDING_DP -
            HomeLayoutSpec.COLUMN_GAP_DP - sidebar
        if (detail >= minDetail) {
            val (detailTopInset, detailBottomInset) = detailVerticalInsets(usableFold, height)
            return HomeLayoutPlan(
                mode = HomeLayoutMode.DualPane,
                windowWidthDp = width,
                windowHeightDp = height,
                sidebarWidthDp = sidebar,
                detailWidthDp = detail,
                columnGapDp = HomeLayoutSpec.COLUMN_GAP_DP,
                horizontalPaddingDp = HomeLayoutSpec.HORIZONTAL_PADDING_DP,
                contentBounds = fullBounds,
                detailTopInsetDp = detailTopInset,
                detailBottomInsetDp = detailBottomInset,
            )
        }
        return compactPlan(width, height, largerSideBounds(usableFold, width, height))
    }

    val sidebar = (width * HomeLayoutSpec.SIDEBAR_WIDTH_FRACTION)
        .coerceIn(minSidebar, HomeLayoutSpec.MAX_SIDEBAR_WIDTH_DP)
    val detail = width - 2 * HomeLayoutSpec.HORIZONTAL_PADDING_DP -
        HomeLayoutSpec.COLUMN_GAP_DP - sidebar
    return if (detail >= minDetail) {
        HomeLayoutPlan(
            mode = HomeLayoutMode.DualPane,
            windowWidthDp = width,
            windowHeightDp = height,
            sidebarWidthDp = sidebar,
            detailWidthDp = detail,
            columnGapDp = HomeLayoutSpec.COLUMN_GAP_DP,
            horizontalPaddingDp = HomeLayoutSpec.HORIZONTAL_PADDING_DP,
            contentBounds = fullBounds,
        )
    } else {
        compactPlan(width, height, fullBounds)
    }
}

/**
 * 调用端便利重载：直接接收系统 [FoldInfo]（px）与当前 [Density]，先转换为 dp 再走纯函数。
 * 真正的布局规则仍然只由上面的 dp 版本决定。
 */
fun resolveHomeLayout(
    widthDp: Float,
    heightDp: Float,
    fold: FoldInfo?,
    density: Density,
    fontScale: Float = 1f,
): HomeLayoutPlan = resolveHomeLayout(widthDp, heightDp, fold?.toHomeFoldSpan(density), fontScale)

/** 内容相对窗口的四边内边距（dp）；全零表示铺满窗口。 */
@Immutable
data class HomeInsetsDp(
    val leftDp: Float,
    val topDp: Float,
    val rightDp: Float,
    val bottomDp: Float,
) {
    val isZero: Boolean
        get() = leftDp == 0f && topDp == 0f && rightDp == 0f && bottomDp == 0f
}

/**
 * 把内容可用区换算成 padding。Compose 层只负责把 dp 应用到 Modifier；
 * 折痕分区、留白、取侧全部已在 [resolveHomeLayout] 的纯函数里完成。
 */
fun HomeLayoutPlan.contentInsetsDp(): HomeInsetsDp = HomeInsetsDp(
    leftDp = contentBounds.leftDp.coerceAtLeast(0f),
    topDp = contentBounds.topDp.coerceAtLeast(0f),
    rightDp = (windowWidthDp - contentBounds.rightDp).coerceAtLeast(0f),
    bottomDp = (windowHeightDp - contentBounds.bottomDp).coerceAtLeast(0f),
)

private fun compactPlan(
    widthDp: Float,
    heightDp: Float,
    bounds: HomeContentBounds,
): HomeLayoutPlan = HomeLayoutPlan(
    mode = HomeLayoutMode.Compact,
    windowWidthDp = widthDp,
    windowHeightDp = heightDp,
    sidebarWidthDp = 0f,
    detailWidthDp = 0f,
    columnGapDp = 0f,
    horizontalPaddingDp = HomeLayoutSpec.HORIZONTAL_PADDING_DP,
    contentBounds = bounds,
)

/**
 * 横向折痕的详情避让量：比较折痕上下两侧可用高度（各留 12dp），
 * 把详情内容放到较高一侧，返回窗口坐标下的 top/bottom padding。
 */
private fun detailVerticalInsets(
    fold: HomeFoldSpan,
    heightDp: Float,
): Pair<Float, Float> {
    val clearance = HomeLayoutSpec.FOLD_CLEARANCE_DP
    val topHeight = (fold.hingeStartDp - clearance).coerceAtLeast(0f)
    val bottomStart = (fold.hingeEndDp + clearance).coerceAtMost(heightDp)
    val bottomHeight = (heightDp - bottomStart).coerceAtLeast(0f)
    return if (topHeight >= bottomHeight) {
        0f to (heightDp - topHeight).coerceAtLeast(0f)
    } else {
        bottomStart to 0f
    }
}

/**
 * 校验折痕几何：必须与当前窗口尺寸一致（防止旋转/缩放过程中的旧值），
 * 且折痕带完整落在窗口内。任何异常都整体忽略折痕。
 */
private fun HomeFoldSpan.isUsableFor(widthDp: Float, heightDp: Float): Boolean {
    if (windowWidthDp <= 0f || windowHeightDp <= 0f) return false
    if (abs(windowWidthDp - widthDp) > HomeLayoutSpec.FOLD_WINDOW_TOLERANCE_DP) return false
    if (abs(windowHeightDp - heightDp) > HomeLayoutSpec.FOLD_WINDOW_TOLERANCE_DP) return false
    val axisExtent = if (vertical) widthDp else heightDp
    return hingeStartDp >= 0f && hingeEndDp > hingeStartDp && hingeEndDp <= axisExtent
}

/** 折痕两侧中较大的一侧；纵向比宽度，横向比高度。 */
private fun largerSideBounds(
    fold: HomeFoldSpan,
    widthDp: Float,
    heightDp: Float,
): HomeContentBounds {
    val clearance = HomeLayoutSpec.FOLD_CLEARANCE_DP
    return if (fold.vertical) {
        val leftWidth = (fold.hingeStartDp - clearance).coerceIn(0f, widthDp)
        val rightStart = (fold.hingeEndDp + clearance).coerceIn(0f, widthDp)
        val rightWidth = (widthDp - rightStart).coerceAtLeast(0f)
        if (leftWidth >= rightWidth) {
            HomeContentBounds(0f, 0f, leftWidth, heightDp)
        } else {
            HomeContentBounds(rightStart, 0f, widthDp, heightDp)
        }
    } else {
        val topHeight = (fold.hingeStartDp - clearance).coerceIn(0f, heightDp)
        val bottomStart = (fold.hingeEndDp + clearance).coerceIn(0f, heightDp)
        val bottomHeight = (heightDp - bottomStart).coerceAtLeast(0f)
        if (topHeight >= bottomHeight) {
            HomeContentBounds(0f, 0f, widthDp, topHeight)
        } else {
            HomeContentBounds(0f, bottomStart, widthDp, heightDp)
        }
    }
}
