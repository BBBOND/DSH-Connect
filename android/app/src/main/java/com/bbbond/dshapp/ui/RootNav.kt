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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.bbbond.dshapp.SharedUrlHolder
import com.bbbond.dshapp.store.ProfileRepository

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
 * - 有连接无默认 → 连接列表（列表本身即选择器，旧“选择页”已合并掉）。
 * 分享进来的启动 URL 仍直接打开添加页并预填。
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
    // 主页一直保留在栈底，返回时恢复该页面自己的选择和滚动状态。
    val activeEntry by navController.currentBackStackEntryAsState()
    var launchHandled by rememberSaveable(recoveryGeneration) { mutableStateOf(false) }
    val pendingShare = sharedUrlHolder?.pending?.collectAsState()?.value
    // 分享的原始链接只在内存存活，每个表单只读取一次预填值。
    var sharedPrefill by remember { mutableStateOf<String?>(null) }

    fun openWorkspace(id: String) {
        navController.navigate(Routes.web(id)) {
            popUpTo(Routes.PROFILE_LIST)
            launchSingleTop = true
        }
    }

    fun returnToConnections() {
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

    LaunchedEffect(recoveryGeneration) {
        if (launchHandled) return@LaunchedEffect
        launchHandled = true
        if (sharedUrlHolder?.pending?.value == null &&
            navController.currentDestination?.route == Routes.PROFILE_LIST
        ) {
            state.defaultProfile?.let { openWorkspace(it.id) }
        }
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
                onAdd = { sharedPrefill = null; navController.navigate(Routes.BIND) },
                onEdit = { navController.navigate(Routes.bindEdit(it)) },
                onOpen = ::openWorkspace,
                onSettings = { navController.navigate(Routes.SETTINGS) },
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
                onSaved = { saved, openAfterSave ->
                    if (openAfterSave || fromWorkspace) openWorkspace(saved)
                    else navController.popBackStack()
                },
                onCancel = { navController.popBackStack() },
            )
        }
        // 设置页与其它层级页使用同一套水平转场：进从右向左、退向左，不再从底部升起。
        composable(Routes.SETTINGS) {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
        composable(Routes.WEB) { entry ->
            val id = entry.arguments?.getString("profileId") ?: return@composable
            WebViewScreen(
                profileId = id,
                onRebind = { navController.navigate(Routes.bindEdit(it)) },
                onExit = ::returnToConnections,
            )
        }
    }
}
