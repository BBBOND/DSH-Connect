package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.bbbond.dshapp.SharedUrlHolder
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.remoteupdate.RemoteUpdateViewModel
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.ui.smartisan.SToastHost

object Routes {
    const val BIND = "bind"
    const val BIND_EDIT = "bind_edit/{profileId}"
    const val PROFILE_LIST = "profiles"
    const val SETTINGS = "settings"
    const val WEB = "web/{profileId}"
    fun bindEdit(id: String) = "bind_edit/$id"
    fun web(id: String) = "web/$id"
}

/**
 * 冷启动路由（与设计 §2.3 一致）：
 * - 没有连接 → 连接列表空态（用户主动添加，不再直接跳绑定页）；
 * - 有连接且设置了默认 → 直接进入工作台；
 * - 有连接无默认 → 连接列表（列表本身即选择器，旧“选择页”已合并掉）；
 * - 上次退出时分屏阵列仍在运行 → 直接恢复分屏视图与窗口排列；
 * - 分享进来的启动 URL 仍直接打开添加页并预填。
 *
 * 工作区（单窗全屏与分屏阵列）由根级 [WorkspaceHost] 承载，脱离 Web 路由页面存活；
 * [Routes.WEB] 只作为返回栈中的“工作区在前台”标记。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RootNav(navController: NavHostController = rememberNavController(), sharedUrlHolder: SharedUrlHolder? = null) {
    val resources = LocalResources.current
    val context = LocalContext.current
    val repo = remember { ProfileRepository.get(context) }
    val state by repo.state.collectAsState()
    var recoveryGeneration by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf(repo.lastLoadError) }
    if (loadError != null) {
        var confirmReset by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(resources.getString(R.string.root_nav_could_not_read_connection_data), style = MaterialTheme.typography.headlineMedium)
                        Text(
                            resources.getString(R.string.root_nav_the_encryption_key_is_unavailable_or_data),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (failed) Text(resources.getString(R.string.root_nav_could_not_save_the_reset_please_retry), color = MaterialTheme.colorScheme.error)
                        Button(
                            onClick = {
                                repo.reload()
                                loadError = repo.lastLoadError
                                recoveryGeneration++
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(resources.getString(R.string.root_nav_retry_loading)) }
                        TextButton(onClick = { confirmReset = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(resources.getString(R.string.root_nav_clear_old_data_and_reconnect), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        if (confirmReset) AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(resources.getString(R.string.root_nav_clear_existing_connections)) },
            text = { Text(resources.getString(R.string.root_nav_all_connections_and_credentials_will_be_removed)) },
            confirmButton = { TextButton(onClick = {
                failed = !repo.resetVaultAfterUserConfirmed()
                loadError = repo.lastLoadError
                confirmReset = false
                recoveryGeneration++
            }) { Text(resources.getString(R.string.root_nav_clear_and_reconnect)) } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(resources.getString(R.string.bind_screen_cancel)) } },
        )
        return
    }

    // 工作区管理器随 Activity 的 ViewModelStore 存活：跨配置重建保留分屏阵列与窗口实例。
    val workspace = viewModel<WorkspaceManager>()
    val remoteUpdates: RemoteUpdateViewModel = viewModel()
    val appLifecycleOwner = LocalLifecycleOwner.current
    // 远程更新的前台 owner 属于 Activity/Root，而不是首页：进入 WebView 工作区仍持续跟踪，
    // 只有整个 App 停止前台才取消轮询；回到前台立即刷新并恢复任务轮询。
    DisposableEffect(remoteUpdates, appLifecycleOwner) {
        val owner = Any()
        val lifecycle = appLifecycleOwner.lifecycle
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) remoteUpdates.resume(owner)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> remoteUpdates.resume(owner)
                Lifecycle.Event.ON_STOP -> remoteUpdates.pause(owner)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            remoteUpdates.detach(owner)
        }
    }
    // 列表滚动位置提升到根作用域：NavHost 常驻后 entry 自己也能保留，根级 state 继续兜底
    // （例如进程重建后回列表仍恢复原滚动位置）。
    val listGridState = androidx.compose.foundation.lazy.rememberLazyListState()
    val listSidebarState = androidx.compose.foundation.lazy.rememberLazyListState()
    val workspaceToast = remember { SnackbarHostState() }
    // WebView 的客户端回调只绑定一次：用 State 读取最新的窗口角色/显示态，避免回调持有旧值。
    val workspaceActive = remember { mutableStateOf(true) }
    val workspaceHidden = remember { mutableStateOf(false) }

    // 主页一直保留在栈底，返回时恢复该页面自己的选择和滚动状态。
    val activeEntry by navController.currentBackStackEntryAsState()
    val currentRoute = activeEntry?.destination?.route
    // 路由恢复按 back stack entry id 去重：同一个 web entry 只处理一次，陈旧路由不会复活窗口。
    var routeRestoreHandled by remember { mutableStateOf<String?>(null) }
    var standaloneId by rememberSaveable { mutableStateOf<String?>(null) }
    var launchHandled by rememberSaveable(recoveryGeneration) { mutableStateOf(false) }
    val pendingShare = sharedUrlHolder?.pending?.collectAsState()?.value
    // 分享的原始链接只在内存存活，每个表单只读取一次预填值。
    var sharedPrefill by remember { mutableStateOf<String?>(null) }

    fun profileMode(id: String): ConnectionMode =
        state.profiles.firstOrNull { it.id == id }?.connectionMode ?: ConnectionMode.direct

    fun openWorkspace(id: String) {
        workspace.openFullScreen(id, profileMode(id))
        standaloneId = id.takeUnless { workspace.splitActive }
        navController.navigate(Routes.web(id)) {
            popUpTo(Routes.PROFILE_LIST)
            launchSingleTop = true
        }
    }

    fun returnToConnections() {
        standaloneId = null
        if (navController.currentDestination?.route == Routes.PROFILE_LIST) return
        if (!navController.popBackStack(Routes.PROFILE_LIST, inclusive = false)) {
            // 兼容旧版本以表单或工作台为起点恢复的导航栈。
            navController.navigate(Routes.PROFILE_LIST) {
                popUpTo(navController.graph.id) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    fun openSharedForm(url: String, replacingRoute: String? = null) {
        if (sharedUrlHolder?.consume(url) != true) return
        sharedPrefill = url
        navController.navigate(Routes.BIND) {
            if (replacingRoute != null) {
                popUpTo(replacingRoute) { inclusive = true }
            }
        }
    }

    // 连接库变化时校正已恢复/运行中的分屏阵列（删除的连接自动退出阵列）。
    LaunchedEffect(state.profiles) {
        workspace.reconcile(state.profiles)
    }

    // 提示统一由根容器呈现：替换最旧小窗、VPN 拒绝、小窗交互被抑制等。
    LaunchedEffect(workspace.message) {
        val text = workspace.message ?: return@LaunchedEffect
        workspaceToast.showSnackbar(text)
        workspace.consumeMessage()
    }

    LaunchedEffect(recoveryGeneration) {
        if (launchHandled) return@LaunchedEffect
        launchHandled = true
        if (sharedUrlHolder?.pending?.value == null &&
            navController.currentDestination?.route == Routes.PROFILE_LIST
        ) {
            if (workspace.splitActive && workspace.windowCount > 0) {
                // 恢复上次实际展示方式：分屏由根级 WorkspaceHost 直接覆盖列表；全屏需要 web 路由标记；
                // 列表模式保留后台阵列与运行状态条，不自动打开默认连接。
                val fullscreen = workspace.fullscreenId
                if (!workspace.splitVisible && fullscreen != null) {
                    navController.navigate(Routes.web(fullscreen)) {
                        popUpTo(Routes.PROFILE_LIST)
                        launchSingleTop = true
                    }
                }
            } else {
                state.defaultProfile?.let { openWorkspace(it.id) }
            }
        }
    }
    // 进程被回收后 NavController 可能恢复到工作区路由而 ViewModel 已重建：按路由参数恢复全屏窗口。
    // 只对“新的 web entry 且工作区完全为空”恢复一次；同一 entry 不重复，避免陈旧路由复活旧窗口。
    LaunchedEffect(currentRoute, activeEntry, workspace.splitActive, workspace.fullscreenId) {
        val entry = activeEntry ?: return@LaunchedEffect
        if (currentRoute != Routes.WEB) return@LaunchedEffect
        if (workspace.splitActive) standaloneId = null
        if (workspace.splitActive || workspace.fullscreenId != null) {
            routeRestoreHandled = entry.id
            return@LaunchedEffect
        }
        val id = entry.arguments?.getString("profileId")
        if (routeRestoreHandled == entry.id || id == null || id != standaloneId || state.profiles.none { it.id == id }) {
            returnToConnections()
            return@LaunchedEffect
        }
        routeRestoreHandled = entry.id
        workspace.openFullScreen(id, profileMode(id))
    }
    LaunchedEffect(pendingShare, activeEntry) {
        val url = pendingShare ?: return@LaunchedEffect
        when (activeEntry?.destination?.route) {
            null, Routes.BIND, Routes.BIND_EDIT -> Unit
            else -> openSharedForm(url)
        }
    }
    // 转场按 Smartisan OS 规范：层级页横推 300ms（新页先滑入空白、内容后 40% 淡入），
    // 返回 270ms 减速；设置这类全屏页从底部升起 300ms，下面的页不动。
    // Android 14+ 的预测性返回会驱动同一套 enter/pop 转场，不要在这里拦截返回。
    val smooth = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)      // ≈ (1 − cos πt)/2
    val decelerate = CubicBezierEasing(0.33f, 1f, 0.68f, 1f) // decelerate cubic

    Box(Modifier.fillMaxSize()) {
        // 表单类页面优先于分屏：从工作台/分屏点“更新连接”时先隐藏工作区层，返回后再恢复。
        val formRoute = currentRoute == Routes.BIND || currentRoute == Routes.BIND_EDIT || currentRoute == Routes.SETTINGS
        val splitLive = workspace.splitActive && workspace.array.windowCount > 0
        val splitVisibleNow = !formRoute && workspace.splitVisible && splitLive
        val workspaceRoute = currentRoute == Routes.WEB && workspace.fullscreenId != null
        val showWorkspaceLayer = workspaceRoute || splitVisibleNow
        // 阵列窗口/客户端回调读取的最新角色状态。
        workspaceActive.value = showWorkspaceLayer
        workspaceHidden.value = !showWorkspaceLayer

        // NavHost 必须常驻组合（不再按工作区显隐条件移除）：导航栈、主页滚动/选中与返回处理
        // 都依赖它存活。工作区层覆盖时只清掉 NavHost 的语义，避免无障碍/测试看到被盖住的主页节点。
        Box(
            Modifier
                .fillMaxSize()
                .then(if (showWorkspaceLayer) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            NavHost(
                navController,
                startDestination = Routes.PROFILE_LIST,
                enterTransition = {
                    slideInHorizontally(tween(300, easing = smooth)) { it } +
                        fadeIn(tween(120, delayMillis = 180))
                },
                exitTransition = {
                    slideOutHorizontally(tween(300, easing = smooth)) { -it / 3 }
                },
                popEnterTransition = {
                    slideInHorizontally(tween(270, easing = decelerate)) { -it / 3 }
                },
                popExitTransition = {
                    slideOutHorizontally(tween(270, easing = decelerate)) { it } +
                        fadeOut(tween(90, delayMillis = 180))
                },
            ) {
                composable(Routes.PROFILE_LIST) {
                    ProfileListScreen(
                        homeVisible = !showWorkspaceLayer && currentRoute == Routes.PROFILE_LIST,
                        onAdd = { sharedPrefill = null; navController.navigate(Routes.BIND) },
                        onEdit = { navController.navigate(Routes.bindEdit(it)) },
                        onOpen = ::openWorkspace,
                        onSettings = { navController.navigate(Routes.SETTINGS) },
                        gridState = listGridState,
                        sidebarState = listSidebarState,
                        splitRunningCount = if (workspace.splitActive) workspace.array.windowCount else 0,
                        onReturnToSplit = {
                            if (workspace.showSplitFromList()) {
                                workspace.primaryId?.let { primary ->
                                    navController.navigate(Routes.web(primary)) {
                                        popUpTo(Routes.PROFILE_LIST)
                                        launchSingleTop = true
                                    }
                                }
                            }
                        },
                        onAddToSplit = { profile ->
                            if (workspace.addToSplit(profile.id, profile.connectionMode)) {
                                navController.navigate(Routes.web(profile.id)) {
                                    popUpTo(Routes.PROFILE_LIST)
                                    launchSingleTop = true
                                }
                            }
                        },
                        onSessionCleared = { workspace.dropWindow(it) },
                        onReloadWorkspace = { id -> workspace.reloadAfterUpdate(id) },
                    )
                }
                composable(Routes.BIND) { entry ->
                    val prefill = remember(entry) { sharedPrefill }
                    BindScreen(null, prefill,
                        incomingShare = pendingShare.takeIf { activeEntry == entry },
                        onAcceptShare = { openSharedForm(it, Routes.BIND) },
                        onDismissShare = { sharedUrlHolder?.consume(it) },
                        onSaved = { id, _ ->
                            sharedPrefill = null
                            openWorkspace(id)
                        },
                        onCancel = {
                            sharedPrefill = null
                            if (!navController.popBackStack()) returnToConnections()
                        },
                    )
                }
                composable(Routes.BIND_EDIT) { entry ->
                    val id = entry.arguments?.getString("profileId") ?: return@composable
                    val fromWorkspace = remember(entry) {
                        navController.previousBackStackEntry?.destination?.route == Routes.WEB
                    }
                    BindScreen(id, null,
                        incomingShare = pendingShare.takeIf { activeEntry == entry },
                        onAcceptShare = { openSharedForm(it, Routes.BIND_EDIT) },
                        onDismissShare = { sharedUrlHolder?.consume(it) },
                        onCredentialChanged = workspace::invalidateCredentials,
                        onSaved = { saved, openAfterSave ->
                            if (workspace.splitVisible) navController.popBackStack()
                            else if (openAfterSave || fromWorkspace) openWorkspace(saved)
                            else navController.popBackStack()
                        },
                        onCancel = { navController.popBackStack() },
                    )
                }
                // 设置页与其它层级页使用同一套水平转场：进从右向左、退向左，不再从底部升起。
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        onBack = { navController.popBackStack() },
                        onAllWebDataCleared = { workspace.closeSplitArray() },
                    )
                }
                // 工作区路由只作为返回栈标记；实际界面由下方根级 WorkspaceHost 渲染。
                composable(Routes.WEB) { }
            }
        }

        if (showWorkspaceLayer || splitLive) {
            WorkspaceHost(
                manager = workspace,
                // 与连接主页同序（默认连接置顶、收藏/最近打开/名称）；顶部运行列表不做二次重排。
                profiles = state.orderedProfiles,
                repo = repo,
                visible = showWorkspaceLayer,
                onRebind = { id ->
                    navController.navigate(Routes.bindEdit(id))
                },
                onExit = {
                    workspace.closeWorkspaceToConnections()
                    returnToConnections()
                },
                onEnterSplit = { id ->
                    if (workspace.enterSplit(id, profileMode(id))) {
                        if (navController.currentDestination?.route != Routes.WEB) {
                            navController.navigate(Routes.web(id)) {
                                popUpTo(Routes.PROFILE_LIST)
                                launchSingleTop = true
                            }
                        }
                    }
                },
                onExitSplit = {
                    val primary = workspace.primaryId
                    workspace.exitSplit()
                    if (primary != null) {
                        // 退出分屏 = 当前主窗全屏：回到 web 路由显示它（其余窗口离屏保活）。
                        if (navController.currentDestination?.route != Routes.WEB) {
                            navController.navigate(Routes.web(primary)) {
                                popUpTo(Routes.PROFILE_LIST)
                                launchSingleTop = true
                            }
                        }
                    } else {
                        // 主窗是连接主页：没有可全屏的窗口，回到连接主页；阵列与运行状态条保留。
                        returnToConnections()
                    }
                },
                onAddToSplit = { profile, slot ->
                    workspace.addToSplit(profile.id, profile.connectionMode, slot)
                },
                onOpenInMain = { profile ->
                    workspace.openInMain(profile.id, profile.connectionMode)
                },
                onMovePrimaryToSlot = { slot -> workspace.movePrimaryToSlot(slot) },
                onPromote = { id -> workspace.swapPrimary(id) },
                onAddConnection = {
                    sharedPrefill = null
                    navController.navigate(Routes.BIND)
                },
                onEditConnection = { id -> navController.navigate(Routes.bindEdit(id)) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                primaryActive = { workspaceActive.value },
                hostHidden = { workspaceHidden.value },
                onReloadWorkspace = { id -> workspace.reloadAfterUpdate(id) },
            )
        }

        SToastHost(workspaceToast)
    }
}
