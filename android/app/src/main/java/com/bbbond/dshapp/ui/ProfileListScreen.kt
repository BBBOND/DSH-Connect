package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.LocalizedCaptureActivity
import com.bbbond.dshapp.localization.AppStrings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.displayName
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.remoteupdate.RemoteUpdateEvent
import com.bbbond.dshapp.remoteupdate.RemoteUpdateState
import com.bbbond.dshapp.remoteupdate.RemoteUpdateViewModel
import com.bbbond.dshapp.store.MigrationIssue
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.store.ScannedConnectionResult
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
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
 * - 窄窗 / 短窗：默认连接主卡片 + 紧凑列表，单击打开、长按管理；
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
    homeVisible: Boolean = true,
    /** 分屏阵列运行中的窗口数；>0 时列表顶部显示「分屏运行中 · N 个工作区」状态条。 */
    splitRunningCount: Int = 0,
    onReturnToSplit: () -> Unit = {},
    onAddToSplit: (ConnectionProfile) -> Unit = {},
    /** 清理了某个连接的登录态：阵列里仍持有该连接的窗口（可能隐藏）需要被丢弃，避免旧页面复活。 */
    onSessionCleared: (String) -> Unit = {},
    /** 远程更新完成提示里的可选“重新加载工作区”：只由用户点击触发，不自动强刷。 */
    onReloadWorkspace: ((String) -> Unit)? = null,
    gridState: androidx.compose.foundation.lazy.LazyListState =
        androidx.compose.foundation.lazy.rememberLazyListState(),
    sidebarState: androidx.compose.foundation.lazy.LazyListState =
        androidx.compose.foundation.lazy.rememberLazyListState(),
) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val repo = remember { ProfileRepository.get(context) }
    val state by repo.state.collectAsState()
    // 远程更新状态挂在 Activity 级 ViewModel 上：旋转/折叠/进出工作区不丢，重组/滚动不重复请求。
    // 首页既可能在 NavHost 的列表路由里，也可能在分屏主窗里；两处都固定取 Activity 的同一个实例。
    val remoteUpdateOwner: ViewModelStoreOwner =
        (context as? ComponentActivity) ?: checkNotNull(LocalViewModelStoreOwner.current) {
            "ProfileListScreen needs a ViewModelStoreOwner"
        }
    val remoteUpdates: RemoteUpdateViewModel = viewModel(viewModelStoreOwner = remoteUpdateOwner)
    val remoteRecords by remoteUpdates.records.collectAsState()
    val remoteNotices by remoteUpdates.notices.collectAsState()
    val reloadWorkspace by rememberUpdatedState(onReloadWorkspace)
    val uiSettings by remember(context) {
        UiPreferences.settings(context.applicationContext)
    }.collectAsState(initial = null)
    val canToggleAddresses = uiSettings?.hideConnectionAddresses == true
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var revealAddresses by remember(homeVisible, canToggleAddresses, lifecycle) { mutableStateOf(false) }
    DisposableEffect(lifecycle, homeVisible, canToggleAddresses) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) revealAddresses = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    // No address (including a legacy host-derived title) while DataStore loads.
    val hideAddresses = uiSettings == null || (canToggleAddresses && !revealAddresses)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // 只保存连接 id：即使进程/配置重建，确认对话框也能按最新数据重新解析，不会保存过期快照。
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingClearSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingUpdateId by rememberSaveable { mutableStateOf<String?>(null) }
    var migrationIssue by remember { mutableStateOf<MigrationIssue?>(repo.lastMigrationIssue) }
    val fold = rememberFoldInfo()
    val foldSpan = rememberHomeFoldSpan(fold)
    val multiProfile = remember { WebViewSessions.supportsMultiProfile(context) }
    val isolationNotice = remember(state.profiles, multiProfile) {
        state.profiles.firstNotNullOfOrNull { WebViewSessions.limitationNotice(state.profiles, it, multiProfile) }
    }
    // 双栏选中项跨旋转/进程重建保留；默认连接作为初始选中。
    var selectedProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    // gridState/sidebarState 由调用方注入（RootNav 作用域），跨工作区进出保留。
    val orderedProfiles = state.orderedProfiles
    val profileIds = state.profiles.map { it.id }

    // RootNav 管理前台生命周期，Activity 级 ViewModel 观察连接快照。
    LaunchedEffect(remoteUpdates, resources) {
        remoteUpdates.events.collect { event ->
            when (event) {
                is RemoteUpdateEvent.Started -> {
                    // 确认后一旦 POST 被接受/采用已有任务：立即 Snackbar 反馈；持续进度由横幅承担。
                    val message = if (!event.targetVersion.isNullOrBlank()) {
                        resources.getString(R.string.remote_update_started_s, event.targetVersion)
                    } else {
                        resources.getString(R.string.remote_update_started)
                    }
                    snackbar.showSnackbar(message = message, duration = SnackbarDuration.Short)
                }
                // 完成/失败的持久提示由 notices 横幅负责（重组/后台回来仍在），
                // 这里不再用一次性 Snackbar 重复弹同一条完成消息。
                is RemoteUpdateEvent.Completed -> Unit
            }
        }
    }
    LaunchedEffect(profileIds, state.defaultProfileId) {
        val current = selectedProfileId
        if (current == null || profileIds.none { it == current }) {
            selectedProfileId = state.defaultProfileId?.takeIf { it in profileIds } ?: profileIds.firstOrNull()
        }
    }

    var scanInProgress by rememberSaveable { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        scanInProgress = false
        result.contents?.let { raw ->
            val imported = repo.importScannedConnection(raw)
            val message = when (imported) {
                is ScannedConnectionResult.Saved -> {
                    selectedProfileId = imported.profile.id
                    val saved = resources.getString(if (imported.created) R.string.scan_created else R.string.scan_existing)
                    if (imported.requiresHttpConsent) saved + resources.getString(R.string.scan_http_consent) else saved
                }
                ScannedConnectionResult.InvalidCode -> resources.getString(R.string.scan_invalid)
                ScannedConnectionResult.SaveFailed -> resources.getString(R.string.scan_save_failed)
            }
            scope.launch { snackbar.showSnackbar(message) }
        }
    }
    fun beginScan() {
        if (scanInProgress) return
        scanInProgress = true
        try {
            scanner.launch(ScanOptions().setCaptureActivity(LocalizedCaptureActivity::class.java).setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(resources.getString(R.string.scan_prompt)).setBeepEnabled(false).setOrientationLocked(false))
        } catch (_: Exception) {
            scanInProgress = false
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.scan_unavailable)) }
        }
    }

    fun changeDefault(id: String) {
        if (!repo.setDefault(id)) {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_set_the_default_s_no, repo.lastWriteError?.message ?: resources.getString(R.string.storage_error))) }
        }
    }

    fun copyAddress(profile: ConnectionProfile) {
        val address = UrlNormalizer.displayAddress(profile.baseUrl)
        if (address == null) {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_invalid_address_edit_this_connection)) }
            return
        }
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText(resources.getString(R.string.bind_screen_dsh_web_address), address))
    }

    val retryMigration: () -> Unit = {
        repo.reload()
        migrationIssue = repo.lastMigrationIssue
        if (migrationIssue == null) {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_connection_data_reloaded)) }
        } else {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_migration_is_still_incomplete_old_data_has)) }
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
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.connections_title),
                            style = SType.AppBarTitle.copy(fontSize = 32.sp),
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        if (canToggleAddresses) {
                            SBarIcon(
                                contentDescription = stringResource(
                                    if (hideAddresses) R.string.profile_list_screen_show_connection_addresses
                                    else R.string.profile_list_screen_hide_connection_addresses,
                                ),
                                onClick = { revealAddresses = !revealAddresses },
                                modifier = Modifier.testTag("toggle_connection_addresses"),
                            ) {
                                Icon(
                                    if (hideAddresses) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    tint = SColor.TextBody,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                        SBarIcon(contentDescription = stringResource(R.string.add_connection), onClick = onAdd,
                            modifier = Modifier.testTag("add_connection_toolbar"),
                            onLongClick = ::beginScan, onLongClickLabel = stringResource(R.string.scan_add_connection)) {
                            Icon(Icons.Default.Add, null, tint = SColor.TextBody, modifier = Modifier.size(23.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        SBarIcon(contentDescription = resources.getString(R.string.profile_list_screen_settings), onClick = onSettings) {
                            Icon(Icons.Default.Settings, null, tint = SColor.TextBody, modifier = Modifier.size(21.dp))
                        }
                    }
                }
                if (splitRunningCount > 0) {
                    SplitRunningBar(count = splitRunningCount, onClick = onReturnToSplit)
                }
                // 持久更新提示：普通列表与分屏主窗共用此入口；在滚动区域之外，不会被滚动/菜单遮挡，
                // 也占据自身布局高度而不覆盖已有按钮。
                RemoteUpdateBannerHost(
                    profiles = orderedProfiles,
                    records = remoteRecords,
                    notices = remoteNotices,
                    onReloadWorkspace = reloadWorkspace,
                    onRetryUpdate = { pendingUpdateId = it },
                    onDismissNotice = { remoteUpdates.dismissNotice(it) },
                )
                Box(Modifier.weight(1f)) {
                    if (layout.isDualPane) {
                        ConnectionHomeDualPane(
                            layout = layout,
                            hideAddresses = hideAddresses,
                            showAddressToggle = canToggleAddresses,
                            addressesHidden = hideAddresses,
                            onToggleAddresses = { revealAddresses = !revealAddresses },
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
                                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_save_the_favorite_status_no)) }
                                }
                            },
                            onSetDefault = { profile ->
                                if (state.defaultProfileId == profile.id) {
                                    if (!repo.clearDefault()) scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_remove_the_default_no_changes)) }
                                } else changeDefault(profile.id)
                            },
                            onClearSession = { profile -> pendingClearSessionId = profile.id },
                            onDelete = { profile -> pendingDeleteId = profile.id },
                            onRetryMigration = retryMigration,
                            onDismissMigration = { migrationIssue = null },
                            onSettings = onSettings,
                            onAdd = onAdd,
                            onScan = ::beginScan,
                            onAddToSplit = onAddToSplit,
                        )
                    } else {
                        // 通栏列表：与 iOS 一致的品牌方牌、分组边框与独立更多入口。
                        LazyColumn(
                            state = gridState,
                            modifier = Modifier.fillMaxSize().testTag("profile_grid"),
                            contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp),
                        ) {
                            if (orderedProfiles.isEmpty()) {
                                item {
                                    SEmptyState(
                                        title = resources.getString(R.string.profile_list_screen_no_connections_yet),
                                        description = resources.getString(R.string.profile_list_screen_add_a_dsh_web_address_or_scan),
                                        actionText = resources.getString(R.string.add_connection),
                                        onAction = onAdd,
                                        onLongAction = ::beginScan,
                                        onLongActionLabel = stringResource(R.string.scan_add_connection),
                                        actionModifier = Modifier.testTag("add_connection_empty"),
                                        icon = Icons.Outlined.Public,
                                        actionIcon = Icons.Default.Add,
                                    )
                                }
                            }
                            migrationIssue?.let { issue ->
                                item {
                                    SNotice(
                                        message = issue.message ?: resources.getString(R.string.profile_list_screen_the_old_vault_migration_is_incomplete_current),
                                        onRetry = retryMigration,
                                        onDismiss = { migrationIssue = null },
                                    )
                                }
                            }
                            isolationNotice?.let { notice ->
                                item { SNotice(notice) }
                            }
                            if (orderedProfiles.isNotEmpty()) {
                                val hasDefault = orderedProfiles.any { it.id == state.defaultProfileId }
                                item { ConnectionListSectionTitle(stringResource(if (hasDefault) R.string.default_connection_title else R.string.saved_connections_title), first = true) }
                                itemsIndexed(orderedProfiles, key = { _, profile -> profile.id }) { index, profile ->
                                    if (hasDefault && index == 1) ConnectionListSectionTitle(stringResource(R.string.saved_connections_title))
                                    ConnectionRow(
                                        profile = profile,
                                        hideAddresses = hideAddresses,
                                        featured = state.defaultProfileId == profile.id,
                                        isDefault = state.defaultProfileId == profile.id,
                                        isFirst = index == 0 || (hasDefault && index == 1),
                                        isLast = index == orderedProfiles.lastIndex || state.defaultProfileId == profile.id,
                                        onOpen = { onOpen(profile.id) },
                                        onEdit = { onEdit(profile.id) },
                                        onCopyAddress = { copyAddress(profile) },
                                        onToggleFavorite = {
                                            if (!repo.toggleFavorite(profile.id)) {
                                                scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_save_the_favorite_status_no)) }
                                            }
                                        },
                                        onSetDefault = {
                                            if (state.defaultProfileId == profile.id) {
                                                if (!repo.clearDefault()) scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_remove_the_default_no_changes)) }
                                            } else changeDefault(profile.id)
                                        },
                                        onClearSession = { pendingClearSessionId = profile.id },
                                        onDelete = { pendingDeleteId = profile.id },
                                        onAddToSplit = { onAddToSplit(profile) },
                                        updateState = remoteRecords[profile.id]?.state ?: RemoteUpdateState.Unknown,
                                        onRequestUpdate = { pendingUpdateId = profile.id },
                                    )
                                }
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
                title = resources.getString(R.string.profile_list_screen_cannot_clear_only_this_connection),
                body = resources.getString(R.string.profile_list_screen_this_device_shares_system_webview_cookie_storage) +
                    resources.getString(R.string.profile_list_screen_forcing_a_clear_would_also_sign_out) +
                    resources.getString(R.string.profile_list_screen_to_sign_out_of_all_sessions_use),
                confirmText = resources.getString(R.string.profile_list_screen_open_settings),
                dismissText = resources.getString(R.string.bind_screen_cancel),
                onConfirm = { pendingClearSessionId = null; onSettings() },
                onDismiss = { pendingClearSessionId = null },
            )
        } else {
            SDialog(
                title = resources.getString(R.string.profile_list_screen_clear_this_connection_s_session),
                body = resources.getString(R.string.profile_list_screen_only_the_independent_webview_profile_for_s, target.displayName(true)) +
                    resources.getString(R.string.profile_list_screen_other_connections_are_unaffected_the_connection_settings),
                confirmText = resources.getString(R.string.profile_list_screen_clear),
                dismissText = resources.getString(R.string.bind_screen_cancel),
                destructive = true,
                onConfirm = {
                    pendingClearSessionId = null
                    val cleared = WebViewSessions.clearProfile(context, target.id, target.baseUrl)
                    if (cleared) onSessionCleared(target.id)
                    scope.launch {
                        snackbar.showSnackbar(
                            if (cleared) resources.getString(R.string.profile_list_screen_cleared_the_session_for_s_connection_settings, target.displayName(true))
                            else resources.getString(R.string.profile_list_screen_could_not_clear_this_connection_s_web),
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
            title = resources.getString(R.string.profile_list_screen_delete_connection),
            body = resources.getString(R.string.profile_list_screen_only_the_settings_and_locally_saved_credentials, target.displayName(true)) +
                if (multiProfile) {
                    resources.getString(R.string.profile_list_screen_this_device_supports_independent_webview_profiles_this)
                } else {
                    resources.getString(R.string.profile_list_screen_this_device_shares_webview_storage_web_cookies)
                },
            confirmText = resources.getString(R.string.profile_list_screen_delete),
            dismissText = resources.getString(R.string.bind_screen_cancel),
            destructive = true,
            onConfirm = {
                pendingDeleteId = null
                if (!repo.remove(target.id)) {
                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.profile_list_screen_could_not_delete_s_the_connection_was, repo.lastWriteError?.message ?: resources.getString(R.string.storage_error))) }
                } else {
                    val cleared = WebViewSessions.deleteProfileData(context, target.id, target.baseUrl)
                    scope.launch {
                        snackbar.showSnackbar(
                            when {
                                !multiProfile ->
                                    resources.getString(R.string.profile_list_screen_connection_deleted_shared_web_data_was_kept)
                                cleared -> resources.getString(R.string.profile_list_screen_deleted_s_and_its_independent_webview_data, target.displayName(true))
                                else -> resources.getString(R.string.profile_list_screen_deleted_the_settings_for_s_but_some, target.displayName(true))
                            },
                        )
                    }
                }
            },
            onDismiss = { pendingDeleteId = null },
        )
    }

    // 远程 DSH 更新确认：只有 Available / Failed（重试）可弹；状态被别处刷新后自动收起。
    val pendingUpdateProfile = state.profiles.firstOrNull { it.id == pendingUpdateId }
    val pendingUpdateState = pendingUpdateId?.let { remoteRecords[it]?.state }
    val pendingUpdateEligible = pendingUpdateProfile != null &&
        (pendingUpdateState is RemoteUpdateState.Available || pendingUpdateState is RemoteUpdateState.Failed)
    LaunchedEffect(pendingUpdateId, pendingUpdateProfile, pendingUpdateState) {
        if (pendingUpdateId != null && !pendingUpdateEligible) pendingUpdateId = null
    }
    if (pendingUpdateEligible) {
        val targetVersion = pendingUpdateState.latestVersion
        val currentVersion = pendingUpdateState.currentVersion
        val versionLine = when {
            !targetVersion.isNullOrBlank() && !currentVersion.isNullOrBlank() ->
                resources.getString(R.string.remote_update_confirm_target_current_s_s, targetVersion, currentVersion)
            !targetVersion.isNullOrBlank() ->
                resources.getString(R.string.remote_update_confirm_target_s, targetVersion)
            !currentVersion.isNullOrBlank() ->
                resources.getString(R.string.remote_update_menu_current_s, currentVersion)
            else -> null
        }
        SDialog(
            title = resources.getString(R.string.remote_update_confirm_title),
            body = buildString {
                append(resources.getString(R.string.remote_update_confirm_body))
                if (versionLine != null) append('\n').append(versionLine)
            },
            confirmText = resources.getString(R.string.remote_update_confirm_action),
            dismissText = resources.getString(R.string.bind_screen_cancel),
            onConfirm = {
                val id = pendingUpdateId
                pendingUpdateId = null
                if (id != null) remoteUpdates.triggerUpdate(id)
            },
            onDismiss = { pendingUpdateId = null },
            confirmTag = "remote_update_confirm",
            dismissTag = "remote_update_cancel",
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
    hideAddresses: Boolean = false,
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
    onAdd: () -> Unit = {},
    onScan: (() -> Unit)? = null,
    onAddToSplit: (ConnectionProfile) -> Unit = {},
    sidebarState: LazyListState = rememberLazyListState(),
    showAddressToggle: Boolean = false,
    addressesHidden: Boolean = true,
    onToggleAddresses: () -> Unit = {},
) {
    val resources = LocalResources.current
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
                        stringResource(R.string.connections_title),
                        style = SType.RowTitle.copy(
                            fontSize = 17.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            color = SColor.TextTitle,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (showAddressToggle) {
                        SBarIcon(
                            contentDescription = resources.getString(
                                if (addressesHidden) R.string.profile_list_screen_show_connection_addresses
                                else R.string.profile_list_screen_hide_connection_addresses,
                            ),
                            onClick = onToggleAddresses,
                            modifier = Modifier.testTag("toggle_connection_addresses_sidebar"),
                        ) {
                            Icon(
                                if (addressesHidden) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                contentDescription = null,
                                tint = SColor.TextTitle,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    SBarIcon(contentDescription = resources.getString(R.string.add_connection), onClick = onAdd,
                        modifier = Modifier.testTag("add_connection_sidebar"),
                        onLongClick = onScan, onLongClickLabel = stringResource(R.string.scan_add_connection)) {
                        Icon(Icons.Default.Add, null, tint = SColor.TextBody, modifier = Modifier.size(22.dp))
                    }
                    SBarIcon(contentDescription = resources.getString(R.string.profile_list_screen_settings), onClick = onSettings, modifier = Modifier.testTag("sidebar_settings")) {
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
                resources.getString(R.string.saved_connections_title),
                style = SType.SectionTitle,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp).semantics { heading() },
            )
            if (profiles.isEmpty()) {
                Text(
                    resources.getString(R.string.profile_list_screen_no_connections_yet_tap_add_connection_at),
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
                        hideAddresses = hideAddresses,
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
                        hideAddresses = hideAddresses,
                        isDefault = defaultProfileId == selected.id,
                        onOpen = { onOpen(selected.id) },
                        onEdit = { onEdit(selected.id) },
                        onCopyAddress = { onCopyAddress(selected) },
                        onToggleFavorite = { onToggleFavorite(selected) },
                        onSetDefault = { onSetDefault(selected) },
                        onClearSession = { onClearSession(selected) },
                        onDelete = { onDelete(selected) },
                        onAddToSplit = { onAddToSplit(selected) },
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
    val resources = LocalResources.current
    migrationIssue?.let { issue ->
        SNotice(
            message = issue.message ?: resources.getString(R.string.profile_list_screen_the_old_vault_migration_is_incomplete_current),
            onRetry = onRetry,
            onDismiss = onDismiss,
        )
    }
    isolationNotice?.let { SNotice(it) }
}

/**
 * 连接地址显示：隐私开关开启时只画经过模糊处理的占位圆点，绝不把真实 URL 放进界面树或无障碍描述。
 * 真实地址仍保留在编辑页与「复制地址」动作中。
 */
@Composable
private fun ConnectionAddressText(
    profile: ConnectionProfile,
    hideAddresses: Boolean,
    style: androidx.compose.ui.text.TextStyle,
    maxLines: Int,
    overflow: TextOverflow,
) {
    val resources = LocalResources.current
    if (hideAddresses) {
        Text(
            text = resources.getString(R.string.profile_list_screen_connection_address_mask),
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier
                .blur(2.5.dp)
                .clearAndSetSemantics { contentDescription = resources.getString(R.string.profile_list_screen_connection_address_hidden) },
        )
    } else {
        Text(
            text = UrlNormalizer.displayAddress(profile.baseUrl) ?: resources.getString(R.string.profile_list_screen_invalid_address_edit_this_connection),
            style = style,
            maxLines = maxLines,
            overflow = overflow,
        )
    }
}

@Composable
private fun ConnectionSidebarRow(
    profile: ConnectionProfile,
    hideAddresses: Boolean = false,
    isDefault: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val resources = LocalResources.current
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg = when {
        pressed -> SColor.BlueTop.copy(alpha = 0.18f)
        isSelected -> SColor.BlueTop.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val fg = SColor.TextBody
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
            .background(bg)
            .selectable(
                selected = isSelected,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .testTag("sidebar_row_${profile.id}")
            .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides fg
        ) {
            ConnectionAppTile(size = 40.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        profile.displayName(hideAddresses),
                        style = SType.RowTitle.copy(
                            fontSize = 15.sp,
                            color = SColor.TextBody,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                    )
                    if (isDefault) {
                        Text(
                            resources.getString(R.string.profile_list_screen_default),
                            style = SType.Hint.copy(
                                fontSize = 11.sp,
                                color = SColor.TextSubtitle,
                            ),
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
                ConnectionAddressText(
                    profile = profile,
                    hideAddresses = hideAddresses,
                    style = SType.Hint.copy(
                        fontSize = 11.sp,
                        color = SColor.TextSubtitle,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (profile.status == ProfileStatus.invalid) {
                    Text(
                        resources.getString(R.string.profile_list_screen_sign_in_required),
                        style = SType.Hint.copy(fontSize = 11.sp, color = SColor.Danger),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionDetailContent(
    profile: ConnectionProfile,
    hideAddresses: Boolean = false,
    isDefault: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onCopyAddress: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSetDefault: () -> Unit,
    onClearSession: () -> Unit,
    onDelete: () -> Unit,
    onAddToSplit: () -> Unit,
) {
    val resources = LocalResources.current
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
                        profile.displayName(hideAddresses),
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
                            resources.getString(R.string.profile_list_screen_default),
                            style = SType.Hint.copy(fontSize = 11.sp, color = SColor.TextSubtitle),
                            modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = resources.getString(R.string.profile_list_screen_default_connection) },
                        )
                    }
                }
                Text(modeLabel(profile.connectionMode), style = SType.Hint.copy(fontSize = 12.sp, color = SColor.BlueText))
            }
            SBarIcon(contentDescription = resources.getString(R.string.profile_list_screen_copy_address), onClick = onCopyAddress, modifier = Modifier.testTag("detail_copy_address")) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = SColor.TextTitle, modifier = Modifier.size(20.dp))
            }
        }
        ConnectionAddressText(
            profile = profile,
            hideAddresses = hideAddresses,
            style = SType.RowSubtitle.copy(fontSize = 13.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        profile.lastOpenedAt?.let {
            Text(resources.getString(R.string.profile_list_screen_last_opened_s, formatLastOpened(it)), style = SType.Hint)
        }
        if (profile.status == ProfileStatus.invalid) {
            Text(resources.getString(R.string.profile_list_screen_sign_in_required), style = SType.Hint.copy(color = SColor.Danger))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SPrimaryButton(resources.getString(R.string.profile_list_screen_open), modifier = Modifier.weight(1f).testTag("detail_open"), onClick = onOpen)
            SSecondaryButton(resources.getString(R.string.profile_list_screen_edit), modifier = Modifier.weight(1f).testTag("detail_edit"), onClick = onEdit)
        }
        Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
        Text(resources.getString(R.string.profile_list_screen_manage_connections), style = SType.SectionTitle, modifier = Modifier.semantics { heading() })
        DetailAction(
            tag = "detail_default",
            label = if (isDefault) resources.getString(R.string.profile_list_screen_remove_default) else resources.getString(R.string.profile_list_screen_set_as_default),
            tint = SColor.TextBody,
            onClick = onSetDefault,
        )
        DetailAction(
            tag = "detail_add_split",
            label = resources.getString(R.string.workspace_split_add_to_split),
            tint = SColor.TextBody,
            onClick = onAddToSplit,
        )
        DetailAction(
            tag = "detail_favorite",
            label = if (profile.favorite) resources.getString(R.string.profile_list_screen_unfavorite) else resources.getString(R.string.profile_list_screen_favorite),
            tint = SColor.TextBody,
            onClick = onToggleFavorite,
        )
        DetailAction(
            tag = "detail_clear_session",
            label = resources.getString(R.string.profile_list_screen_clear_this_connection_s_session_128),
            tint = SColor.TextBody,
            onClick = onClearSession,
        )
        DetailAction(
            tag = "detail_delete",
            label = resources.getString(R.string.profile_list_screen_delete),
            tint = SColor.Danger,
            onClick = onDelete,
        )
        Text(
            resources.getString(R.string.profile_list_screen_you_may_need_to_sign_in_to),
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
    val resources = LocalResources.current
    SEmptyState(
        title = resources.getString(R.string.profile_list_screen_no_connections_yet),
        description = resources.getString(R.string.profile_list_screen_add_a_dsh_web_address_or_scan),
    )
}

/** iOS connectionRow：品牌方牌、双行信息与独立的横向更多按钮。 */
@Composable
internal fun ConnectionRow(
    profile: ConnectionProfile,
    hideAddresses: Boolean = false,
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
    featured: Boolean = false,
    onAddToSplit: (() -> Unit)? = null,
    updateState: RemoteUpdateState = RemoteUpdateState.Unknown,
    onRequestUpdate: () -> Unit = {},
) {
    val resources = LocalResources.current
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val showUpdateBadge = updateState.showsUpdateBadge
    val availableUpdate = updateState as? RemoteUpdateState.Available
    val updatingUpdate = updateState as? RemoteUpdateState.Updating
    val failedUpdate = updateState as? RemoteUpdateState.Failed
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val largeText = LocalDensity.current.fontScale >= 1.3f
    val dark = SColor.Card.luminance() < 0.5f
    val surface = if (dark) Color(0xFF30343A) else SColor.Card
    val separator = if (dark) Color(0xFF444A53) else Color(0xFFE0E1E2)
    val secondary = if (dark) Color(0xFFB0B5BD) else SColor.TextSubtitle
    val shape = when {
        isFirst && isLast -> androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
        isFirst -> androidx.compose.foundation.shape.RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        isLast -> androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
        else -> androidx.compose.ui.graphics.RectangleShape
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(shape).background(surface)
            .drawBehind {
                // Extend nonterminal rounded edges outside the row; adjacent rows share
                // one card outline and one separator, without doubling their strokes.
                val stroke = 0.8.dp.toPx()
                val half = stroke / 2f
                val radius = 18.dp.toPx()
                val top = if (isFirst) half else -radius
                val bottom = if (isLast) size.height - half else size.height + radius
                drawRoundRect(separator, Offset(half, top), Size(size.width - stroke, bottom - top),
                    CornerRadius(radius), style = Stroke(stroke))
                if (!isFirst) drawLine(separator, Offset(half, half), Offset(size.width - half, half), stroke)
            },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 13.dp, end = 5.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 54.dp)
                    .background(if (pressed) SColor.BlueTop.copy(alpha = 0.07f) else Color.Transparent)
                    .combinedClickable(
                        interactionSource = interaction, indication = null, role = Role.Button,
                        onClickLabel = resources.getString(R.string.profile_list_screen_open), onLongClickLabel = resources.getString(R.string.profile_list_screen_manage),
                        onClick = onOpen, onLongClick = { menuOpen = true },
                    )
                    .testTag("profile_item_${profile.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ConnectionAppTile()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            profile.displayName(hideAddresses), style = SType.RowTitle.copy(fontSize = 17.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).testTag("profile_name_${profile.id}"),
                        )
                        if (profile.favorite) {
                            Icon(Icons.Default.Favorite, stringResource(R.string.connection_favorite),
                                tint = SColor.BlueText, modifier = Modifier.size(12.dp))
                        }
                    }
                    ConnectionAddressText(
                        profile = profile,
                        hideAddresses = hideAddresses,
                        style = SType.RowSubtitle.copy(fontSize = 13.sp, lineHeight = 18.sp, color = secondary),
                        maxLines = if (largeText) 5 else 1,
                        overflow = if (largeText) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                    )
                    if (profile.status == ProfileStatus.invalid) {
                        Text(stringResource(R.string.connection_login_required),
                            style = SType.Hint.copy(color = if (dark) Color(0xFFFFC478) else Color(0xFFAD6000)))
                    }
                }
            }
            // Keep the popup and its trigger in the same anchor Box.
            Box {
                SPressable(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(48.dp).testTag("profile_menu_${profile.id}")
                        .semantics {
                            // 蓝点不作为独立可点击节点：把“有可用更新”并入原 48dp 按钮的无障碍描述。
                            this[SemanticsProperties.ContentDescription] = buildList {
                                add(resources.getString(R.string.profile_list_screen_manage))
                                if (showUpdateBadge) add(resources.getString(R.string.remote_update_available))
                            }
                        },
                ) { menuPressed ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.MoreHoriz, null,
                            tint = if (menuPressed) SColor.BlueText else secondary, modifier = Modifier.size(23.dp))
                        if (showUpdateBadge) {
                            Box(
                                Modifier.align(Alignment.TopEnd)
                                    .padding(top = 10.dp, end = 9.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SColor.BlueTop)
                                    .testTag("update_badge_${profile.id}"),
                            )
                        }
                    }
                }
                SMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    // 更新项按状态插入到菜单最上方；unknown/unsupported/upToDate/无令牌不显示任何更新入口。
                    if (availableUpdate != null) {
                        SMenuItem(
                            text = resources.getString(R.string.remote_update_menu_update_to_s, availableUpdate.latestVersion),
                            supportingText = availableUpdate.currentVersion?.takeIf { it.isNotBlank() }?.let {
                                resources.getString(R.string.remote_update_menu_current_s, it)
                            },
                            tag = "menu_update",
                            supportingTag = "menu_update_current",
                        ) { menuOpen = false; onRequestUpdate() }
                        SMenuDivider()
                    } else if (updatingUpdate != null) {
                        SMenuItem(
                            text = resources.getString(R.string.remote_update_in_progress),
                            supportingText = updateStageLabel(updatingUpdate.job.state),
                            enabled = false,
                            tag = "menu_update_progress",
                            supportingTag = "menu_update_stage",
                        ) {}
                        SMenuDivider()
                    } else if (failedUpdate != null) {
                        SMenuItem(
                            text = resources.getString(R.string.remote_update_failed_title),
                            supportingText = failedUpdate.message,
                            enabled = false,
                            tag = "menu_update_error",
                            supportingTag = "menu_update_error_detail",
                        ) {}
                        SMenuItem(
                            text = failedUpdate.latestVersion?.takeIf { it.isNotBlank() }?.let {
                                resources.getString(R.string.remote_update_menu_retry_to_s, it)
                            } ?: resources.getString(R.string.remote_update_menu_retry),
                            supportingText = failedUpdate.currentVersion?.takeIf { it.isNotBlank() }?.let {
                                resources.getString(R.string.remote_update_menu_current_s, it)
                            },
                            tag = "menu_update_retry",
                            supportingTag = "menu_update_retry_current",
                        ) { menuOpen = false; onRequestUpdate() }
                        SMenuDivider()
                    }
                    SMenuItem(resources.getString(R.string.profile_list_screen_open), tag = "menu_open") { menuOpen = false; onOpen() }
                    SMenuItem(resources.getString(R.string.profile_list_screen_edit), tag = "menu_edit") { menuOpen = false; onEdit() }
                    if (onAddToSplit != null) {
                        SMenuItem(resources.getString(R.string.workspace_split_add_to_split), tag = "menu_add_split") { menuOpen = false; onAddToSplit() }
                    }
                    SMenuItem(if (isDefault) resources.getString(R.string.profile_list_screen_remove_default) else resources.getString(R.string.profile_list_screen_set_as_default), tag = "menu_default") { menuOpen = false; onSetDefault() }
                    SMenuItem(if (profile.favorite) resources.getString(R.string.profile_list_screen_unfavorite) else resources.getString(R.string.profile_list_screen_favorite), tag = "menu_favorite") { menuOpen = false; onToggleFavorite() }
                    SMenuItem(resources.getString(R.string.profile_list_screen_copy_address), tag = "menu_copy") { menuOpen = false; onCopyAddress() }
                    SMenuItem(resources.getString(R.string.profile_list_screen_clear_session), tag = "menu_clear_session") { menuOpen = false; onClearSession() }
                    SMenuDivider()
                    SMenuItem(resources.getString(R.string.profile_list_screen_delete_connection_132), danger = true, tag = "menu_delete") { menuOpen = false; onDelete() }
                }
            }
        }
        if (featured) {
            SPrimaryButton(
                stringResource(R.string.open_workspace),
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                    .testTag("profile_open_${profile.id}"),
                height = 48.dp, icon = Icons.Default.NorthEast, onClick = onOpen,
            )
        }
    }
}

/** 进行中菜单的副文案：展示服务端任务阶段；未知阶段仍显示“正在处理…”。 */
@Composable
internal fun updateStageLabel(jobState: String): String = when (jobState) {
    "queued" -> stringResource(R.string.remote_update_stage_queued)
    "staging" -> stringResource(R.string.remote_update_stage_staging)
    "switching" -> stringResource(R.string.remote_update_stage_switching)
    else -> stringResource(R.string.remote_update_stage_working)
}

@Composable
private fun ConnectionListSectionTitle(text: String, first: Boolean = false) {
    Text(text, style = SType.SectionTitle.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
        modifier = Modifier.padding(start = 32.dp, top = if (first) 16.dp else 24.dp, bottom = 9.dp)
            .semantics { heading() })
}

/** The same DSHLogo paths, tile proportions and surface gradient as iOS DSHAppTile. */
@Composable
private fun ConnectionAppTile(size: androidx.compose.ui.unit.Dp = 44.dp) {
    val dark = SColor.Card.luminance() < 0.5f
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(size * 0.25f)
    val border = if (dark) Color(0xFF444A53) else Color(0xFFE0E1E2)
    Box(
        Modifier.size(size).shadow(1.dp, shape, ambientColor = Color.Black.copy(alpha = 0.06f), spotColor = Color.Black.copy(alpha = 0.06f))
            .clip(shape)
            .background(Brush.verticalGradient(if (dark) listOf(Color(0xFF444951), Color(0xFF393E46))
                else listOf(Color(0xFFFCFCFC), Color(0xFFF0F1F2))))
            .border(0.8.dp, border, shape).padding(size * 0.16f),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(if (dark) R.drawable.dsh_logo_dark else R.drawable.dsh_logo_light),
            contentDescription = null, modifier = Modifier.fillMaxSize())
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
    ConnectionMode.direct -> AppStrings.get(R.string.profile_list_screen_direct_https)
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
    if (local.toLocalDate() == today) AppStrings.get(R.string.profile_list_screen_today_s, local.format(lastOpenedTimeFormatter))
    else local.format(lastOpenedFormatter)
}.getOrDefault(iso.take(10))
