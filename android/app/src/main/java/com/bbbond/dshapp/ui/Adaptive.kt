package com.bbbond.dshapp.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowMetricsCalculator
import kotlinx.coroutines.flow.collect

/**
 * 实时窗口折叠信息。只用于原生管理层避让**物理分隔**的铰链；
 * 折痕（非遮挡）不改变布局，Web 工作台也不会因此重排或重载。
 */
@Immutable
data class FoldInfo(
    val vertical: Boolean,
    val hingeStartPx: Int,
    val hingeEndPx: Int,
    val windowWidthPx: Int,
    val windowHeightPx: Int,
)

@Composable
fun rememberFoldInfo(): FoldInfo? {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() } ?: return null
    val fold by produceState<FoldInfo?>(initialValue = null, activity) {
        val tracker = runCatching { WindowInfoTracker.getOrCreate(activity) }.getOrNull() ?: return@produceState
        runCatching {
            tracker.windowLayoutInfo(activity).collect { layout ->
                val feature = layout.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                val metrics = runCatching {
                    WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity).bounds
                }.getOrNull() ?: return@collect
                value = feature?.takeIf { it.isSeparating }?.let { hinge ->
                    val vertical = hinge.orientation == FoldingFeature.Orientation.VERTICAL
                    FoldInfo(
                        vertical = vertical,
                        hingeStartPx = if (vertical) hinge.bounds.left else hinge.bounds.top,
                        hingeEndPx = if (vertical) hinge.bounds.right else hinge.bounds.bottom,
                        windowWidthPx = metrics.width(),
                        windowHeightPx = metrics.height(),
                    )
                }
            }
        }
    }
    return fold
}

/**
 * 把系统 px 几何转换为布局决策使用的 dp：dp = px / density。
 *
 * 转换只发生在 Composable 边缘，[resolveHomeLayout] 等纯函数只接收 dp 值，
 * 因此布局规则不依赖设备型号、屏幕像素或当前 density 的取整方式。
 */
fun FoldInfo.toHomeFoldSpan(density: Density): HomeFoldSpan {
    val scale = density.density.coerceAtLeast(0.0001f)
    return HomeFoldSpan(
        vertical = vertical,
        hingeStartDp = hingeStartPx / scale,
        hingeEndDp = hingeEndPx / scale,
        windowWidthDp = windowWidthPx / scale,
        windowHeightDp = windowHeightPx / scale,
    )
}

/** 在 Composable 层完成 px→dp 转换并记住结果，避免每帧重复换算。 */
@Composable
fun rememberHomeFoldSpan(fold: FoldInfo?): HomeFoldSpan? {
    val density = LocalDensity.current
    return remember(fold, density) { fold?.toHomeFoldSpan(density) }
}

/**
 * 把内容限制在铰链一侧的可用窗格内，避免卡片/输入框横跨被遮挡区域。
 * 仅在铰链真实分隔窗口时生效；普通折叠屏折痕与平板分屏不受影响。
 *
 * 连接主页使用 [resolveHomeLayout] 自行做「按物理分区 + 12dp 安全边」的
 * 双向布局，不再叠加本修饰符；绑定页与设置页继续沿用单侧避让。
 */
@Composable
fun Modifier.avoidOccludingHinge(fold: FoldInfo?): Modifier {
    if (fold == null) return this
    val density = LocalDensity.current
    return if (fold.vertical) {
        val endPadding = with(density) {
            (fold.windowWidthPx - fold.hingeStartPx).coerceAtLeast(0).toDp() + 8.dp
        }
        padding(end = endPadding)
    } else {
        val bottomPadding = with(density) {
            (fold.windowHeightPx - fold.hingeStartPx).coerceAtLeast(0).toDp() + 8.dp
        }
        padding(bottom = bottomPadding)
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}