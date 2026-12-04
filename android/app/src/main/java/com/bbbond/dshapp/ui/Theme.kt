package com.bbbond.dshapp.ui

import android.provider.Settings
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SmartisanAccent
import com.bbbond.dshapp.ui.smartisan.SmartisanPalettes

private val ExpressiveDarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF15265E),
    primaryContainer = Color(0xFF334579), onPrimaryContainer = Color(0xFFDCE3FF),
    secondary = Color(0xFFC6C4E4), onSecondary = Color(0xFF2F3048),
    secondaryContainer = Color(0xFF45465F), onSecondaryContainer = Color(0xFFE2E0FC),
    tertiary = Color(0xFF9CDAD0), onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF1F5049), onTertiaryContainer = Color(0xFFB8F6EC),
    background = Color(0xFF10131D), onBackground = Color(0xFFE4E5EF),
    surface = Color(0xFF10131D), onSurface = Color(0xFFE4E5EF),
    surfaceVariant = Color(0xFF444652), onSurfaceVariant = Color(0xFFC6C6D5),
    surfaceContainerLowest = Color(0xFF0C0F18), surfaceContainerLow = Color(0xFF181B26),
    surfaceContainer = Color(0xFF1E212C), surfaceContainerHigh = Color(0xFF282B36),
    surfaceContainerHighest = Color(0xFF333641),
    outline = Color(0xFF90919F), outlineVariant = Color(0xFF454652),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

private val ExpressiveLightColors = lightColorScheme(
    primary = Color(0xFF4A5C92), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE3FF), onPrimaryContainer = Color(0xFF17294D),
    secondary = Color(0xFF5C5D75), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E0FC), onSecondaryContainer = Color(0xFF191A30),
    tertiary = Color(0xFF38685F), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBBECE1), onTertiaryContainer = Color(0xFF00201B),
    background = Color(0xFFF9F9FF), onBackground = Color(0xFF191C26),
    surface = Color(0xFFF9F9FF), onSurface = Color(0xFF191C26),
    surfaceVariant = Color(0xFFE2E2EF), onSurfaceVariant = Color(0xFF454652),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F2FC),
    surfaceContainer = Color(0xFFEBEDF6), surfaceContainerHigh = Color(0xFFE5E7F0),
    surfaceContainerHighest = Color(0xFFDFE1EA),
    outline = Color(0xFF747683), outlineVariant = Color(0xFFC5C6D3),
)

// M3 tokens own hierarchy; glass materials consume these shapes instead of a separate shape scale.
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
private val BaselineTypography = Typography()
private val ExpressiveTypography = Typography(
    displaySmall = BaselineTypography.displaySmall.copy(fontWeight = FontWeight.Bold),
    headlineLarge = BaselineTypography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
    headlineMedium = BaselineTypography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = BaselineTypography.titleLarge.copy(fontWeight = FontWeight.Medium),
)

/**
 * 系统"移除动画"或应用内"减少动画"时，原生管理层统一退回标准动效：
 * 弹簧/位移幅度更小，配合系统 animator scale = 0 时 Compose 自身也会瞬时完成。
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun systemAnimationsDisabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
}

/** Android 12+ 从壁纸动态色方案里取主色；更早的系统返回 null（回退锤子蓝）。 */
@Composable
private fun systemAccentPrimary(dark: Boolean): Color? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val context = LocalContext.current
    return remember(context, dark) {
        runCatching {
            if (dark) dynamicDarkColorScheme(context).primary else dynamicLightColorScheme(context).primary
        }.getOrNull()
    }
}

/** 供 Activity 同步系统栏图标明暗；与主题使用同一判定。 */
@Composable
fun isAppThemeDark(settings: UiSettings): Boolean = when (settings.themeMode) {
    ThemeMode.system -> isSystemInDarkTheme()
    ThemeMode.light -> false
    ThemeMode.dark -> true
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DSHAppTheme(settings: UiSettings = UiSettings(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isAppThemeDark(settings)
    val systemReduceMotion = systemAnimationsDisabled()
    val reduceMotion = settings.reduceMotion || systemReduceMotion
    // Smartisan 页面使用自己的调色板（浅色/深色 + 强调色）；
    // Material 主题只服务尚未迁移的少数错误页/门禁页。
    val colorScheme = if (dark) ExpressiveDarkColors else ExpressiveLightColors
    // 「系统取色」走 Material 动态色 API，只取 primary 作为 Smartisan 强调色。
    val systemPrimary = if (settings.accent == SmartisanAccent.System) systemAccentPrimary(dark) else null
    val palette = remember(dark, settings.accent, systemPrimary) {
        SmartisanPalettes.build(dark, settings.accent, systemPrimary)
    }
    androidx.compose.runtime.SideEffect { SColor.apply(palette) }
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = if (reduceMotion) MotionScheme.standard() else MotionScheme.expressive(),
            shapes = ExpressiveShapes,
            typography = ExpressiveTypography,
            content = content,
        )
    }
}