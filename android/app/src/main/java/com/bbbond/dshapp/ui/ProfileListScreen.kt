package com.bbbond.dshapp.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import com.bbbond.dshapp.R
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.store.MigrationIssue
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.UrlNormalizer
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
    val gridState = rememberLazyGridState()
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
        // 滚动时收起标题栏，把纵向空间让给列表；回到顶部立即恢复。
        val topBarScroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
        Scaffold(
            modifier = Modifier.fillMaxSize().homeContentInsets(layout)
                .nestedScroll(topBarScroll.nestedScrollConnection),
            containerColor = Color.Transparent,
            topBar = {
                // 纵向折痕双栏时，顶部栏会横跨铰链；改由侧栏顶部承载标题与设置入口。
                if (layout.mode != HomeLayoutMode.FoldDualPane) {
                    TopAppBar(
                        title = { Text(stringResource(R.string.app_name)) },
                        actions = {
                            IconButton(onClick = onSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.Settings, contentDescription = "设置")
                            }
                        },
                        // 静止时融进液态玻璃背景；滚动后由 M3 自动切换为不透明容器色。
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        scrollBehavior = topBarScroll,
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("添加连接") },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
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
                            } else {
                                changeDefault(profile.id)
                            }
                        },
                        onClearSession = { profile -> pendingClearSessionId = profile.id },
                        onDelete = { profile -> pendingDeleteId = profile.id },
                        onRetryMigration = retryMigration,
                        onDismissMigration = { migrationIssue = null },
                        onSettings = onSettings,
                    )
                } else {
                    // 自适应列数：按单卡最小可读宽度推列，折叠/平板/分屏自动得到合适列数。
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 320.dp),
                        state = gridState,
                        modifier = Modifier.fillMaxSize().testTag("profile_grid"),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (orderedProfiles.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyConnectionsCard()
                            }
                        }
                        migrationIssue?.let { issue ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                MigrationNoticeCard(
                                    message = issue.message ?: "旧加密库迁移未完成，当前连接数据仍可使用。",
                                    onRetry = retryMigration,
                                    onDismiss = { migrationIssue = null },
                                )
                            }
                        }
                        isolationNotice?.let { notice ->
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                IsolationNoticeCard(notice)
                            }
                        }
                        items(orderedProfiles, key = { it.id }) { profile ->
                            ConnectionCard(
                                profile = profile,
                                isDefault = state.defaultProfileId == profile.id,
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
                    }
                }
            }
        }
    }

    val pendingClearSession = state.profiles.firstOrNull { it.id == pendingClearSessionId }
    pendingClearSession?.let { target ->
        if (!multiProfile) {
            // 共享 WebView 存储无法只清理一个 Origin：直接说明范围，不执行会误伤同主机连接的操作。
            AlertDialog(
                onDismissRequest = { pendingClearSessionId = null },
                title = { Text("无法只清除此连接") },
                text = {
                    Text(
                        "当前设备的 System WebView 共享 Cookie 存储，无法只针对一个连接清理登录状态。" +
                            "强制清理会同时退出同主机（不同端口）的其他连接。" +
                            "如果确认要退出全部登录，请使用设置中的“清除所有网页数据”。",
                    )
                },
                confirmButton = {
                    TextButton(onClick = { pendingClearSessionId = null; onSettings() }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("打开设置")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingClearSessionId = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { pendingClearSessionId = null },
                title = { Text("清除此连接的登录状态？") },
                text = {
                    Text(
                        "只清理「${target.name}」自己的独立 WebView 配置（Cookie / 站点存储 / IndexedDB），" +
                            "不会影响其他连接。连接配置保留。",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingClearSessionId = null
                        val cleared = WebViewSessions.clearProfile(context, target.id, target.baseUrl)
                        scope.launch {
                            snackbar.showSnackbar(
                                if (cleared) "已清除「${target.name}」的登录状态；连接配置保留"
                                else "无法自动清理该连接的网页数据，可在设置中手动处理",
                            )
                        }
                    }, modifier = Modifier.heightIn(min = 48.dp)) { Text("清除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { TextButton(onClick = { pendingClearSessionId = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") } },
            )
        }
    }

    val pendingDelete = state.profiles.firstOrNull { it.id == pendingDeleteId }
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("删除连接？") },
            text = {
                Text(
                    "只移除「${target.name}」的配置与本应用保存的该连接凭据。" +
                        if (multiProfile) {
                            "本设备支持独立 WebView 配置，会同时清理该连接自己的网页数据，其他连接不受影响。"
                        } else {
                            "本设备共享 WebView 存储，为避免误伤同主机的其他连接，删除时保留全部网页 Cookie 与站点数据；如需清除登录，请在该连接菜单或设置中明确操作。"
                        },
                )
            },
            confirmButton = {
                TextButton(onClick = {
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
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDeleteId = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") } },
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
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = onSettings,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("sidebar_settings"),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                }
            }
            Text(
                "已保存连接",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp).semantics { heading() },
            )
            if (profiles.isEmpty()) {
                Text(
                    "还没有连接，点击右下角「添加连接」开始。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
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
                .clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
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
        MigrationNoticeCard(
            message = issue.message ?: "旧加密库迁移未完成，当前连接数据仍可使用。",
            onRetry = onRetry,
            onDismiss = onDismiss,
        )
    }
    isolationNotice?.let { notice -> IsolationNoticeCard(notice) }
}

@Composable
private fun ConnectionSidebarRow(
    profile: ConnectionProfile,
    isDefault: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(if (isSelected) colors.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
            .selectable(selected = isSelected, role = Role.Button, onClick = onClick)
            .testTag("sidebar_row_${profile.id}")
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            if (profile.connectionMode == ConnectionMode.direct) Icons.Outlined.Public else Icons.Outlined.VpnKey,
            contentDescription = null,
            tint = colors.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    profile.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                )
                if (isDefault) {
                    Text(
                        "默认",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.primary,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            Text(
                UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (profile.status == ProfileStatus.invalid) {
                Text("需重新认证", style = MaterialTheme.typography.labelSmall, color = colors.error)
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
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(
                if (profile.connectionMode == ConnectionMode.direct) Icons.Outlined.Public else Icons.Outlined.VpnKey,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(36.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        profile.name,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isDefault) {
                        Surface(
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            contentColor = colors.onPrimaryContainer,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .semantics { contentDescription = "默认启动连接" },
                        ) {
                            Text("默认", Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text(modeLabel(profile.connectionMode), style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
            IconButton(onClick = onCopyAddress, modifier = Modifier.size(48.dp).testTag("detail_copy_address")) {
                Icon(Icons.Default.ContentCopy, contentDescription = "复制地址")
            }
        }
        Text(
            UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        profile.lastOpenedAt?.let {
            Text("上次访问 ${formatLastOpened(it)}", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        if (profile.status == ProfileStatus.invalid) {
            Text("需重新认证", style = MaterialTheme.typography.labelMedium, color = colors.error)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onOpen,
                modifier = Modifier.heightIn(min = 48.dp).testTag("detail_open"),
            ) { Text("打开") }
            OutlinedButton(
                onClick = onEdit,
                modifier = Modifier.heightIn(min = 48.dp).testTag("detail_edit"),
            ) { Text("编辑") }
        }
        HorizontalDivider()
        Text("连接管理", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        DetailAction(
            tag = "detail_default",
            label = if (isDefault) "取消默认" else "设为默认",
            tint = colors.onSurface,
            onClick = onSetDefault,
        )
        DetailAction(
            tag = "detail_favorite",
            label = if (profile.favorite) "取消收藏" else "收藏",
            tint = colors.onSurface,
            onClick = onToggleFavorite,
        )
        DetailAction(
            tag = "detail_clear_session",
            label = "清除此连接的登录状态",
            tint = colors.onSurface,
            onClick = onClearSession,
        )
        DetailAction(
            tag = "detail_delete",
            label = "删除",
            tint = colors.error,
            onClick = onDelete,
        )
        Text(
            "首次连接可能需要在 DSH Web 中完成登录",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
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
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = tint, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
internal fun EmptyConnectionsCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("还没有连接", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(
                "添加一个 DSH Web 地址，开始远程使用。启动令牌会加密保存在本机，供后续登录复用。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "可直连，也可通过 Tailscale、WireGuard 或已连接的系统 VPN 访问。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MigrationNoticeCard(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Row(
            Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("旧数据迁移提示", style = MaterialTheme.typography.titleSmall)
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("重试") }
            IconButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Close, contentDescription = "关闭迁移提示")
            }
        }
    }
}

@Composable
private fun IsolationNoticeCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Text(text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConnectionCard(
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
    val colors = MaterialTheme.colorScheme
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.extraLarge
    Box {
        Card(
            // 先按卡片圆角裁剪，再挂点击：否则水波纹会被裁成直角矩形，与圆角卡片对不上。
            modifier = Modifier
                .fillMaxWidth()
                .testTag("profile_item_${profile.id}")
                .clip(shape)
                .combinedClickable(
                    onClickLabel = "打开",
                    onLongClickLabel = "管理",
                    onClick = onOpen,
                    onLongClick = { menuOpen = true },
                ),
            shape = shape,
            colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                profile.name,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                            )
                            if (isDefault) {
                                Surface(
                                    shape = CircleShape,
                                    color = colors.primaryContainer,
                                    contentColor = colors.onPrimaryContainer,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .semantics { contentDescription = "默认启动连接" },
                                ) {
                                    Text("默认", Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Text(
                            UrlNormalizer.displayAddress(profile.baseUrl) ?: "地址无效，请编辑连接",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (profile.connectionMode == ConnectionMode.direct) Icons.Outlined.Public else Icons.Outlined.VpnKey,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(modeLabel(profile.connectionMode), style = MaterialTheme.typography.labelMedium, color = colors.primary)
                            profile.lastOpenedAt?.let {
                                Text(
                                    "上次访问 ${formatLastOpened(it)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (profile.status == ProfileStatus.invalid) {
                                Text("需重新认证", style = MaterialTheme.typography.labelMedium, color = colors.error)
                            }
                        }
                    }
                        Box {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.size(48.dp).testTag("profile_menu_${profile.id}"),
                            ) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = "管理「${profile.name}」",
                                )
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                ProfileMenuItem(
                                    label = "打开",
                                    icon = Icons.Outlined.OpenInNew,
                                    tag = "menu_open",
                                ) { menuOpen = false; onOpen() }
                                ProfileMenuItem(
                                    label = "编辑",
                                    icon = Icons.Outlined.Edit,
                                    tag = "menu_edit",
                                ) { menuOpen = false; onEdit() }
                                ProfileMenuItem(
                                    label = if (isDefault) "取消默认" else "设为默认",
                                    icon = if (isDefault) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                    tag = "menu_default",
                                ) { menuOpen = false; onSetDefault() }
                                ProfileMenuItem(
                                    label = "复制地址",
                                    icon = Icons.Outlined.ContentCopy,
                                    tag = "menu_copy_address",
                                ) { menuOpen = false; onCopyAddress() }
                                ProfileMenuItem(
                                    label = if (profile.favorite) "取消收藏" else "收藏",
                                    icon = if (profile.favorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                    tag = "menu_favorite",
                                ) { menuOpen = false; onToggleFavorite() }
                                ProfileMenuItem(
                                    label = "清除登录状态",
                                    icon = Icons.Outlined.Logout,
                                    tag = "menu_clear_session",
                                ) { menuOpen = false; onClearSession() }
                                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                                ProfileMenuItem(
                                    label = "删除连接",
                                    icon = Icons.Outlined.Delete,
                                    tag = "menu_delete",
                                    tint = colors.error,
                                ) { menuOpen = false; onDelete() }
                            }
                        }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) { Text("打开") }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onToggleFavorite, modifier = Modifier.size(48.dp)) {
                        Icon(
                            if (profile.favorite) Icons.Default.Star else Icons.Outlined.StarOutline,
                            contentDescription = if (profile.favorite) "取消收藏" else "收藏",
                            tint = if (profile.favorite) colors.primary else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }

    }
}

/**
 * Material 3 菜单项：48dp 行高、labelLarge 文字、24dp 前置图标。
 * 容器色/圆角/阴影交给 [DropdownMenu] 与主题 token，不再自定义玻璃材质。
 */
@Composable
private fun ProfileMenuItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tag: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.labelLarge) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) },
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag),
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
