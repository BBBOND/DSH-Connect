package com.bbbond.dshapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.bbbond.dshapp.R
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.store.MigrationIssue
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.UrlNormalizer
import com.bbbond.dshapp.ui.smartisan.SAppBar
import com.bbbond.dshapp.ui.smartisan.SAppBarText
import com.bbbond.dshapp.ui.smartisan.SBarIcon
import com.bbbond.dshapp.ui.smartisan.SMenu
import com.bbbond.dshapp.ui.smartisan.SMenuDivider
import com.bbbond.dshapp.ui.smartisan.SMenuItem
import com.bbbond.dshapp.ui.smartisan.SCard
import com.bbbond.dshapp.ui.smartisan.SChevron
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SDialog
import com.bbbond.dshapp.ui.smartisan.SEmptyState
import com.bbbond.dshapp.ui.smartisan.SNotice
import com.bbbond.dshapp.ui.smartisan.SPage
import com.bbbond.dshapp.ui.smartisan.SPrimaryButton
import com.bbbond.dshapp.ui.smartisan.SSecondaryButton
import com.bbbond.dshapp.ui.smartisan.SPressable
import com.bbbond.dshapp.ui.smartisan.SSectionTitle
import com.bbbond.dshapp.ui.smartisan.SType
import com.bbbond.dshapp.ui.smartisan.SToastHost
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 连接主页（Connections Home）：
 * - 窄窗 / 短窗：沿用卡片网格，单击打开、长按管理；
 * - 宽窗：左侧连接列表 + 右侧详情，点击行只选中，详情里的「打开」才进入工作台；
 * - 分离式纵向折痕：按真实折痕带把左右物理区分成两栏，两侧各留 12dp，不跨折痕；
 * - 分离式横向折痕：宽度足够时左列表全高 + 右详情避开折痕较高一侧；空间不足时整体落在较高一侧，不跨折痕。
 *
 * 布局判定全部由纯函数 [resolveHomeLayout] 完成；本文件只负责把 dp 计划映射到 Compose。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ProfileListScreen(
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository.get(context) }
    val state by repo.state.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // 只保存连接 id：即使进程/配置重建，确认对话框也能按最新数据重新解析，不会保存过期快照。
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingClearSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var migrationIssue by remember { mutableStateOf<MigrationIssue?>(repo.lastMigrationIssue) }
    val fold = rememberFoldInfo()
    val foldSpan = rememberHomeFoldSpan(fold)
    val multiProfile = remember { WebViewSessions.supportsMultiProfile(context) }
    val isolationNotice = remember(state.profiles, multiProfile) {
        state.profiles.firstNotNullOfOrNull { WebViewSessions.limitationNotice(state.profiles, it, multiProfile) }
    }
    // 双栏选中项跨旋转/进程重建保留；默认连接作为初始选中。
    var selectedProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val gridState = rememberLazyListState()
    val sidebarState = rememberLazyListState()
    val orderedProfiles = state.orderedProfiles
    val profileIds = state.profiles.map { it.id }
    LaunchedEffect(profileIds, state.defaultProfileId) {
        val current = selectedProfileId
        if (current == null || profileIds.none { it == current }) {
            selectedProfileId = state.defaultProfileId?.takeIf { it in profileIds } ?: profileIds.firstOrNull()
        }
    }

    fun changeDefault(id: String) {
        if (!repo.setDefault(id)) {
            scope.launch { snackbar.showSnackbar("设置默认失败：${repo.lastWriteError?.message ?: "存储错误"}，未更改") }
        }
    }

    fun copyAddress(profile: ConnectionProfile) {
        val address = UrlNormalizer.displayAddress(profile.baseUrl)
        if (address == null) {
            scope.launch { snackbar.showSnackbar("地址无效，请编辑连接") }
            return
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("DSH Web 地址", address))
    }

    val retryMigration: () -> Unit = {
        repo.reload()
        migrationIssue = repo.lastMigrationIssue
        if (migrationIssue == null) {
            scope.launch { snackbar.showSnackbar("已重新读取连接数据") }
        } else {
            scope.launch { snackbar.showSnackbar("迁移问题仍存在；旧数据未删除，可稍后重试") }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 这里是完整窗口坐标（edge-to-edge），与 FoldInfo 的 windowWidthPx/HeightPx 同源。
        val fontScale = LocalDensity.current.fontScale
        val layout = remember(maxWidth, maxHeight, foldSpan, fontScale) {
            resolveHomeLayout(maxWidth.value, maxHeight.value, foldSpan, fontScale)
        }
        SPage(modifier = Modifier.fillMaxSize().homeContentInsets(layout)) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                // 纵向折痕双栏时顶部栏会横跨铰链，改由侧栏顶部承载标题与设置入口。
                if (layout.mode != HomeLayoutMode.FoldDualPane) {
                    SAppBar(
                        title = stringResource(R.string.app_name),
                        actions = {
                            SBarIcon(contentDescription = "设置", onClick = onSettings) {
                                Icon(
                                    Icons.Default.Settings,
                                    contentDescription = null,
                                    tint = SColor.TextTitle,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        },
                    )
                }
                Box(Modifier.weight(1f)) {
                    if (layout.isDualPane) {
                        ConnectionHomeDualPane(
                            layout = layout,
                            profiles = orderedProfiles,
                            defaultProfileId = state.defaultProfileId,
                            selectedProfileId = selectedProfileId,
                            sidebarState = sidebarState,
                            migrationIssue = migrationIssue,
                            isolationNotice = isolationNotice,
                            onSelect = { selected -> selectedProfileId = selected },
                            onOpen = onOpen,
                            onEdit = onEdit,
                            onCopyAddress = ::copyAddress,
                            onToggleFavorite = { profile ->
                                if (!repo.toggleFavorite(profile.id)) {
                                    scope.launch { snackbar.showSnackbar("收藏状态保存失败，未更改") }
                                }
                            },
                            onSetDefault = { profile ->
                                if (state.defaultProfileId == profile.id) {
                                    if (!repo.clearDefault()) scope.launch { snackbar.showSnackbar("取消默认失败，未更改") }
                                } else changeDefault(profile.id)
                            },
                            onClearSession = { profile -> pendingClearSessionId = profile.id },
                            onDelete = { profile -> pendingDeleteId = profile.id },
                            onRetryMigration = retryMigration,
                            onDismissMigration = { migrationIssue = null },
                            onSettings = onSettings,
                        )
                    } else {
                        // 通栏列表：行高 60dp，分隔线缩进 12dp，分组首尾行圆角。
                        LazyColumn(
                            state = gridState,
                            modifier = Modifier.fillMaxSize().testTag("profile_grid"),
                            contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp),
                        ) {
                            if (orderedProfiles.isEmpty()) {
                                item {
                                    SEmptyState(
                                        title = "还没有连接",
                                        description = "添加一个 DSH Web 地址，或扫描终端打印的启动二维码。",
                                        actionText = "添加连接",
                                        onAction = onAdd,
                                    )
                                }
                            }
                            migrationIssue?.let { issue ->
                                item {
                                    SNotice(
                                        message = issue.message ?: "旧加密库迁移未完成，当前连接数据仍可使用。",
                                        onRetry = retryMigration,
                                        onDismiss = { migrationIssue = null },
                                    )
                                }
                            }
                            isolationNotice?.let { notice ->
                                item { SNotice(notice) }
                            }
                            if (orderedProfiles.isNotEmpty()) {
                                item { SSectionTitle("已保存连接") }
                                itemsIndexed(orderedProfiles, key = { _, profile -> profile.id }) { index, profile ->
                                    ConnectionRow(
                                        profile = profile,
                                        isDefault = state.defaultProfileId == profile.id,
                                        isFirst = index == 0,
                                        isLast = index == orderedProfiles.lastIndex,
                                        onOpen = { onOpen(profile.id) },
                                        onEdit = { onEdit(profile.id) },
                                        onCopyAddress = { copyAddress(profile) },
                                        onToggleFavorite = {
                                            if (!repo.toggleFavorite(profile.id)) {
                                                scope.launch { snackbar.showSnackbar("收藏状态保存失败，未更改") }
                                            }
                                        },
                                        onSetDefault = {
                                            if (state.defaultProfileId == profile.id) {
                                                if (!repo.clearDefault()) scope.launch { snackbar.showSnackbar("取消默认失败，未更改") }
                                            } else changeDefault(profile.id)
                                        },
                                        onClearSession = { pendingClearSessionId = profile.id },
                                        onDelete = { pendingDeleteId = profile.id },
                                    )
                                }
                                item { AddConnectionRow(onAdd) }
                            }
                        }
                    }
                    SToastHost(snackbar)
                }
            }
        }
    }

    val pendingClearSession = state.profiles.firstOrNull { it.id == pendingClearSessionId }
    pendingClearSession?.let { target ->
        if (!multiProfile) {
            // 共享 WebView 存储无法只清理一个 Origin：直接说明范围，不执行会误伤同主机连接的操作。
            SDialog(
                title = "无法只清除此连接",
                body = "当前设备的 System WebView 共享 Cookie 存储，无法只针对一个连接清理登录状态。" +
                    "强制清理会同时退出同主机（不同端口）的其他连接。" +
                    "如果确认要退出全部登录，请使用设置中的“清除所有网页数据”。",
                confirmText = "打开设置",
                dismissText = "取消",
                onConfirm = { pendingClearSessionId = null; onSettings() },
                onDismiss = { pendingClearSessionId = null },
            )
        } else {
            SDialog(
                title = "清除此连接的登录状态？",
                body = "只清理「${target.name}」自己的独立 WebView 配置（Cookie / 站点存储 / IndexedDB），" +
                    "不会影响其他连接。连接配置保留。",
                confirmText = "清除",
                dismissText = "取消",
                destructive = true,
                onConfirm = {
                    pendingClearSessionId = null
                    val cleared = WebViewSessions.clearProfile(context, target.id, target.baseUrl)
                    scope.launch {
                        snackbar.showSnackbar(
                            if (cleared) "已清除「${target.name}」的登录状态；连接配置保留"
                            else "无法自动清理该连接的网页数据，可在设置中手动处理",
                        )
                    }
                },
                onDismiss = { pendingClearSessionId = null },
            )
        }
    }

    val pendingDelete = state.profiles.firstOrNull { it.id == pendingDeleteId }
    pendingDelete?.let { target ->
        SDialog(
            title = "删除连接？",
            body = "只移除「${target.name}」的配置与本应用保存的该连接凭据。" +
                if (multiProfile) {
                    "本设备支持独立 WebView 配置，会同时清理该连接自己的网页数据，其他连接不受影响。"
                } else {
                    "本设备共享 WebView 存储，为避免误伤同主机的其他连接，删除时保留全部网页 Cookie 与站点数据；如需清除登录，请在该连接菜单或设置中明确操作。"
                },
            confirmText = "删除",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                pendingDeleteId = null
                if (!repo.remove(target.id)) {
                    scope.launch { snackbar.showSnackbar("删除失败：${repo.lastWriteError?.message ?: "存储错误"}，配置保留") }
                } else {
                    val cleared = WebViewSessions.deleteProfileData(context, target.id, target.baseUrl)
                    scope.launch {
                        snackbar.showSnackbar(
                            when {
                                !multiProfile ->
                                    "配置已删除；共享网页数据未清理，如需清登录请在设置或该连接菜单明确操作"
                                cleared -> "已删除「${target.name}」及其独立 WebView 数据"
                                else -> "已删除「${target.name}」的配置；独立 WebView 数据未能完全清理，可在设置中手动处理"
                            },
                        )
                    }
                }
            },
            onDismiss = { pendingDeleteId = null },
        )
    }
}

/** 把纯函数给出的内容可用区换算为 Scaffold 的四边 padding，保证内容不跨折痕。 */
private fun Modifier.homeContentInsets(plan: HomeLayoutPlan): Modifier {
    val insets = plan.contentInsetsDp()
    if (insets.isZero) return this
    return padding(
        start = insets.leftDp.dp,
        top = insets.topDp.dp,
        end = insets.rightDp.dp,
        bottom = insets.bottomDp.dp,
    )
}

/**
 * 双栏主页：左侧只负责选中，右侧详情承担打开/编辑与全部管理动作。
 * 组件独立于仓库，便于仪器测试直接验证「点击行只选中、点详情打开才打开」。
 */
@Composable
fun ConnectionHomeDualPane(
    layout: HomeLayoutPlan,
    profiles: List<ConnectionProfile>,
    defaultProfileId: String?,
    selectedProfileId: String?,
    migrationIssue: MigrationIssue? = null,
    isolationNotice: String? = null,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onEdit: (String) -> Unit,
    onCopyAddress: (ConnectionProfile) -> Unit,
    onToggleFavorite: (ConnectionProfile) -> Unit,
    onSetDefault: (ConnectionProfile) -> Unit,
    onClearSession: (ConnectionProfile) -> Unit,
    onDelete: (ConnectionProfile) -> Unit,
    onRetryMigration: () -> Unit = {},
    onDismissMigration: () -> Unit = {},
    onSettings: () -> Unit = {},
    sidebarState: LazyListState = rememberLazyListState(),
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = layout.horizontalPaddingDp.dp,
                end = layout.horizontalPaddingDp.dp,
                top = 8.dp,
                bottom = 16.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(layout.columnGapDp.dp),
    ) {
        Column(Modifier.width(layout.sidebarWidthDp.dp).fillMaxHeight()) {
            if (layout.mode == HomeLayoutMode.FoldDualPane) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.app_name),
                        style = SType.RowTitle.copy(
                            fontSize = 17.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            color = SColor.TextTitle,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SBarIcon(contentDescription = "设置", onClick = onSettings, modifier = Modifier.testTag("sidebar_settings")) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = null,
                            tint = SColor.TextTitle,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Text(
                "已保存连接",
                style = SType.SectionTitle,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp).semantics { heading() },
            )
            if (profiles.isEmpty()) {
                Text(
                    "还没有连接，点击右下角「添加连接」开始。",
                    style = SType.Hint,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
            LazyColumn(
                state = sidebarState,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("profile_sidebar"),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listItems(profiles, key = { it.id }) { profile ->
                    ConnectionSidebarRow(
                        profile = profile,
                        isDefault = defaultProfileId == profile.id,
                        isSelected = selectedProfileId == profile.id,
                        onClick = { onSelect(profile.id) },
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .width(layout.detailWidthDp.dp)
                .fillMaxHeight()
                // 横向折痕时详情内容（含背景）只落在较高一侧；列表仍保持全高。
                .padding(top = layout.detailTopInsetDp.dp, bottom = layout.detailBottomInsetDp.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .background(SColor.Card)
                .border(0.8.dp, SColor.Border, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    // 底部留出 FAB 的高度，避免遮挡「删除」等管理动作。
                    .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MigrationNoticeCardHost(
                    migrationIssue = migrationIssue,
                    isolationNotice = isolationNotice,
                    onRetry = onRetryMigration,
                    onDismiss = onDismissMigration,
                )
                val selected = profiles.firstOrNull { it.id == selectedProfileId }
                    ?: profiles.firstOrNull { it.id == defaultProfileId }
                    ?: profiles.firstOrNull()
                if (selected == null) {
                    EmptyConnectionsCard()
                } else {
                    ConnectionDetailContent(
                        profile = selected,
                        isDefault = defaultProfileId == selected.id,
                        onOpen = { onOpen(selected.id) },
                        onEdit = { onEdit(selected.id) },
                        onCopyAddress = { onCopyAddress(selected) },
                        onToggleFavorite = { onToggleFavorite(selected) },
                        onSetDefault = { onSetDefault(selected) },
                        onClearSession = { onClearSession(selected) },
                        onDelete = { onDelete(selected) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MigrationNoticeCardHost(
    migrationIssue: MigrationIssue?,
    isolationNotice: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    migrationIssue?.let { issue ->
        SNotice(
            message = issue.message ?: "旧加密库迁移未完成，当前连接数据仍可使用。",
            onRetry = onRetry,
            onDismiss = onDismiss,
        )
    }
    isolationNotice?.let { SNotice(it) }
}

@Composable
private fun ConnectionSidebarRow(
    profile: ConnectionProfile,
    isDefault: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = when {
        pressed || isSelected -> SColor.ListPressed
        else -> Color.Transparent
    }
    val fg = if (pressed || isSelected) Color.White else Color.Unspecified
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
            .background(bg)
            .selectable(
                selected = isSelected,
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("sidebar_row_${profile.id}")
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides fg
        ) {
            Icon(
                if (profile.connectionMode == ConnectionMode.direct) Icons.Outlined.Public else Icons.Outlined.VpnKey,
                contentDescription = null,
                tint = if (pressed || isSelected) Color.White else SColor.IconGray,
                modifier = Modifier.size(18.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        profile.name,
                        style = SType.RowTitle.copy(
                            fontSize = 15.sp,
                            color = if (pressed || isSelected) Color.White else SColor.TextBody,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                    )
                    if (isDefault) {
                        Text(
                            "默认",
                            style = SType.Hint.copy(
                                fontSize = 11.sp,
                                color = if (pressed || isSelected) Color.White else SColor.TextSubtitle,
                            ),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
                Text(
                    UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
                    style = SType.Hint.copy(
                        fontSize = 11.sp,
                        color = if (pressed || isSelected) Color.White else SColor.TextSubtitle,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (profile.status == ProfileStatus.invalid) {
                    Text(
                        "需重新认证",
                        style = SType.Hint.copy(fontSize = 11.sp, color = if (pressed || isSelected) Color.White else SColor.Danger),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionDetailContent(
    profile: ConnectionProfile,
    isDefault: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onCopyAddress: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetDefault: () -> Unit,
    onClearSession: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                if (profile.connectionMode == ConnectionMode.direct) Icons.Outlined.Public else Icons.Outlined.VpnKey,
                contentDescription = null,
                tint = SColor.IconGray,
                modifier = Modifier.size(28.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        profile.name,
                        style = androidx.compose.ui.text.TextStyle(
                            fontSize = 20.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            color = SColor.TextBody,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isDefault) {
                        Text(
                            "默认",
                            style = SType.Hint.copy(fontSize = 11.sp, color = SColor.TextSubtitle),
                            modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = "默认启动连接" },
                        )
                    }
                }
                Text(modeLabel(profile.connectionMode), style = SType.Hint.copy(fontSize = 12.sp, color = SColor.BlueText))
            }
            SBarIcon(contentDescription = "复制地址", onClick = onCopyAddress, modifier = Modifier.testTag("detail_copy_address")) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = SColor.TextTitle, modifier = Modifier.size(20.dp))
            }
        }
        Text(
            UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
            style = SType.RowSubtitle.copy(fontSize = 13.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        profile.lastOpenedAt?.let {
            Text("上次访问 ${formatLastOpened(it)}", style = SType.Hint)
        }
        if (profile.status == ProfileStatus.invalid) {
            Text("需重新认证", style = SType.Hint.copy(color = SColor.Danger))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SPrimaryButton("打开", modifier = Modifier.weight(1f).testTag("detail_open"), onClick = onOpen)
            SSecondaryButton("编辑", modifier = Modifier.weight(1f).testTag("detail_edit"), onClick = onEdit)
        }
        Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
        Text("连接管理", style = SType.SectionTitle, modifier = Modifier.semantics { heading() })
        DetailAction(
            tag = "detail_default",
            label = if (isDefault) "取消默认" else "设为默认",
            tint = SColor.TextBody,
            onClick = onSetDefault,
        )
        DetailAction(
            tag = "detail_favorite",
            label = if (profile.favorite) "取消收藏" else "收藏",
            tint = SColor.TextBody,
            onClick = onToggleFavorite,
        )
        DetailAction(
            tag = "detail_clear_session",
            label = "清除此连接的登录状态",
            tint = SColor.TextBody,
            onClick = onClearSession,
        )
        DetailAction(
            tag = "detail_delete",
            label = "删除",
            tint = SColor.Danger,
            onClick = onDelete,
        )
        Text(
            "首次连接可能需要在 DSH Web 中完成登录",
            style = SType.Hint,
        )
    }
}

@Composable
private fun DetailAction(
    tag: String,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
            .background(if (pressed) SColor.ListPressed else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .testTag(tag)
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = SType.RowTitle.copy(
                fontSize = 15.sp,
                color = if (pressed) Color.White else tint,
            ),
        )
    }
}

@Composable
internal fun EmptyConnectionsCard() {
    SEmptyState(
        title = "还没有连接",
        description = "添加一个 DSH Web 地址，或扫描终端打印的启动二维码。",
    )
}

@Composable
internal fun ConnectionRow(
    profile: ConnectionProfile,
    isDefault: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onCopyAddress: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetDefault: () -> Unit,
    onClearSession: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = when {
        isFirst && isLast -> androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
        isFirst -> androidx.compose.foundation.shape.RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
        isLast -> androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp)
        else -> androidx.compose.ui.graphics.RectangleShape
    }
    val fg = if (pressed) Color.White else Color.Unspecified
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(shape)
            .background(if (pressed) SColor.ListPressed else SColor.Card)
            .drawBehind {
                // 分组卡片只画外轮廓：行与行之间由下一行的上边线承担，
                // 避免相邻两行各画一条边造成 1.6dp 的粗线。
                val stroke = 0.8.dp.toPx()
                val half = stroke / 2f
                val w = size.width
                val h = size.height
                drawLine(SColor.Border, Offset(half, 0f), Offset(half, h), stroke)
                drawLine(SColor.Border, Offset(w - half, 0f), Offset(w - half, h), stroke)
                if (!isFirst) drawLine(SColor.Border, Offset(0f, half), Offset(w, half), stroke)
                if (isLast) drawLine(SColor.Border, Offset(0f, h - half), Offset(w, h - half), stroke)
            },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClickLabel = "打开",
                    onLongClickLabel = "管理",
                    onClick = onOpen,
                    onLongClick = { menuOpen = true },
                )
                .testTag("profile_item_${profile.id}")
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 36dp 首字母圆牌：锤子列表的左侧图标位。
            Box(
                Modifier
                    .size(36.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(if (pressed) SColor.AvatarPressed else SColor.AvatarBg),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    profile.name.take(1).uppercase(),
                    style = androidx.compose.ui.text.TextStyle(
                        fontSize = 16.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        color = if (pressed) Color.White else SColor.TextSubtitle,
                    ),
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        profile.name,
                        style = if (pressed) SType.RowTitlePressed else SType.RowTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                    )
                    if (isDefault) {
                        Text(
                            "默认",
                            style = SType.Hint.copy(
                                fontSize = 11.sp,
                                color = if (pressed) Color.White else SColor.TextSubtitle,
                            ),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    profile.status.takeIf { it == ProfileStatus.invalid }?.let {
                        Text(
                            "需重新认证",
                            style = SType.Hint.copy(fontSize = 11.sp, color = if (pressed) Color.White else SColor.Danger),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
                Text(
                    UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
                    style = SType.RowSubtitle.copy(color = if (pressed) Color.White else SColor.TextSubtitle),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 菜单必须和触发它的按钮放进同一个 Box：DropdownMenu 用父节点左上角做锚点，
            // 放到行外层会让菜单从卡片左边弹出来。
            Box {
                SBarIcon(
                    contentDescription = "管理",
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("profile_menu_${profile.id}"),
                    size = 36.dp,
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = null,
                        tint = if (pressed) Color.White else SColor.Arrow,
                        modifier = Modifier.size(20.dp),
                    )
                }
                SMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    SMenuItem("打开", tag = "menu_open") { menuOpen = false; onOpen() }
                    SMenuItem("编辑", tag = "menu_edit") { menuOpen = false; onEdit() }
                    SMenuItem(if (isDefault) "取消默认" else "设为默认", tag = "menu_default") { menuOpen = false; onSetDefault() }
                    SMenuItem(if (profile.favorite) "取消收藏" else "收藏", tag = "menu_favorite") { menuOpen = false; onToggleFavorite() }
                    SMenuItem("复制地址", tag = "menu_copy") { menuOpen = false; onCopyAddress() }
                    SMenuItem("清除登录状态", tag = "menu_clear_session") { menuOpen = false; onClearSession() }
                    SMenuDivider()
                    SMenuItem("删除连接", danger = true, tag = "menu_delete") { menuOpen = false; onDelete() }
                }
            }
            Icon(
                Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = if (pressed) Color.White else SColor.Arrow,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 列表末尾的「添加连接」行：文字居中，不加图标，避免整组被图标顶偏。 */
@Composable
private fun AddConnectionRow(onAdd: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .background(SColor.Card)
            .border(0.8.dp, SColor.Border, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)),
    ) {
        SPressable(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { pressed ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .background(if (pressed) SColor.ListPressed else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "添加连接",
                    style = SType.RowTitle.copy(
                        fontSize = 15.sp,
                        color = if (pressed) Color.White else SColor.TextTitle,
                    ),
                )
            }
        }
    }
}

@Composable
private fun ProfileMenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tag: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Text(
                label,
                style = SType.RowTitle.copy(
                    fontSize = 14.sp,
                    color = if (danger) SColor.Danger else SColor.TextBody,
                ),
            )
        },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                tint = if (danger) SColor.Danger else SColor.IconGray,
                modifier = Modifier.size(20.dp),
            )
        },
        onClick = onClick,
        modifier = Modifier.heightIn(min = 42.dp).testTag(tag),
    )
}

private fun modeLabel(mode: ConnectionMode): String = when (mode) {
    ConnectionMode.direct -> "直连 HTTPS"
    ConnectionMode.tailscale -> "Tailscale"
    ConnectionMode.systemVpn -> "VPN"
}

private val lastOpenedFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val lastOpenedTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** 只展示本地时区的“最近访问”，不暴露 URL 或身份信息。 */
internal fun formatLastOpened(iso: String): String = runCatching {
    val instant = Instant.parse(iso)
    val local = instant.atZone(ZoneId.systemDefault())
    val today = java.time.LocalDate.now()
    if (local.toLocalDate() == today) "今天 ${local.format(lastOpenedTimeFormatter)}"
    else local.format(lastOpenedFormatter)
}.getOrDefault(iso.take(10))
