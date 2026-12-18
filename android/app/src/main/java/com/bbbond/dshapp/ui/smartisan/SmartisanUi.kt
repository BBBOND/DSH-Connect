package com.bbbond.dshapp.ui.smartisan

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * DSH 原生组件层：Smartisan 的实色分组内容与轻量玻璃质感操作层。
 * 基础参考保存在 design/smartisan/，当前 Android 与 iOS 的对齐取舍见
 * design/smartisan/android-ios-alignment.md。
 */

// ---------------------------------------------------------------- tokens

/** 可选强调色：只替换主色梯度与选中态，不改变灰阶与整体风格。 */
enum class SmartisanAccent(val storage: String, private val labelRes: Int, val swatch: Color) {
    Blue("blue", R.string.smartisan_ui_blue, Color(0xFF5B87EB)),
    Red("red", R.string.smartisan_ui_red, Color(0xFFE25F55)),
    Brown("brown", R.string.smartisan_ui_warm_brown, Color(0xFFAA8454)),
    Purple("purple", R.string.smartisan_ui_dusk_purple, Color(0xFF8574D2)),
    Green("green", R.string.smartisan_ui_pine_green, Color(0xFF59A279)),
    // 系统取色：Android 12+ 从壁纸动态色方案里取 primary；早期系统回退锤子蓝。
    System("system", R.string.smartisan_ui_system_colors, Color(0xFF5B87EB));

    val label: String get() = AppStrings.get(labelRes)

    companion object {
        fun fromStorage(value: String?): SmartisanAccent =
            entries.firstOrNull { it.storage == value } ?: Blue
    }
}

/** Smartisan 调色板：浅色/深色两套，强调色参与主色梯度。 */
data class SmartisanPalette(
    val page: Color,
    val pageReal: Color,
    val textureLine: Color,
    val card: Color,
    val fieldBg: Color,
    val fieldDisabled: Color,
    val divider: Color,
    val border: Color,
    val borderLight: Color,
    val stroke: Color,
    val textBody: Color,
    val textTitle: Color,
    val textSubtitle: Color,
    val textSecondary: Color,
    val textDisabled: Color,
    val placeholder: Color,
    val arrow: Color,
    val cardParagraph: Color,
    val dialogBody: Color,
    val blueTop: Color,
    val blueBottom: Color,
    val blueStroke: Color,
    val bluePressed: Color,
    val bluePressedStroke: Color,
    val blueText: Color,
    val listPressed: Color,
    val link: Color,
    val redTop: Color,
    val redBottom: Color,
    val redStroke: Color,
    val redIcon: Color,
    val danger: Color,
    val toastBg: Color,
    val toastBgEnd: Color,
    val toastText: Color,
    val toastBorder: Color,
    val iconGray: Color,
    val iconDisabled: Color,
    val actionBg: Color,
    val actionPressed: Color,
    val dialogLine: Color,
    val dialogHeader: Color,
    val avatarBg: Color,
    val avatarPressed: Color,
    val switchTrack: Color,
    val knobTop: Color,
    val knobBottom: Color,
    val knobBorder: Color,
    val checkBg: Color,
    val segmentBg: Color,
    val segmentSelectedTop: Color,
    val segmentSelectedBottom: Color,
    val buttonBg: Color,
    val buttonPressedTop: Color,
    val buttonPressedBottom: Color,
    val noticeBg: Color,
)

object SmartisanPalettes {
    /** [systemPrimary] 仅在 [SmartisanAccent.System] 时使用；为空则回退锤子蓝。 */
    fun build(
        dark: Boolean,
        accent: SmartisanAccent,
        systemPrimary: Color? = null,
    ): SmartisanPalette {
        val accentColors = when (accent) {
            SmartisanAccent.Blue -> blueAccent()
            SmartisanAccent.Red -> Accent(
                top = Color(0xFFE5645A), bottom = Color(0xFFE25F55), stroke = Color(0xFFDA463E),
                pressed = Color(0xFFDF4F46), pressedStroke = Color(0xFFC93E36),
                text = Color(0xFFD2463C), listPressed = Color(0xFFE5645A),
            )
            SmartisanAccent.Brown -> Accent(
                top = Color(0xFFB08A5A), bottom = Color(0xFFAA8454), stroke = Color(0xFF9C7749),
                pressed = Color(0xFFA67F50), pressedStroke = Color(0xFF8A683E),
                text = Color(0xFF9C7749), listPressed = Color(0xFFB08A5A),
            )
            SmartisanAccent.Purple -> Accent(
                top = Color(0xFF8B7BD8), bottom = Color(0xFF8574D2), stroke = Color(0xFF6F5FC4),
                pressed = Color(0xFF7A69CC), pressedStroke = Color(0xFF5F4FB4),
                text = Color(0xFF6F5FC4), listPressed = Color(0xFF8B7BD8),
            )
            SmartisanAccent.Green -> Accent(
                top = Color(0xFF5FA97F), bottom = Color(0xFF59A279), stroke = Color(0xFF48916A),
                pressed = Color(0xFF529A72), pressedStroke = Color(0xFF3C7F5C),
                text = Color(0xFF48916A), listPressed = Color(0xFF5FA97F),
            )
            SmartisanAccent.System ->
                systemPrimary?.let { accentFromPrimary(it, dark) } ?: blueAccent()
        }
        return if (dark) darkPalette(accentColors) else lightPalette(accentColors)
    }

    private fun blueAccent() = Accent(
        top = Color(0xFF5B87EB), bottom = Color(0xFF5883EB), stroke = Color(0xFF3F68E2),
        pressed = Color(0xFF4772E6), pressedStroke = Color(0xFF2F54D7),
        text = Color(0xFF5079D9), listPressed = Color(0xFF5985EB),
    )

    private data class Accent(
        val top: Color,
        val bottom: Color,
        val stroke: Color,
        val pressed: Color,
        val pressedStroke: Color,
        val text: Color,
        val listPressed: Color,
    )

    /**
     * 从系统动态色的 primary 推导强调色梯度：只在原色上做明度微调，
     * 保持 2–5% 的观感，不引入第二种色相。
     */
    private fun accentFromPrimary(primary: Color, dark: Boolean): Accent {
        val top = androidx.compose.ui.graphics.lerp(primary, Color.White, if (dark) 0.06f else 0.14f)
        val stroke = androidx.compose.ui.graphics.lerp(primary, Color.Black, 0.18f)
        val pressed = androidx.compose.ui.graphics.lerp(primary, Color.Black, 0.10f)
        val pressedStroke = androidx.compose.ui.graphics.lerp(primary, Color.Black, 0.24f)
        val text = if (dark) {
            androidx.compose.ui.graphics.lerp(primary, Color.White, 0.25f)
        } else {
            androidx.compose.ui.graphics.lerp(primary, Color.Black, 0.16f)
        }
        return Accent(
            top = top,
            bottom = primary,
            stroke = stroke,
            pressed = pressed,
            pressedStroke = pressedStroke,
            text = text,
            listPressed = primary,
        )
    }

    private fun lightPalette(accent: Accent) = SmartisanPalette(
        page = Color(0xFFF2F2F1),
        pageReal = Color(0xFFF0F0F0),
        textureLine = Color(0x07000000),
        card = Color(0xFFFFFFFF),
        fieldBg = Color(0xFFFFFFFF),
        fieldDisabled = Color(0xFFFAFAFA),
        divider = Color(0xFFF2F2F2),
        border = Color(0xFFE2E2E2),
        borderLight = Color(0xFFEEEEEE),
        stroke = Color(0xFFDFDFDF),
        textBody = Color(0xFF333333),
        textTitle = Color(0xFF333333),
        textSubtitle = Color(0xFF6D7075),
        textSecondary = Color(0xFF6D7075),
        textDisabled = Color(0xFFBABABA),
        placeholder = Color(0xFFD9D9D9),
        arrow = Color(0xFFB2B2B2),
        cardParagraph = Color(0xFF797979),
        dialogBody = Color(0xFF656565),
        blueTop = accent.top,
        blueBottom = accent.bottom,
        blueStroke = accent.stroke,
        bluePressed = accent.pressed,
        bluePressedStroke = accent.pressedStroke,
        blueText = accent.text,
        listPressed = accent.listPressed,
        link = accent.text,
        redTop = Color(0xFFCD3F3A),
        redBottom = Color(0xFFC83530),
        redStroke = Color(0xFFB7241F),
        redIcon = Color(0xFFE5645A),
        danger = Color(0xFFD44D44),
        toastBg = Color(0xFFFCF6E6),
        toastBgEnd = Color(0xFFFCF3DC),
        toastText = Color(0xFFAD8A67),
        toastBorder = Color(0xFFD2B89C),
        iconGray = Color(0xFF929292),
        iconDisabled = Color(0xFFC6C6C6),
        actionBg = Color(0xFFF7F7F7),
        actionPressed = Color(0xFFDFDFDF),
        dialogLine = Color(0xFFEDEDED),
        dialogHeader = Color(0xFFFAFAFA),
        avatarBg = Color(0xFFEDEDED),
        avatarPressed = Color(0x33FFFFFF),
        switchTrack = Color(0xFFFCFCFC),
        knobTop = Color(0xFFFFFFFF),
        knobBottom = Color(0xFFF6F6F6),
        knobBorder = Color(0xFFE0E0E0),
        checkBg = Color(0xFFFFFFFF),
        segmentBg = Color(0xFFF7F7F7),
        segmentSelectedTop = Color(0xFFC9C9C9),
        segmentSelectedBottom = Color(0xFFBDBDBD),
        buttonBg = Color(0xFFFFFFFF),
        buttonPressedTop = Color(0xFFEBEBEB),
        buttonPressedBottom = Color(0xFFF2F2F2),
        noticeBg = Color(0xFFEFEFEF),
    )

    private fun darkPalette(accent: Accent) = SmartisanPalette(
        page = Color(0xFF141414),
        pageReal = Color(0xFF101010),
        textureLine = Color(0x0FFFFFFF),
        card = Color(0xFF1E1E1E),
        fieldBg = Color(0xFF242424),
        fieldDisabled = Color(0xFF1A1A1A),
        divider = Color(0xFF2C2C2C),
        border = Color(0xFF343434),
        borderLight = Color(0xFF3C3C3C),
        stroke = Color(0xFF3D3D3D),
        textBody = Color(0xFFE6E6E6),
        textTitle = Color(0xFFC9C9C9),
        textSubtitle = Color(0xFF9D9D9D),
        textSecondary = Color(0xFF8A8A8A),
        textDisabled = Color(0xFF6A6A6A),
        placeholder = Color(0xFF5E5E5E),
        arrow = Color(0xFF7A7A7A),
        cardParagraph = Color(0xFF9D9D9D),
        dialogBody = Color(0xFFB0B0B0),
        blueTop = accent.top,
        blueBottom = accent.bottom,
        blueStroke = accent.stroke,
        bluePressed = accent.pressed,
        bluePressedStroke = accent.pressedStroke,
        blueText = accent.top,
        listPressed = accent.listPressed,
        link = accent.top,
        redTop = Color(0xFFCD3F3A),
        redBottom = Color(0xFFC83530),
        redStroke = Color(0xFFB7241F),
        redIcon = Color(0xFFE5645A),
        danger = Color(0xFFE06A60),
        toastBg = Color(0xFF3A3323),
        toastBgEnd = Color(0xFF352F20),
        toastText = Color(0xFFD8C7A8),
        toastBorder = Color(0xFF5A4B33),
        iconGray = Color(0xFF9A9A9A),
        iconDisabled = Color(0xFF5E5E5E),
        actionBg = Color(0xFF262626),
        actionPressed = Color(0xFF3A3A3A),
        dialogLine = Color(0xFF333333),
        dialogHeader = Color(0xFF232323),
        avatarBg = Color(0xFF2E2E2E),
        avatarPressed = Color(0x33FFFFFF),
        switchTrack = Color(0xFF2E2E2E),
        knobTop = Color(0xFF3C3C3C),
        knobBottom = Color(0xFF333333),
        knobBorder = Color(0xFF262626),
        checkBg = Color(0xFF262626),
        segmentBg = Color(0xFF232323),
        segmentSelectedTop = Color(0xFF4A4A4A),
        segmentSelectedBottom = Color(0xFF3E3E3E),
        buttonBg = Color(0xFF262626),
        buttonPressedTop = Color(0xFF333333),
        buttonPressedBottom = Color(0xFF2C2C2C),
        noticeBg = Color(0xFF262626),
    )
}

/**
 * 当前调色板：由 `DSHAppTheme` 在组合开始时写入。
 * 属性都是普通 getter，调用点保持 `SColor.Page` 不变；调色板是 snapshot state，
 * 因此配色变化会让读过颜色的组合自动重组。
 */
object SColor {
    private var current by mutableStateOf(SmartisanPalettes.build(false, SmartisanAccent.Blue))

    internal fun apply(palette: SmartisanPalette) {
        if (current != palette) current = palette
    }

    val Page: Color get() = current.page
    val PageReal: Color get() = current.pageReal
    val TextureLine: Color get() = current.textureLine
    val Card: Color get() = current.card
    val FieldBg: Color get() = current.fieldBg
    val FieldDisabled: Color get() = current.fieldDisabled
    val Divider: Color get() = current.divider
    val Border: Color get() = current.border
    val BorderLight: Color get() = current.borderLight
    val Stroke: Color get() = current.stroke
    val TextBody: Color get() = current.textBody
    val TextTitle: Color get() = current.textTitle
    val TextSubtitle: Color get() = current.textSubtitle
    val TextSecondary: Color get() = current.textSecondary
    val TextDisabled: Color get() = current.textDisabled
    val Placeholder: Color get() = current.placeholder
    val Arrow: Color get() = current.arrow
    val CardParagraph: Color get() = current.cardParagraph
    val DialogBody: Color get() = current.dialogBody
    val BlueTop: Color get() = current.blueTop
    val BlueBottom: Color get() = current.blueBottom
    val BlueStroke: Color get() = current.blueStroke
    val BluePressed: Color get() = current.bluePressed
    val BluePressedStroke: Color get() = current.bluePressedStroke
    val BlueText: Color get() = current.blueText
    val ListPressed: Color get() = current.listPressed
    val Link: Color get() = current.link
    val RedTop: Color get() = current.redTop
    val RedBottom: Color get() = current.redBottom
    val RedStroke: Color get() = current.redStroke
    val RedIcon: Color get() = current.redIcon
    val Danger: Color get() = current.danger
    val ToastBg: Color get() = current.toastBg
    val ToastBgEnd: Color get() = current.toastBgEnd
    val ToastText: Color get() = current.toastText
    val ToastBorder: Color get() = current.toastBorder
    val IconGray: Color get() = current.iconGray
    val IconDisabled: Color get() = current.iconDisabled
    val ActionBg: Color get() = current.actionBg
    val ActionPressed: Color get() = current.actionPressed
    val DialogLine: Color get() = current.dialogLine
    val DialogHeader: Color get() = current.dialogHeader
    val AvatarBg: Color get() = current.avatarBg
    val AvatarPressed: Color get() = current.avatarPressed
    val SwitchTrack: Color get() = current.switchTrack
    val KnobTop: Color get() = current.knobTop
    val KnobBottom: Color get() = current.knobBottom
    val KnobBorder: Color get() = current.knobBorder
    val CheckBg: Color get() = current.checkBg
    val SegmentBg: Color get() = current.segmentBg
    val SegmentSelectedTop: Color get() = current.segmentSelectedTop
    val SegmentSelectedBottom: Color get() = current.segmentSelectedBottom
    val ButtonBg: Color get() = current.buttonBg
    val ButtonPressedTop: Color get() = current.buttonPressedTop
    val ButtonPressedBottom: Color get() = current.buttonPressedBottom
    val NoticeBg: Color get() = current.noticeBg
}

object SDimen {
    val AppBar = 64.dp
    val Row = 60.dp
    val BigButton = 54.dp
    val DialogAction = 54.dp
    val Control = 48.dp
    val InCardButton = 48.dp
    val DialogWidth = 368.dp
    val CardMargin = 20.dp
    val SwitchWidth = 52.dp
    val SwitchHeight = 24.dp
    val Knob = 22.dp
}

object SShape {
    val Segment = RoundedCornerShape(10.dp)
    val Small = RoundedCornerShape(4.dp)
    val Control = RoundedCornerShape(12.dp)
    val Card = RoundedCornerShape(20.dp)
    val Capsule = RoundedCornerShape(50)
    val Dialog = RoundedCornerShape(22.dp)
    val Sheet = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
}

object SType {
    val AppBarTitle: TextStyle get() = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = SColor.TextTitle)
    val RowTitle: TextStyle get() = TextStyle(fontSize = 16.sp, color = SColor.TextBody)
    val RowTitlePressed: TextStyle get() = RowTitle.copy(color = Color.White)
    val RowSubtitle: TextStyle get() = TextStyle(fontSize = 12.sp, color = SColor.TextSubtitle)
    val RowDetail: TextStyle get() = TextStyle(fontSize = 14.sp, color = SColor.TextSubtitle)
    val SectionTitle: TextStyle get() = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = SColor.TextSubtitle)
    val Button: TextStyle get() = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
    val DialogTitle: TextStyle get() = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = SColor.TextTitle)
    val DialogBody: TextStyle get() = TextStyle(fontSize = 14.sp, color = SColor.DialogBody, lineHeight = 21.sp)
    val DialogAction: TextStyle get() = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SColor.BlueText)
    val Toast: TextStyle get() = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = SColor.ToastText)
    val Hint: TextStyle get() = TextStyle(fontSize = 12.sp, color = SColor.TextSecondary)
}

object SMotion {
    /** 层级页推入/返回：300ms / 270ms，smooth 与 decelerate。 */
    const val PagePushMillis = 300
    const val PagePopMillis = 270
    /** 全屏页（设置、编辑器）从底部升起。 */
    const val ModalMillis = 300
    /** 对话框卡片 120ms、遮罩 200ms。 */
    const val DialogMillis = 120
    const val ScrimMillis = 200
    /** Toast 停留时间。 */
    const val ToastMillis = 2000L
}

// ---------------------------------------------------------------- 基础容器

/**
 * 页面底：`#F5F5F5`；[textured] 为真机设置页那种极淡竖条纹（周期约 3.6dp）。
 */
@Composable
fun SPage(textured: Boolean = false, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val base = if (textured) SColor.PageReal else SColor.Page
    Box(
        modifier
            .fillMaxSize()
            .background(base)
            .then(
                if (!textured) Modifier else Modifier.drawBehind {
                    val period = 3.6.dp.toPx()
                    val line = SColor.TextureLine
                    var x = 0f
                    while (x < size.width) {
                        drawRect(line, topLeft = Offset(x, 0f), size = Size(1f, size.height))
                        x += period
                    }
                }
            )
    ) { content() }
}

/**
 * 按压态：按下瞬时换色，没有 ripple、没有淡入淡出。
 * 页面里的可点元素都应经由它或它包裹的组件。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SPressable(
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClickLabel: String? = null,
    content: @Composable (pressed: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val clickable = Modifier.combinedClickable(
        interactionSource = interaction,
        indication = null,
        enabled = enabled,
        role = Role.Button,
        onClickLabel = null,
        onClick = { onClick?.invoke() },
        onLongClick = onLongClick,
        onLongClickLabel = onLongClickLabel,
    )
    Box(modifier.then(clickable).semantics { if (!enabled) disabled() }) { content(pressed && enabled) }
}

/** 实色内容卡片：20dp 圆角、细边框与轻投影。 */
@Composable
fun SCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = SDimen.CardMargin)
            .shadow(
                elevation = 3.dp,
                shape = SShape.Card,
                ambientColor = Color.Black.copy(alpha = 0.04f),
                spotColor = Color.Black.copy(alpha = 0.04f),
            )
            .clip(SShape.Card)
            .background(SColor.Card)
            .border(0.6.dp, SColor.Border.copy(alpha = 0.65f), SShape.Card),
        content = content,
    )
}

/** 卡片外的分组标题。 */
@Composable
fun SSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(start = SDimen.CardMargin + 4.dp, top = 24.dp, bottom = 10.dp),
        style = SType.SectionTitle,
    )
}

/**
 * 列表行：最小高度 60dp，按下整行变蓝、文字与图标变白。
 * [showDivider] 为 false 时用于分组末行（末行无线）。
 */
@Composable
fun SListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    detail: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val rowContent: @Composable (Boolean) -> Unit = { pressed ->
        val fg = if (pressed) Color.White else Color.Unspecified
        Column(Modifier.background(if (pressed) SColor.ListPressed else Color.Transparent)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = SDimen.Row)
                    .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading?.let {
                    Box(Modifier.padding(end = 18.dp)) { it() }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        title,
                        style = if (pressed) SType.RowTitlePressed else SType.RowTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (enabled) Modifier else Modifier.graphicsLayer { alpha = 0.45f },
                    )
                    subtitle?.let {
                        Text(
                            it,
                            style = SType.RowSubtitle.copy(color = if (pressed) Color.White else SColor.TextSubtitle),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                detail?.let {
                    Text(
                        it,
                        style = SType.RowDetail.copy(color = if (pressed) Color.White else SColor.TextSubtitle),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                trailing?.let {
                    Box(Modifier.padding(start = 8.dp)) {
                        CompositionLocalProvider(LocalContentColor provides fg) { it() }
                    }
                }
            }
            if (showDivider) {
                Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
            }
        }
    }
    if (onClick != null) SPressable(onClick = onClick, enabled = enabled, modifier = modifier) { pressed -> rowContent(pressed) }
    else rowContent(false)
}

/** 列表行尾部的箭头。 */
@Composable
fun SChevron(pressed: Boolean = false) {
    Icon(
        Icons.Rounded.KeyboardArrowLeft,
        contentDescription = null,
        tint = if (pressed) Color.White else SColor.Arrow,
        modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = 180f },
    )
}

// ---------------------------------------------------------------- 顶栏

/** 轻量顶栏与玻璃质感操作按钮，保持至少 48dp 的点击热区。 */
@Composable
fun SAppBar(
    title: String,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val resources = LocalResources.current
    Row(
        modifier.fillMaxWidth().background(background).heightIn(min = SDimen.AppBar).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            SBarIcon(contentDescription = resources.getString(R.string.bind_screen_back), onClick = onBack) {
                Icon(Icons.Rounded.KeyboardArrowLeft, null, tint = SColor.TextBody, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            modifier = Modifier.weight(1f).padding(start = if (onBack == null) 4.dp else 0.dp),
            style = SType.AppBarTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SBarIcon(
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 48.dp,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = tween(if (com.bbbond.dshapp.ui.LocalReduceMotion.current) 0 else 100),
        label = "barIconScale",
    )
    val clickModifier = if (onLongClick == null) {
        Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
    } else {
        Modifier.combinedClickable(interactionSource = interaction, indication = null, role = Role.Button,
            onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel)
    }
    Box(
        modifier.size(size.coerceAtLeast(48.dp))
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(clickModifier)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().padding(3.dp).clip(CircleShape)
                .background(Brush.verticalGradient(listOf(
                    lerp(SColor.Card, Color.White, 0.12f),
                    if (pressed) SColor.ButtonPressedBottom else SColor.Card.copy(alpha = 0.85f),
                )))
                .border(0.6.dp, SColor.Border.copy(alpha = 0.6f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** 顶栏文字按钮（「保存」「添加」这类主操作）。 */
@Composable
fun SAppBarText(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Text(
        text,
        modifier = modifier
            .clip(SShape.Small)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = SType.Button.copy(
            fontSize = 14.sp,
            color = when {
                !enabled -> SColor.TextDisabled
                pressed -> SColor.BluePressed
                else -> SColor.BlueText
            },
        ),
    )
}

// ---------------------------------------------------------------- 按钮

/** 胶囊主按钮：轻高光与细边框，正文保持清晰，不依赖背景模糊。 */
@Composable
fun SPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: androidx.compose.ui.unit.Dp = SDimen.BigButton,
    shape: androidx.compose.ui.graphics.Shape = SShape.Capsule,
    icon: ImageVector? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    onClick: () -> Unit,
) {
    SPressable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel, enabled = enabled, modifier = modifier) { pressed ->
        Box(
            Modifier.fillMaxWidth().heightIn(min = height)
                .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
                .shadow(3.dp, shape, ambientColor = Color.Black.copy(alpha = 0.08f), spotColor = Color.Black.copy(alpha = 0.08f))
                .clip(shape)
                .background(
                    if (pressed) SolidColor(lerp(SColor.BluePressed, Color.Black, 0.18f))
                    else Brush.verticalGradient(listOf(
                        lerp(SColor.BlueTop, Color.Black, 0.18f),
                        lerp(SColor.BlueBottom, Color.Black, 0.24f),
                    ))
                )
                .border(0.7.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), SColor.BlueStroke.copy(alpha = 0.4f))), shape)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (icon != null) Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text(text, style = SType.Button, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}

/** 灰色描边按钮（对话框外的次要操作、底部弹窗里的白按钮）。 */
/**
 * 白色按钮：规范原型是底部弹窗的 392×48 白按钮对——圆角 8、白底、0.8dp #EEE 描边、
 * 16sp 700 `#636363`；按下 `#EBEBEB→#F2F2F2` 渐变。与主按钮配对时传相同的
 * height 与 shape（默认即采用胶囊圆角），保证几何对称。
 */
@Composable
fun SSecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: androidx.compose.ui.unit.Dp = SDimen.BigButton,
    shape: androidx.compose.ui.graphics.Shape = SShape.Capsule,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    SPressable(onClick = onClick, enabled = enabled, modifier = modifier) { pressed ->
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = height)
                .graphicsLayer { alpha = if (enabled) 1f else 0.3f }
                .clip(shape)
                .background(
                    if (pressed) Brush.verticalGradient(listOf(SColor.ButtonPressedTop, SColor.ButtonPressedBottom))
                    else SolidColor(SColor.ButtonBg)
                )
                .border(0.7.dp, SColor.BorderLight, shape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                style = SType.Button.copy(
                    color = if (danger) SColor.Danger else SColor.TextTitle,
                ),
            )
        }
    }
}

/** 纯文字按钮。 */
@Composable
fun STextButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Text(
        text,
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(SShape.Control)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        style = SType.Button.copy(
            fontSize = 14.sp,
            color = when {
                !enabled -> SColor.TextDisabled
                danger -> SColor.Danger
                pressed -> SColor.BluePressed
                else -> SColor.BlueText
            },
        ),
    )
}

// ---------------------------------------------------------------- 开关

/**
 * 锤子开关：白色凹槽里一颗白色拨钮，另一侧露出一颗指示点。
 * 开时拨钮在右、左侧露蓝点；关时拨钮在左、右侧露灰点。可拖动，归位线性约 70ms。
 */
@Composable
fun SSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val trackWidthPx = with(androidx.compose.ui.platform.LocalDensity.current) { SDimen.SwitchWidth.toPx() }
    val knobPx = with(androidx.compose.ui.platform.LocalDensity.current) { SDimen.Knob.toPx() }
    val travel = (trackWidthPx - knobPx - 2 * 2f).coerceAtLeast(0f)
    val offset = remember { Animatable(if (checked) travel else 0f) }
    var dragging by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(checked) {
        if (dragging == 0f) {
            offset.animateTo(
                targetValue = if (checked) travel else 0f,
                animationSpec = tween(durationMillis = 70, easing = LinearEasing),
            )
        }
    }

    Box(
        modifier
            .size(SDimen.SwitchWidth, SDimen.SwitchHeight)
            .graphicsLayer { alpha = if (enabled) 1f else 0.75f }
            .clip(CircleShape)
            .background(SColor.SwitchTrack)
            .border(0.8.dp, SColor.Border, CircleShape)
            .pointerInput(enabled, travel) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragging = 1f },
                    onDragEnd = {
                        dragging = 0f
                        val on = offset.value > travel / 2f
                        scope.launch {
                            offset.animateTo(if (on) travel else 0f, tween(70, easing = LinearEasing))
                        }
                        if (on != checked) onCheckedChange(on)
                    },
                    onDragCancel = {
                        dragging = 0f
                        scope.launch { offset.animateTo(if (checked) travel else 0f, tween(70)) }
                    },
                ) { change, dragAmount ->
                    change.consume()
                    scope.launch {
                        offset.snapTo((offset.value + dragAmount).coerceIn(0f, travel))
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
            ) { onCheckedChange(!checked) }
            .drawBehind {
                val r = size.height / 2f
                // 指示点：开时在左露蓝点，关时在右露灰点。
                val dotRadius = 2.dp.toPx()
                val dotX = if (checked) r else size.width - r
                drawCircle(
                    color = if (checked) SColor.BlueTop else SColor.IconDisabled,
                    radius = dotRadius,
                    center = Offset(dotX, size.height / 2f),
                )
                // 内凹：上下两道极淡的暗边。
                drawRoundRect(
                    color = SColor.Border.copy(alpha = 0.35f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
                    size = Size(size.width, size.height),
                    style = Stroke(width = 1.dp.toPx()),
                )
            },
    ) {
        Box(
            Modifier
                .padding(start = 1.dp, top = 1.dp)
                .graphicsLayer { translationX = offset.value }
                .size(SDimen.Knob)
                .shadow(2.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.2f))
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(SColor.KnobTop, SColor.KnobBottom)))
                .border(0.8.dp, SColor.KnobBorder, CircleShape)
        )
    }
}

/** 列表行里使用的开关行（整行可点）。 */
@Composable
fun SSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    showDivider: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Column(modifier.background(if (pressed) SColor.ListPressed else Color.Transparent)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SDimen.Row)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onClick = { onCheckedChange(!checked) },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = if (pressed) SType.RowTitlePressed else SType.RowTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.let {
                    Text(
                        it,
                        style = SType.RowSubtitle.copy(color = if (pressed) Color.White else SColor.TextSubtitle),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.padding(start = 12.dp)) { SSwitch(checked, onCheckedChange, enabled = enabled) }
        }
        if (showDivider) Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
    }
}

// ---------------------------------------------------------------- 分段控件

/** 紧凑分段选择；每段仍有独立的 48dp 热区与选中语义。 */
@Composable
fun SSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionModifier: (Int) -> Modifier = { Modifier },
) {
    Row(
        modifier.fillMaxWidth().clip(SShape.Control).background(SColor.SegmentBg).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            SPressable(
                onClick = { onSelect(index) }, enabled = enabled,
                modifier = Modifier.weight(1f).then(optionModifier(index)).semantics { this.selected = selected },
            ) { pressed ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(SShape.Segment)
                        .background(if (selected) SColor.Card else Color.Transparent)
                        .padding(horizontal = 2.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (pressed) SColor.BlueText else SColor.TextBody),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 空态 / 提示

@Composable
fun SEmptyState(
    title: String,
    description: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    actionIcon: ImageVector? = null,
    onLongAction: (() -> Unit)? = null,
    onLongActionLabel: String? = null,
    actionModifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (icon != null) {
            Box(
                Modifier.padding(bottom = 12.dp).size(76.dp)
                    .background(SColor.BlueTop.copy(alpha = 0.1f), RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = SColor.BlueText, modifier = Modifier.size(34.dp))
            }
        }
        Text(title, style = TextStyle(fontSize = 22.sp, color = SColor.TextBody, fontWeight = FontWeight.SemiBold))
        Text(description, style = SType.Hint.copy(fontSize = 13.sp), textAlign = TextAlign.Center)
        if (actionText != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            SPrimaryButton(actionText, Modifier.widthIn(max = 260.dp).then(actionModifier), icon = actionIcon,
                onLongClick = onLongAction, onLongClickLabel = onLongActionLabel, onClick = onAction)
        }
    }
}

/** 卡片上方的一行提示（迁移、隔离、断网），可选重试与关闭。 */
@Composable
fun SNotice(
    message: String,
    modifier: Modifier = Modifier,
    tone: NoticeTone = NoticeTone.Info,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val resources = LocalResources.current
    val bg = when (tone) {
        NoticeTone.Info -> SColor.NoticeBg
        NoticeTone.Warning -> SColor.ToastBg
    }
    val fg = when (tone) {
        NoticeTone.Info -> SColor.TextSubtitle
        NoticeTone.Warning -> SColor.ToastText
    }
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = SDimen.CardMargin + 4.dp, vertical = 6.dp)
            .clip(SShape.Control)
            .background(bg)
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f),
            style = SType.Hint.copy(color = fg, fontSize = 12.sp, lineHeight = 18.sp),
        )
        if (onRetry != null) {
            Text(
                resources.getString(R.string.settings_screen_retry),
                modifier = Modifier
                    .clip(SShape.Small)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRetry,
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                style = SType.Button.copy(fontSize = 12.sp, color = SColor.BlueText),
            )
        }
        if (onDismiss != null) {
            Text(
                resources.getString(R.string.web_view_screen_close),
                modifier = Modifier
                    .clip(SShape.Small)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                style = SType.Button.copy(fontSize = 12.sp, color = SColor.TextSubtitle),
            )
        }
    }
}

enum class NoticeTone { Info, Warning }

// ---------------------------------------------------------------- Toast

/**
 * 暖黄 Toast：圆角 6、离底 64dp。
 * 支持 Snackbar 的操作按钮（如保存后的「打开」）：有 action 时停留 10s，
 * 无 action 时 4s，Indefinite 用于下载中这类需要一直显示的状态。
 */
@Composable
fun SToastHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    bottomPadding: androidx.compose.ui.unit.Dp = 64.dp,
) {
    val data = hostState.currentSnackbarData
    LaunchedEffect(data) {
        val current = data ?: return@LaunchedEffect
        when (current.visuals.duration) {
            SnackbarDuration.Indefinite -> return@LaunchedEffect
            SnackbarDuration.Long -> delay(10_000)
            SnackbarDuration.Short -> delay(4_000)
        }
        current.dismiss()
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        data?.let { current ->
            Row(
                Modifier
                    .padding(bottom = bottomPadding)
                    .widthIn(max = 360.dp)
                    .padding(horizontal = 24.dp)
                    .clip(SShape.Control)
                    .background(Brush.verticalGradient(listOf(SColor.ToastBg, SColor.ToastBgEnd)))
                    .border(0.4.dp, SColor.ToastBorder, SShape.Control)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    current.visuals.message,
                    style = SType.Toast,
                    modifier = Modifier.weight(1f),
                )
                val actionLabel = current.visuals.actionLabel
                if (!actionLabel.isNullOrBlank()) {
                    Box(
                        Modifier
                            .padding(start = 12.dp)
                            .clip(SShape.Small)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { current.performAction() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text(
                            actionLabel,
                            style = SType.Toast.copy(
                                color = SColor.BlueText,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 对话框

/**
 * 锤子对话框：宽 368dp、圆角 12、标题 18sp 居中、按钮区 54dp，
 * 主操作在最右。危险操作用红字。
 */
@Composable
fun SDialog(
    title: String,
    body: String? = null,
    confirmText: String,
    dismissText: String? = null,
    neutralText: String? = null,
    neutralDanger: Boolean = false,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onNeutral: (() -> Unit)? = null,
    confirmTag: String? = null,
    dismissTag: String? = null,
    neutralTag: String? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                // 368dp 是规范宽度；窄屏上按可用宽度收缩，两侧始终留白。
                .padding(horizontal = 32.dp)
                .fillMaxWidth()
                .widthIn(max = SDimen.DialogWidth)
                .clip(SShape.Dialog)
                .background(SColor.Card)
                .border(0.8.dp, SColor.Border, SShape.Dialog),
        ) {
            Box(
                Modifier.fillMaxWidth().height(48.dp).background(SColor.DialogHeader),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    title,
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    style = SType.DialogTitle,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.DialogLine))
            if (body != null || content != null) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (body != null) Text(body, style = SType.DialogBody)
                    content?.invoke(this)
                }
                Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.DialogLine))
            }
            // 规范支持 1–3 个动作：取消在左、返回/不保存在中、主操作在最右。
            Row(Modifier.fillMaxWidth().height(SDimen.DialogAction)) {
                if (dismissText != null) {
                    DialogActionCell(
                        dismissText,
                        Modifier.weight(1f).then(if (dismissTag == null) Modifier else Modifier.testTag(dismissTag)),
                        primary = false,
                        onClick = onDismiss,
                    )
                    Box(Modifier.width(0.8.dp).fillMaxHeight().background(SColor.DialogLine))
                }
                if (neutralText != null && onNeutral != null) {
                    DialogActionCell(
                        neutralText,
                        Modifier.weight(1f).then(if (neutralTag == null) Modifier else Modifier.testTag(neutralTag)),
                        primary = false,
                        danger = neutralDanger,
                        onClick = onNeutral,
                    )
                    Box(Modifier.width(0.8.dp).fillMaxHeight().background(SColor.DialogLine))
                }
                DialogActionCell(
                    confirmText,
                    Modifier.weight(1f).then(if (confirmTag == null) Modifier else Modifier.testTag(confirmTag)),
                    primary = true,
                    danger = destructive,
                    onClick = onConfirm,
                )
            }
        }
    }
}

@Composable
private fun DialogActionCell(
    text: String,
    modifier: Modifier,
    primary: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier
            .fillMaxHeight()
            .heightIn(min = SDimen.DialogAction)
            .background(if (pressed) SColor.ActionPressed else SColor.ActionBg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = SType.DialogAction.copy(
                color = when {
                    danger -> SColor.Danger
                    primary -> SColor.BlueText
                    else -> SColor.TextTitle
                },
            ),
        )
    }
}
// ---------------------------------------------------------------- 卡片内原子件

/** 卡片内分隔线：全宽 0.8dp `#F2F2F2`。 */
@Composable
fun SDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
}

/**
 * 卡片内的说明文字：12dp 水平内边距，正文 12sp；[danger] 用红色。
 * 之前 BindScreen/SettingsScreen 各写了一份几乎相同的私有组件，已合并到这里。
 */
@Composable
fun SCardParagraph(text: String, modifier: Modifier = Modifier, danger: Boolean = false) {
    Text(
        text,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        style = SType.Hint.copy(
            color = if (danger) SColor.Danger else SColor.CardParagraph,
            lineHeight = 18.sp,
        ),
    )
}

/** 卡片内小标题：13sp 半粗，与卡片外的 `SSectionTitle` 区分层级。 */
@Composable
fun SCardSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp),
        style = SType.Hint.copy(fontSize = 13.sp, color = SColor.TextTitle, fontWeight = FontWeight.SemiBold),
    )
}

/** 卡片内的内容区块：12dp 水平内边距（字段、说明、按钮共用同一容器）。 */
@Composable
fun SCardBlock(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp), content = content)
}

/** 卡片内按钮区：12dp 内边距 + 8dp 纵向间距。 */
@Composable
fun SCardActions(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * 键值行：诊断信息这类长值不能走 `SListRow.detail` 的单行省略，
 * 值改为可折行并右对齐，标签保持单行。
 */
@Composable
fun SKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = SColor.TextSubtitle,
    showDivider: Boolean = true,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SDimen.Row)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = SType.RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                value,
                style = SType.Hint.copy(color = valueColor, textAlign = TextAlign.End),
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                textAlign = TextAlign.End,
            )
        }
        if (showDivider) SDivider()
    }
}

/**
 * 底部等宽按钮栏：取消 + 主操作对分；两个按钮同高同圆角，
 * 主按钮只靠蓝色渐变与字重区分。
 */
@Composable
fun SButtonBar(
    primaryText: String,
    onPrimary: () -> Unit,
    secondaryText: String,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
    primaryTag: String? = null,
    primaryEnabled: Boolean = true,
    secondaryEnabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = SDimen.CardMargin, end = SDimen.CardMargin, top = 6.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(SDimen.CardMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 相邻两个按钮必须完全同规格：同高、同宽、同圆角、同字号。
        // 之前主按钮显式传了 54dp 而次按钮默认 60dp，视觉上差 6dp。
        SSecondaryButton(
            secondaryText,
            modifier = Modifier.weight(1f),
            enabled = secondaryEnabled,
            height = SDimen.BigButton,
            onClick = onSecondary,
        )
        SPrimaryButton(
            primaryText,
            modifier = if (primaryTag == null) Modifier.weight(1f) else Modifier.weight(1f).testTag(primaryTag),
            enabled = primaryEnabled,
            height = SDimen.BigButton,
            onClick = onPrimary,
        )
    }
}

/** 主题色选择行：左侧色块 + 名称，选中时右侧显示对勾。 */
@Composable
fun SAccentRow(
    label: String,
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SDimen.Row)
                .background(if (pressed) SColor.ActionBg else Color.Transparent)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(0.8.dp, SColor.Border, CircleShape),
            )
            Text(
                label,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
                style = SType.RowTitle,
            )
            if (selected) {
                Text("✓", style = SType.RowTitle.copy(color = SColor.BlueTop, fontWeight = FontWeight.Bold))
            }
        }
        if (showDivider) SDivider()
    }
}

// ---------------------------------------------------------------- 表单

/**
 * 输入框：白底、圆角 6、0.8dp 描边，聚焦时描边变蓝；标签在输入区上方。
 * 不用 Material 的 OutlinedTextField——它的浮动标签与容器高度不符合这套规范。
 *
 * 对齐实现：placeholder 与 BasicTextField 通过 decorationBox 放在同一个节点、
 * 共用同一个 TextStyle，基线天然重合；垂直 padding 由容器统一提供，
 * 输入控件本身不再加 padding，避免两边不一致导致 placeholder 偏移。
 */
@Composable
fun STextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    isError: Boolean = false,
    supportingText: String? = null,
    inputModifier: Modifier = Modifier,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions.Default,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation =
        androidx.compose.ui.text.input.VisualTransformation.None,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor = when {
        isError -> SColor.Danger
        focused -> SColor.BlueTop
        else -> SColor.Border
    }
    // 输入文本与占位符必须共用同一份样式：Text 会合并 LocalTextStyle 而
    // BasicTextField 不会，行盒高度与字距一旦不同，基线就对不上。
    val fieldStyle = SType.RowTitle.copy(lineHeight = 20.sp, letterSpacing = 0.sp)
    Column(modifier.fillMaxWidth()) {
        Text(
            label,
            style = SType.Hint.copy(fontSize = 13.sp, color = SColor.TextSubtitle),
            modifier = Modifier.padding(bottom = 6.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .clip(SShape.Control)
                .background(if (enabled) SColor.FieldBg else SColor.FieldDisabled)
                .border(0.8.dp, borderColor, SShape.Control)
                .heightIn(min = SDimen.Control)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                androidx.compose.foundation.text.BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    singleLine = singleLine,
                    minLines = minLines,
                    textStyle = fieldStyle.copy(
                        color = if (enabled) SColor.TextBody else SColor.TextDisabled,
                    ),
                    cursorBrush = SolidColor(SColor.BlueTop),
                    keyboardOptions = keyboardOptions,
                    visualTransformation = visualTransformation,
                    modifier = inputModifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth()) {
                            if (value.isEmpty() && placeholder != null) {
                                Text(
                                    placeholder,
                                    style = fieldStyle.copy(color = SColor.Placeholder),
                                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
            trailing?.let { Box(Modifier.padding(start = 8.dp)) { it() } }
        }
        if (supportingText != null) {
            Text(
                supportingText,
                style = SType.Hint.copy(color = if (isError) SColor.Danger else SColor.TextSecondary),
                modifier = Modifier.padding(top = 6.dp, start = 2.dp),
            )
        }
    }
}

/** 勾选圈：22dp 圆，选中变蓝并显示白色对勾。 */
@Composable
fun SCheckCircle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(44.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Checkbox,
                onClick = { onCheckedChange(!checked) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) SColor.BlueTop else SColor.CheckBg)
                .border(0.8.dp, if (checked) SColor.BlueStroke else SColor.Border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Text("✓", style = TextStyle(fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Bold))
            }
        }
    }
}

/** 勾选行：整行可点，勾选圈在右。 */
@Composable
fun SCheckRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    showDivider: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Column {
        Row(
            modifier
                .fillMaxWidth()
                .background(if (pressed) SColor.ListPressed else Color.Transparent)
                .heightIn(min = SDimen.Row)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onClick = { onCheckedChange(!checked) },
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    style = if (pressed) SType.RowTitlePressed else SType.RowTitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.let {
                    Text(
                        it,
                        style = SType.RowSubtitle.copy(color = if (pressed) Color.White else SColor.TextSubtitle),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SCheckCircle(checked, onCheckedChange, enabled = enabled)
        }
        if (showDivider) Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
    }
}

// ---------------------------------------------------------------- 弹出菜单

/**
 * 锤子弹出菜单：白底、圆角 6、0.8dp 描边、行高 42dp、14sp 正文；
 * 危险项用红字，前面可加一条 0.8dp 分隔线。
 *
 * 锚点规则：调用方必须把它和触发按钮放在**同一个** `Box` 里——DropdownMenu
 * 用父节点左上角做锚点，放到行外层会从行左侧弹出来。
 */
@Composable
fun SMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier
            .clip(shape)
            .background(SColor.Card)
            .border(0.8.dp, SColor.Border, shape),
        shape = shape,
        containerColor = SColor.Card,
        tonalElevation = 0.dp,
        shadowElevation = 2.dp,
    ) {
        content()
    }
}

/**
 * 弹出菜单的一行：42dp、14sp，按下变浅灰，没有任何水波纹。
 *
 * [supportingText] 非空时显示副文案（如当前版本、任务阶段、错误摘要），
 * 行高保持至少 42dp，主文案与副文案各最多两行，避免长版本名/错误撑破菜单。
 */
@Composable
fun SMenuItem(
    text: String,
    supportingText: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    tag: String? = null,
    supportingTag: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val mainColor = when {
        !enabled -> SColor.TextDisabled
        danger -> SColor.Danger
        else -> SColor.TextBody
    }
    Box(
        Modifier
            .width(220.dp)
            .heightIn(min = 42.dp)
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
            .background(if (pressed) SColor.ActionBg else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = if (supportingText == null) 0.dp else 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (supportingText == null) {
            Text(
                text,
                style = SType.RowTitle.copy(fontSize = 14.sp, color = mainColor),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text,
                    style = SType.RowTitle.copy(fontSize = 14.sp, color = mainColor),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    supportingText,
                    style = SType.Hint.copy(
                        fontSize = 11.sp,
                        color = if (enabled) SColor.TextSubtitle else SColor.TextDisabled,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (supportingTag == null) Modifier else Modifier.testTag(supportingTag),
                )
            }
        }
    }
}

/** 弹出菜单里危险项之前的分隔线。 */
@Composable
fun SMenuDivider() {
    Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
}

/** 供单测使用：把系统主色推导成强调色梯度后读取关键值。 */
internal fun deriveSystemAccentForTest(primary: Color, dark: Boolean): List<Color> {
    val palette = SmartisanPalettes.build(dark, SmartisanAccent.System, primary)
    return listOf(palette.blueTop, palette.blueBottom, palette.blueStroke, palette.blueText)
}
