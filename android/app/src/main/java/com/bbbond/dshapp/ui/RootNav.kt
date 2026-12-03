package com.bbbond.dshapp.ui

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
                        Text("无法读取连接数据", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "加密密钥不可用或数据损坏。原有数据已保留；迁移到新设备后需要重新绑定。",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (failed) Text("无法保存重置结果，请重试", color = MaterialTheme.colorScheme.error)
                        Button(
                            onClick = {
                                repo.reload()
                                loadError = repo.lastLoadError
                                recoveryGeneration++
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text("重试读取") }
                        TextButton(onClick = { confirmReset = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("清除旧数据并重新绑定", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        if (confirmReset) AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("清除原有连接？") },
            text = { Text("全部连接和凭据将被移除，需要重新添加。") },
            confirmButton = { TextButton(onClick = {
                failed = !repo.resetVaultAfterUserConfirmed()
                loadError = repo.lastLoadError
                confirmReset = false
                recoveryGeneration++
            }) { Text("清除并重新绑定") } },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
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
    // 页面转场以水平滑动为主，淡入/淡出只做辅助；Android 14+ 的系统返回手势
    // （预测性返回）会驱动同一套 enter/pop 转场，因此不能再只给默认的淡入淡出。
    val motion = MaterialTheme.motionScheme
    NavHost(
        navController,
        startDestination = Routes.PROFILE_LIST,
        enterTransition = {
            slideInHorizontally(motion.defaultSpatialSpec<IntOffset>()) { it } +
                fadeIn(motion.defaultEffectsSpec())
        },
        exitTransition = {
            slideOutHorizontally(motion.defaultSpatialSpec<IntOffset>()) { -it / 4 } +
                fadeOut(motion.defaultEffectsSpec())
        },
        popEnterTransition = {
            slideInHorizontally(motion.defaultSpatialSpec<IntOffset>()) { -it / 4 } +
                fadeIn(motion.defaultEffectsSpec())
        },
        popExitTransition = {
            slideOutHorizontally(motion.defaultSpatialSpec<IntOffset>()) { it } +
                fadeOut(motion.defaultEffectsSpec())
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
