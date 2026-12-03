package com.bbbond.dshapp.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy

// Material owns colors, hierarchy, shapes, hit targets and motion. This layer only supplies optics.
val LocalLiquidBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/** 用户在设置中关闭玻璃效果，或渲染条件不足时为 false；此时退回不透明 Material Surface。 */
val LocalGlassEnabled = staticCompositionLocalOf { true }

/**
 * @param enabled 关闭时完全不创建 backdrop 图层，也不绘制渐变光斑，
 *                避免低端设备/降低透明度设置下出现半透明卡片与低对比度文字。
 */
@Composable
fun LiquidGlassRoot(enabled: Boolean = true, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val backdrop = rememberLayerBackdrop()
    // 保持相同的组合结构：切换玻璃开关不会重建导航/工作台，只改变绘制与材质。
    Box(Modifier.fillMaxSize()) {
        Canvas(
            if (enabled) Modifier.fillMaxSize().layerBackdrop(backdrop) else Modifier.fillMaxSize(),
        ) {
            drawRect(colors.background)
            if (enabled) {
                fun glow(center: Offset, tint: Color, radius: Float) {
                    drawCircle(
                        Brush.radialGradient(listOf(tint, Color.Transparent), center, radius),
                        radius, center,
                    )
                }
                glow(Offset(size.width * 0.05f, size.height * 0.05f), colors.primary.copy(alpha = 0.14f), size.width * 0.95f)
                glow(Offset(size.width, size.height * 0.45f), colors.tertiary.copy(alpha = 0.10f), size.width * 0.8f)
            }
        }
        CompositionLocalProvider(
            LocalLiquidBackdrop provides if (enabled) backdrop else null,
            LocalGlassEnabled provides enabled,
            LocalContentColor provides colors.onBackground,
        ) { content() }
    }
}

/** Low versions retain a tinted surface; Backdrop guards blur (31+) and lens (33+). */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = MaterialTheme.shapes.extraLarge,
    tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    alpha: Float = 0.72f,
): Modifier {
    val enabled = LocalGlassEnabled.current
    val backdrop = LocalLiquidBackdrop.current
    if (!enabled) return clip(shape).background(tint)
    return if (backdrop != null) drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = { vibrancy(); blur(10.dp.toPx()); lens(8.dp.toPx(), 14.dp.toPx()) },
        onDrawSurface = { drawRect(tint.copy(alpha = alpha)) },
    ) else clip(shape).background(tint)
}

@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    alpha: Float = 0.72f,
    content: @Composable BoxScope.() -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Box(modifier.liquidGlass(shape, tint, alpha), content = content)
    }
}

/** Real M3 Button: focus, TalkBack, ripple and disabled semantics remain platform components. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LiquidGlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape? = null,
    tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    alpha: Float = 0.72f,
    contentDescription: String? = null,
    testTag: String? = null,
    compact: Boolean = false,
    emphasized: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val height = if (compact) 48.dp else ButtonDefaults.MediumContainerHeight
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = pressed && enabled
    val motion = MaterialTheme.motionScheme
    val reduceMotion = LocalReduceMotion.current
    val scale by animateFloatAsState(
        targetValue = if (active) 0.97f else 1f,
        animationSpec = if (reduceMotion) androidx.compose.animation.core.snap() else motion.fastSpatialSpec(),
        label = "glassPress",
    )
    val sheen by animateFloatAsState(
        targetValue = if (active) 0.10f else 0f,
        animationSpec = if (reduceMotion) androidx.compose.animation.core.snap() else motion.fastEffectsSpec(),
        label = "glassSheen",
    )
    val shapes = ButtonDefaults.shapesFor(height)
    val density = LocalDensity.current
    val target = if (active) shapes.pressedShape else shapes.shape
    val radius = with(density) {
        (target as? CornerBasedShape)?.topStart?.toPx(Size(height.toPx() * 4, height.toPx()), this)?.toDp() ?: 24.dp
    }
    val animatedRadius by animateDpAsState(
        targetValue = radius,
        animationSpec = if (reduceMotion) androidx.compose.animation.core.snap() else motion.fastSpatialSpec(),
        label = "buttonShape",
    )
    val outline = shape ?: RoundedCornerShape(animatedRadius)
    val surfaceTint = if (emphasized) colors.primaryContainer else tint
    val content = if (emphasized) colors.onPrimaryContainer else colors.onSurface
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = outline,
        modifier = modifier
            .heightIn(min = height)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .liquidGlass(outline, surfaceTint, (if (emphasized) 0.92f else alpha) + sheen * 0.5f)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent, contentColor = content,
            disabledContainerColor = colors.onSurface.copy(alpha = 0.06f),
            disabledContentColor = colors.onSurface.copy(alpha = 0.38f),
        ),
        contentPadding = if (compact) PaddingValues(horizontal = 12.dp, vertical = 10.dp) else ButtonDefaults.contentPaddingFor(height),
    ) {
        Text(text, style = if (compact) MaterialTheme.typography.labelLarge else ButtonDefaults.textStyleFor(height))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LiquidGlassIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val reduceMotion = LocalReduceMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = if (reduceMotion) androidx.compose.animation.core.snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "glassIconPress",
    )
    IconButton(
        onClick = onClick,
        interactionSource = interaction,
        modifier = modifier.size(48.dp).graphicsLayer { scaleX = scale; scaleY = scale }
            .liquidGlass(CircleShape)
            .semantics { this.contentDescription = contentDescription },
    ) { content() }
}
