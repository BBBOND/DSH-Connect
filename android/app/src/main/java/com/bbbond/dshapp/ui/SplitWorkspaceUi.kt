package com.bbbond.dshapp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.LocalizedCaptureActivity
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.displayName
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.UrlNormalizer
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SDimen
import com.bbbond.dshapp.ui.smartisan.SPressable
import com.bbbond.dshapp.ui.smartisan.SShape
import com.bbbond.dshapp.ui.smartisan.SType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 分屏布局解（单位 px）。
 *
 * 基础比例（忽略安全区与间距）：主窗宽 75%、小窗宽 25%、小窗高 25%、主窗高 75%、
 * 顶部留白高 25%；三个小窗高度之和恰好等于主窗高度。实际渲染在此基础上去掉安全区与
 * 6dp 网格间距；WebView 仍按原始全屏视口渲染，再由容器等比缩放（不重排网页）。
 */
data class SplitLayoutPlan(
    /** 顶部 25% 留白：放运行中的连接列表。 */
    val topStrip: Rect,
    /** 右侧主窗：默认宽 75%、高 75%。 */
    val main: Rect,
    /** 左侧三个小窗槽位（自上而下）。 */
    val slots: List<Rect>,
    val viewportWidth: Int,
    val viewportHeight: Int,
)

fun resolveSplitLayout(
    width: Float,
    height: Float,
    insetLeft: Float = 0f,
    insetTop: Float = 0f,
    insetRight: Float = 0f,
    insetBottom: Float = 0f,
    gap: Float = 0f,
): SplitLayoutPlan {
    val w = width.coerceAtLeast(1f)
    val h = height.coerceAtLeast(1f)
    val g = gap.coerceAtLeast(0f)
    val left = insetLeft.coerceIn(0f, w / 2f)
    val right = insetRight.coerceIn(0f, w / 2f)
    val top = insetTop.coerceIn(0f, h / 2f)
    val bottom = insetBottom.coerceIn(0f, h / 2f)

    val band = h * 0.25f
    fun rect(l: Float, t: Float, r: Float, b: Float): Rect = Rect(l, t, max(l, r), max(t, b))

    // 顶部 25% 留白：减掉状态栏与网格间距。
    val topStrip = rect(
        left + g,
        top + g,
        w - right - g,
        band - g,
    )

    // 下方 75%：左右两列（1:3）按安全区与间距收缩后重新分配。
    val windowsTop = max(band, top + g)
    val windowsBottom = h - bottom - g
    val windowsHeight = (windowsBottom - windowsTop).coerceAtLeast(0f)
    val columnsWidth = (w - left - right - 3f * g).coerceAtLeast(0f)
    val leftWidth = columnsWidth / 4f
    val mainWidth = leftWidth * 3f
    val slotHeight = ((windowsHeight - 2f * g) / 3f).coerceAtLeast(0f)
    val slotsLeft = left + g
    val mainLeft = left + g + leftWidth + g

    val slots = (0 until 3).map { index ->
        val slotTop = windowsTop + index * (slotHeight + g)
        rect(slotsLeft, slotTop, slotsLeft + leftWidth, slotTop + slotHeight)
    }
    val main = rect(mainLeft, windowsTop, mainLeft + mainWidth, windowsBottom)
    return SplitLayoutPlan(
        topStrip = topStrip,
        main = main,
        slots = slots,
        viewportWidth = w.roundToInt(),
        viewportHeight = h.roundToInt(),
    )
}

/** 窗口在槽位中的等比缩放：取宽高缩放的较小值，保持网页原始宽高比不拉伸。 */
internal fun viewportScale(slotWidth: Float, slotHeight: Float, viewportWidth: Int, viewportHeight: Int): Float {
    val vw = viewportWidth.coerceAtLeast(1).toFloat()
    val vh = viewportHeight.coerceAtLeast(1).toFloat()
    return min(max(slotWidth, 0f) / vw, max(slotHeight, 0f) / vh)
}

/**
 * 将子内容按原始视口尺寸（[viewportWidth]×[viewportHeight]）测量，再以统一比例等比缩放并居中
 * 绘制到当前槽位。只影响原生绘制与命中变换，不修改网页 DOM/CSS/视口。
 */
private fun Modifier.workspaceViewport(viewportWidth: Int, viewportHeight: Int): Modifier = layout { measurable, constraints ->
    val vw = viewportWidth.coerceAtLeast(1)
    val vh = viewportHeight.coerceAtLeast(1)
    val slotWidth = constraints.maxWidth.coerceAtLeast(1)
    val slotHeight = constraints.maxHeight.coerceAtLeast(1)
    val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(vw, vh))
    val scale = viewportScale(slotWidth.toFloat(), slotHeight.toFloat(), vw, vh)
    val offsetX = ((slotWidth - vw * scale) / 2f).roundToInt()
    val offsetY = ((slotHeight - vh * scale) / 2f).roundToInt()
    layout(slotWidth, slotHeight) {
        placeable.placeWithLayer(offsetX, offsetY) {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }
    }
}

internal data class WorkspaceWindowModel(
    val profileId: String,
    val primary: Boolean,
    val slot: Int,
)

/**
 * WebView 的组合顺序只按 profileId 排序，与主窗/小窗角色、槽位无关：
 * 交换主窗、存进空槽、提升、全屏都只改几何参数，不改变组合顺序，避免窗口被重建/重载。
 */
internal fun workspaceCompositionOrder(models: List<WorkspaceWindowModel>): List<WorkspaceWindowModel> =
    models.sortedBy { it.profileId }

/**
 * 根级工作区容器：承载全屏单窗与分屏阵列，脱离单个 NavHost 页面存活。
 *
 * - 分屏运行时以 profileId 为稳定 key 常驻组合全部窗口；主窗/小窗只改目标矩形与缩放动画，
 *   因此切换主窗不销毁、不重建、不重载任何 WebView；
 * - [visible] 为 false 时（回到连接列表但分屏阵列仍在运行）整套容器移出屏幕并隐藏语义，
 *   但不再组合/销毁 WebView，列表上的状态条可随时返回；
 * - 小窗覆盖透明手势层：点击=与主窗交换，向左划出=移除；不向网页透传触摸。
 * - 主窗可以是连接主页（阵列 `primary == null`）：右侧主窗直接渲染真实的连接主页，
 *   其他窗口继续在小窗槽位里运行；点击小窗把该槽提升为主窗（槽位变空）。
 */
@Composable
internal fun WorkspaceHost(
    manager: WorkspaceManager,
    /** 与连接主页完全相同的顺序（state.orderedProfiles）；顶部运行列表也按此顺序展示全部连接。 */
    profiles: List<ConnectionProfile>,
    repo: ProfileRepository,
    visible: Boolean,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
    onEnterSplit: (String) -> Unit,
    onExitSplit: () -> Unit,
    onAddToSplit: (ConnectionProfile, Int?) -> Unit,
    /** 顶部列表/主窗主页里打开连接：进主窗，原主窗保留到空槽（零重载）。 */
    onOpenInMain: (ConnectionProfile) -> Unit,
    /** 点击空槽：把当前主窗存进该槽，主窗改显连接主页。 */
    onMovePrimaryToSlot: (Int) -> Unit,
    /** 点击已占用的小窗/已打开的顶部行：提升为主窗（主窗是 WebView 时交换）。 */
    onPromote: (String) -> Unit,
    /** 主窗连接主页里的入口。 */
    onAddConnection: () -> Unit,
    onEditConnection: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /** 组合期间分屏窗是否整体显示（WebView 客户端回调读取，非组合代码）。 */
    primaryActive: () -> Boolean,
    /** 组合期间分屏窗是否整体隐藏（离屏保活）。 */
    hostHidden: () -> Boolean,
    /** 远程更新完成提示的“重新加载工作区”：只重建该连接的 WebView，用户主动点击才触发。 */
    onReloadWorkspace: ((String) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // IME 不能计入分屏布局的安全区：键盘弹出时底边 inset 会变大，
    // 直接把主窗高度压小，整个窗口随即等比缩小。分屏下面只按系统栏/刘海留边。
    val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val insetLeft = insets.getLeft(density, layoutDirection)
    val insetTop = insets.getTop(density)
    val insetRight = insets.getRight(density, layoutDirection)
    val insetBottom = insets.getBottom(density)
    val gap = with(density) { 6.dp.roundToPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var pickerSlot by remember { mutableStateOf<Int?>(null) }

    val array = manager.array
    val splitRunning = manager.splitActive && array.windowCount > 0
    val splitShowing = splitRunning && manager.splitVisible
    // 分屏模式里键盘弹起时不让窗口重新排版/缩放；整体上移让出键盘空间。
    val imeBottom = WindowInsets.ime.getBottom(density)
    val splitPanByIme = if (splitShowing) imeBottom.coerceAtLeast(0) else 0
    /** 主窗显示连接主页（没有 WebView 主窗，窗口都在槽位里）。 */
    val mainIsHome = splitShowing && array.primary == null
    val models: List<WorkspaceWindowModel> = when {
        splitRunning -> {
            buildList {
                array.primary?.let { add(WorkspaceWindowModel(it.profileId, primary = true, slot = WORKSPACE_PRIMARY_SLOT)) }
                array.secondaries.sortedBy { it.slot }.forEach {
                    add(WorkspaceWindowModel(it.profileId, primary = false, slot = it.slot))
                }
            }.let(::workspaceCompositionOrder)
        }
        manager.fullscreenId != null -> listOf(WorkspaceWindowModel(manager.fullscreenId!!, primary = true, slot = WORKSPACE_PRIMARY_SLOT))
        else -> emptyList()
    }
    val plan = remember(size, insetLeft, insetTop, insetRight, insetBottom, gap) {
        resolveSplitLayout(
            width = size.width.toFloat(),
            height = size.height.toFloat(),
            insetLeft = insetLeft.toFloat(),
            insetTop = insetTop.toFloat(),
            insetRight = insetRight.toFloat(),
            insetBottom = insetBottom.toFloat(),
            gap = gap.toFloat(),
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .then(if (visible) Modifier else Modifier.clearAndSetSemantics {})
            .graphicsLayer {
                if (!visible) {
                    alpha = 0f
                    translationX = -10_000f
                }
            }
            // 用布局 offset（而不是缩放）把整个分屏页上推；child AndroidView 的坐标随之移动。
            .offset { IntOffset(0, -splitPanByIme) }
            .background(SColor.Page)
            .testTag("workspace_host"),
    ) {
        // 主窗为主页时没有活跃 WebView 的返回处理：分屏视图里返回 = 退出分屏（回连接主页）。
        // 声明在窗口之前，主窗是 WebView 时它自己的 BackHandler（后注册）优先处理网页历史。
        BackHandler(enabled = splitShowing && visible) { onExitSplit() }
        if (size.width > 0 && size.height > 0) {
            models.forEach { model ->
                val profile = profiles.firstOrNull { it.id == model.profileId }
                if (profile != null) {
                    key(model.profileId, manager.credentialVersion(model.profileId)) {
                        val fullscreenTarget = Rect(0f, 0f, size.width.toFloat(), size.height.toFloat())
                        // 非分屏且非主窗：移到屏幕左侧之外但保持原始视口大小，WebView 不重排、不销毁。
                        val parkedTarget = Rect(-2f * size.width, 0f, -size.width.toFloat(), size.height.toFloat())
                        val target = when {
                            splitShowing && model.primary -> plan.main
                            splitShowing -> plan.slots.getOrElse(model.slot) { plan.slots.last() }
                            model.primary -> fullscreenTarget
                            else -> parkedTarget
                        }
                        val animatedRect by animateRectAsState(
                            targetValue = target,
                            animationSpec = tween(durationMillis = 220),
                            label = "workspaceWindowRect",
                        )
                        val secondaryVisible = splitShowing && !model.primary
                        val parked = !splitShowing && !model.primary
                        // WebViewScreen 内部以 remember { WorkspaceState() } 持有实例；
                        // 该 Composable 的位置在组合树中由 key(profileId) 决定，swap 只改几何参数，
                        // 不会离开组合，因此 WebView 不销毁、不 reload。
                        WorkspaceWindow(
                            profile = profile,
                            profiles = profiles,
                            repo = repo,
                            rect = animatedRect,
                            viewportWidth = size.width,
                            viewportHeight = size.height,
                            primary = model.primary,
                            splitMode = splitShowing,
                            secondaryVisible = secondaryVisible,
                            hidden = !visible || parked,
                            pausedByMemory = manager.memoryTrimmed && secondaryVisible,
                            primaryActive = primaryActive,
                            hostHidden = hostHidden,
                            onRebind = onRebind,
                            onExit = onExit,
                            onEnterSplit = { onEnterSplit(profile.id) },
                            onExitSplit = onExitSplit,
                            onInactiveInteraction = { manager.reportInactiveInteraction() },
                            onSwapPrimary = { onPromote(profile.id) },
                            onRemoveSecondary = { manager.removeFromSplit(profile.id) },
                        )
                    }
                }
            }

            if (mainIsHome && visible) {
                // 右侧主窗 = 真实的 App 连接主页（不是占位/选择器）；点主页里的连接即打开进主窗，
                // 原主窗（若有）由 manager 保留到空槽。主页自身不显示“分屏运行中”状态条。
                val rect = plan.main
                val homeWidth = rect.width.roundToInt().coerceAtLeast(1)
                val homeHeight = rect.height.roundToInt().coerceAtLeast(1)
                key("split_main_home") {
                    Box(
                        Modifier
                            .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                            .size(with(density) { homeWidth.toDp() }, with(density) { homeHeight.toDp() })
                            .clip(RoundedCornerShape(6.dp))
                            .background(SColor.Page)
                            .testTag("split_main_home"),
                    ) {
                        // 主页也按与 WebView 相同的全屏基准尺寸测量，再等比缩放到主窗：
                        // 直接给 75% 宽度会让文字/按钮保持原 dp 尺寸，看起来被放大、拥挤。
                        Box(Modifier.fillMaxSize().workspaceViewport(size.width, size.height)) {
                            ProfileListScreen(
                                onAdd = onAddConnection,
                                onEdit = onEditConnection,
                                onOpen = { id ->
                                    profiles.firstOrNull { it.id == id }?.let(onOpenInMain)
                                },
                                onSettings = onOpenSettings,
                                onAddToSplit = { onAddToSplit(it, null) },
                                onSessionCleared = { manager.dropWindow(it) },
                                onReloadWorkspace = onReloadWorkspace,
                            )
                        }
                    }
                }
            }

            if (splitShowing && visible) {
                SplitChrome(
                    plan = plan,
                    array = array,
                    profiles = profiles,
                    memoryTrimmed = manager.memoryTrimmed,
                    onPromote = onPromote,
                    onOpenInMain = onOpenInMain,
                    onExitSplit = onExitSplit,
                    onEmptySlot = { slot ->
                        // 主窗是实时 WebView：直接存进这个空槽并把主窗换成连接主页（保持分屏可见）。
                        // 主窗已经是主页：空槽才弹选择器，把连接填进该槽。
                        if (manager.primaryId != null) {
                            onMovePrimaryToSlot(slot)
                        } else {
                            pickerSlot = slot
                        }
                    },
                )
            }
        }

        val pendingSlot = pickerSlot
        if (pendingSlot != null && splitShowing) {
            AddToSplitDialog(
                profiles = profiles,
                excluded = models.map { it.profileId }.toSet(),
                onDismiss = { pickerSlot = null },
                onPick = { profile ->
                    pickerSlot = null
                    onAddToSplit(profile, pendingSlot)
                },
            )
        }
    }
}

@Composable
private fun WorkspaceWindow(
    profile: ConnectionProfile,
    profiles: List<ConnectionProfile>,
    repo: ProfileRepository,
    rect: Rect,
    viewportWidth: Int,
    viewportHeight: Int,
    primary: Boolean,
    splitMode: Boolean,
    secondaryVisible: Boolean,
    hidden: Boolean,
    pausedByMemory: Boolean,
    primaryActive: () -> Boolean,
    hostHidden: () -> Boolean,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
    onEnterSplit: () -> Unit,
    onExitSplit: () -> Unit,
    onInactiveInteraction: () -> Unit,
    onSwapPrimary: () -> Unit,
    onRemoveSecondary: () -> Unit,
) {
    val density = LocalDensity.current
    val left = rect.left.roundToInt()
    val top = rect.top.roundToInt()
    val width = rect.width.roundToInt().coerceAtLeast(1)
    val height = rect.height.roundToInt().coerceAtLeast(1)
    val small = !primary
    var dragX by remember(profile.id, primary) { mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .offset { IntOffset(left, top) }
            .size(with(density) { width.toDp() }, with(density) { height.toDp() })
            .graphicsLayer {
                translationX = if (small) dragX else 0f
                if (hidden) alpha = 0f
            }
            .clip(if (small) shape else RectangleShape)
            .then(if (small && splitMode) Modifier.border(0.8.dp, SColor.Border, shape) else Modifier)
            .testTag(
                when {
                    small -> "split_secondary_${profile.id}"
                    splitMode -> "split_main_window"
                    else -> "workspace_fullscreen_window"
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .workspaceViewport(viewportWidth, viewportHeight),
        ) {
            WebViewScreen(
                profileId = profile.id,
                onRebind = onRebind,
                onExit = onExit,
                active = primary && primaryActive(),
                pausedByMemory = pausedByMemory,
                splitMode = splitMode,
                onEnterSplit = if (primary && !splitMode) onEnterSplit else null,
                onExitSplit = onExitSplit,
                onInactiveInteraction = onInactiveInteraction,
                hidden = hostHidden(),
                // 外层用了 Compose 的 graphicsLayer 缩放（保留网页全屏布局），
                // AndroidView 的原生触摸分发拿不到该缩放，需要把显示坐标除回原始视口坐标。
                renderScale = viewportScale(width.toFloat(), height.toFloat(), viewportWidth, viewportHeight),
            )
        }
        if (small && secondaryVisible && !hidden) {
            SecondaryWindowOverlay(
                profileId = profile.id,
                paused = pausedByMemory,
                onDragDelta = { dragX = (dragX + it).coerceIn(-480f, 0f) },
                onDragEnd = {
                    if (dragX <= -96f) onRemoveSecondary()
                    dragX = 0f
                },
                onTap = onSwapPrimary,
            )
        }
    }
}

/**
 * 小窗的透明覆盖层：吸收所有触摸（网页收不到点击、滚动、输入），
 * 点击 = 与主窗交换；向左划出 = 移除该小窗并释放槽位。
 */
@Composable
private fun SecondaryWindowOverlay(
    profileId: String,
    paused: Boolean,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onTap: () -> Unit,
) {
    val resources = LocalResources.current
    val dragDelta by rememberUpdatedState(onDragDelta)
    val dragEnd by rememberUpdatedState(onDragEnd)
    val tap by rememberUpdatedState(onTap)
    Box(
        Modifier
            .fillMaxSize()
            .background(if (paused) Color(0x55222222) else Color.Transparent)
            .testTag("split_overlay_$profileId")
            .semantics {
                contentDescription = resources.getString(R.string.workspace_split_window_overlay_description)
            }
            .pointerInput(profileId) {
                detectTapGestures(onTap = { tap() })
            }
            .pointerInput(profileId) {
                detectHorizontalDragGestures(
                    onDragEnd = { dragEnd() },
                    onDragCancel = { dragEnd() },
                ) { change, dragAmount ->
                    change.consume()
                    dragDelta(dragAmount)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (paused) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC1E1E1E))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .testTag("split_paused_$profileId"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Icons.Rounded.Pause,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    resources.getString(R.string.workspace_split_paused),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 分屏顶层装饰：顶部运行中连接列表 + 空槽“+”占位。全部在原生容器层。 */
@Composable
private fun SplitChrome(
    plan: SplitLayoutPlan,
    array: WorkspaceArray,
    profiles: List<ConnectionProfile>,
    memoryTrimmed: Boolean,
    onPromote: (String) -> Unit,
    onOpenInMain: (ConnectionProfile) -> Unit,
    onExitSplit: () -> Unit,
    onEmptySlot: (Int) -> Unit,
) {
    val density = LocalDensity.current
    val resources = LocalResources.current
    val strip = plan.topStrip
    val stripWidth = strip.width.roundToInt().coerceAtLeast(1)
    val stripHeight = strip.height.roundToInt().coerceAtLeast(1)
    Box(
        Modifier
            .offset { IntOffset(strip.left.roundToInt(), strip.top.roundToInt()) }
            .size(with(density) { stripWidth.toDp() }, with(density) { stripHeight.toDp() })
            .testTag("split_running_list"),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(10.dp))
                .background(SColor.Card)
                .border(0.8.dp, SColor.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    resources.getString(R.string.workspace_split_title),
                    style = SType.SectionTitle.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SColor.TextTitle),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("split_title"),
                )
                Text(
                    resources.getString(R.string.workspace_split_window_count, array.windowCount),
                    style = SType.Hint.copy(fontSize = 11.sp, color = SColor.TextSubtitle),
                    maxLines = 1,
                )
                SPressable(onClick = onExitSplit, modifier = Modifier.testTag("split_exit")) { pressed ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (pressed) SColor.ListPressed else Color.Transparent)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Text(
                            resources.getString(R.string.workspace_split_exit),
                            style = SType.Hint.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (pressed) Color.White else SColor.BlueText,
                            ),
                            maxLines = 1,
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // 顶部列表 = 【全部已保存连接】，顺序与连接主页完全一致（含未打开），不按是否已打开重排。
                // 已打开的窗口点击 = 提升为主窗；未打开的连接点击 = 打开进主窗（原主窗保留到空槽）。
                profiles.forEach { profile ->
                    val role = workspaceRowRole(array, profile.id)
                    val paused = memoryTrimmed && role == WorkspaceRowRole.Secondary
                    val isPrimaryModel = role == WorkspaceRowRole.Primary
                    val interaction = remember(profile.id) { MutableInteractionSource() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                            ) {
                                when (role) {
                                    WorkspaceRowRole.Primary -> Unit
                                    WorkspaceRowRole.Secondary -> onPromote(profile.id)
                                    WorkspaceRowRole.Closed -> onOpenInMain(profile)
                                }
                            }
                            .testTag("split_top_row_${profile.id}")
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (paused || role == WorkspaceRowRole.Closed) SColor.TextSecondary else SColor.BlueTop),
                        )
                        Text(
                            profile.displayName(true),
                            style = SType.RowTitle.copy(
                                fontSize = 13.sp,
                                color = if (isPrimaryModel) SColor.TextBody else SColor.TextTitle,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        // 只有已打开的窗口才显示角色；未打开的连接不得被标成“小窗”。
                        if (role != WorkspaceRowRole.Closed) {
                            Text(
                                resources.getString(
                                    if (paused) {
                                        R.string.workspace_split_paused
                                    } else if (isPrimaryModel) {
                                        R.string.workspace_split_role_primary
                                    } else {
                                        R.string.workspace_split_role_secondary
                                    },
                                ),
                                style = SType.Hint.copy(
                                    fontSize = 10.sp,
                                    color = if (isPrimaryModel) SColor.BlueText else SColor.TextSubtitle,
                                ),
                                maxLines = 1,
                                modifier = Modifier.testTag("split_top_row_role_${profile.id}"),
                            )
                        }
                    }
                }
            }
        }
    }

    val occupiedSlots = array.secondaries.map { it.slot }.toSet()
    for (slot in 0 until WORKSPACE_MAX_SECONDARIES) {
        if (slot in occupiedSlots) continue
        val rect = plan.slots[slot]
        val slotWidth = rect.width.roundToInt().coerceAtLeast(1)
        val slotHeight = rect.height.roundToInt().coerceAtLeast(1)
        Box(
            Modifier
                .offset { IntOffset(rect.left.roundToInt(), rect.top.roundToInt()) }
                .size(with(density) { slotWidth.toDp() }, with(density) { slotHeight.toDp() })
                .testTag("split_empty_slot_$slot"),
        ) {
            EmptySlotPlaceholder(onClick = { onEmptySlot(slot) })
        }
    }
}

@Composable
private fun EmptySlotPlaceholder(onClick: () -> Unit) {
    val resources = LocalResources.current
    val shape = RoundedCornerShape(6.dp)
    SPressable(onClick = onClick, modifier = Modifier.fillMaxSize()) { pressed ->
        Column(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(if (pressed) SColor.ListPressed.copy(alpha = 0.16f) else SColor.Card)
                .border(0.8.dp, SColor.Border, shape),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .border(0.8.dp, SColor.Border, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Add,
                    contentDescription = null,
                    tint = if (pressed) SColor.BluePressed else SColor.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                resources.getString(R.string.workspace_split_add_window),
                style = SType.Hint.copy(fontSize = 10.sp, color = if (pressed) SColor.BlueText else SColor.TextSubtitle),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 空槽“+”选择器：只列出可加入阵列的直连模式连接（VPN 门禁连接不在列表里）。 */
@Composable
private fun AddToSplitDialog(
    profiles: List<ConnectionProfile>,
    excluded: Set<String>,
    onDismiss: () -> Unit,
    onPick: (ConnectionProfile) -> Unit,
) {
    val resources = LocalResources.current
    val candidates = profiles.filter { it.connectionMode == ConnectionMode.direct && it.id !in excluded }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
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
                    resources.getString(R.string.workspace_split_add_title),
                    style = SType.DialogTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.DialogLine))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (candidates.isEmpty()) {
                    Text(
                        resources.getString(R.string.workspace_split_no_direct_connections),
                        style = SType.DialogBody,
                        modifier = Modifier.padding(12.dp).testTag("split_picker_empty"),
                    )
                } else {
                    candidates.forEach { profile ->
                        SPressable(
                            onClick = { onPick(profile) },
                            modifier = Modifier.fillMaxWidth().testTag("split_picker_${profile.id}"),
                        ) { pressed ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(SShape.Control)
                                    .background(if (pressed) SColor.ListPressed else SColor.Card)
                                    .border(0.8.dp, SColor.Border, SShape.Control)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    profile.displayName(true),
                                    style = SType.RowTitle.copy(
                                        fontSize = 15.sp,
                                        color = if (pressed) Color.White else SColor.TextBody,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.DialogLine))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(SDimen.DialogAction)
                    .background(SColor.ActionBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    resources.getString(R.string.web_view_screen_close),
                    style = SType.DialogAction,
                )
            }
        }
    }
}

/** 连接列表顶部的运行状态条：「分屏运行中 · N 个工作区」，点击回到分屏视图。 */
@Composable
internal fun SplitRunningBar(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    SPressable(onClick = onClick, modifier = modifier.fillMaxWidth().testTag("split_running_bar")) { pressed ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .clip(SShape.Card)
                .background(if (pressed) SColor.ListPressed else SColor.Card)
                .border(0.8.dp, SColor.Border, SShape.Card)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (pressed) Color.White else SColor.BlueTop),
            )
            Text(
                resources.getString(R.string.workspace_split_running_bar, count),
                style = SType.RowTitle.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (pressed) Color.White else SColor.TextBody,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = if (pressed) Color.White else SColor.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
