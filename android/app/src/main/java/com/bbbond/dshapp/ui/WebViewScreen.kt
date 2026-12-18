package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.NavigationPolicy
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import com.bbbond.dshapp.token.UrlNormalizer
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SDialog
import com.bbbond.dshapp.ui.smartisan.SDimen
import com.bbbond.dshapp.ui.smartisan.SPage
import com.bbbond.dshapp.ui.smartisan.SPressable
import com.bbbond.dshapp.ui.smartisan.SPrimaryButton
import com.bbbond.dshapp.ui.smartisan.SShape
import com.bbbond.dshapp.ui.smartisan.STextButton
import com.bbbond.dshapp.web.*
import com.bbbond.dshapp.web.ThemeColorBridge
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 工作区路由入口：解析连接并渲染原生 WebView 工作台。
 *
 * 单窗全屏与分屏共用同一实现；[active]/[pausedByMemory] 由根级 [WorkspaceHost] 按窗口角色传入，
 * 分屏里小窗不获得焦点、不弹权限/文件选择；内存压力时对副窗调用 WebView.onPause 并显示暂停角标。
 */
@Composable
fun WebViewScreen(
    profileId: String,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
    active: Boolean = true,
    pausedByMemory: Boolean = false,
    splitMode: Boolean = false,
    onEnterSplit: (() -> Unit)? = null,
    onExitSplit: (() -> Unit)? = null,
    onInactiveInteraction: () -> Unit = {},
    /** 根容器整体被表单页/列表页盖住（离屏保活）；只影响状态栏恢复，不销毁窗口。 */
    hidden: Boolean = false,
    /** 外层 Compose 缩放比例；AndroidView 的原生触摸分发不含这层变换，需要手动逆变换。 */
    renderScale: Float = 1f,
) {
    val resources = LocalResources.current
    val repo = ProfileRepository.get(LocalContext.current)
    val state by repo.state.collectAsState()
    val profile = state.profiles.firstOrNull { it.id == profileId }
    if (profile == null) {
        SPage {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    resources.getString(R.string.web_view_screen_the_connection_settings_were_deleted),
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = SColor.TextTitle),
                )
                Spacer(Modifier.height(12.dp))
                STextButton(resources.getString(R.string.vpn_workspace_gate_back_to_connections), onClick = onExit)
            }
        }
        return
    }
    key(profile.id, profile.baseUrl, profile.connectionMode) {
        if (profile.connectionMode == ConnectionMode.direct ||
            !CleartextGate.allowed(profile.baseUrl, profile.allowPrivateHttp)
        ) {
            HostedWebView(
                p = profile,
                allProfiles = state.profiles,
                repo = repo,
                onRebind = onRebind,
                onExit = onExit,
                active = active,
                pausedByMemory = pausedByMemory,
                splitMode = splitMode,
                onEnterSplit = onEnterSplit,
                onExitSplit = onExitSplit,
                onInactiveInteraction = onInactiveInteraction,
                hidden = hidden,
                renderScale = renderScale,
            )
        } else {
            VpnWorkspaceGate(profile, onEdit = { onRebind(profile.id) }, onExit = onExit) { network ->
                HostedWebView(
                    p = profile,
                    allProfiles = state.profiles,
                    repo = repo,
                    onRebind = onRebind,
                    onExit = onExit,
                    downloadNetwork = network,
                    active = active,
                    pausedByMemory = pausedByMemory,
                    splitMode = splitMode,
                    onEnterSplit = onEnterSplit,
                    onExitSplit = onExitSplit,
                    onInactiveInteraction = onInactiveInteraction,
                    hidden = hidden,
                    renderScale = renderScale,
                )
            }
        }
    }
}


/** 从 Compose 的 Context 链里找到宿主 Activity（LocalView 的 context 常被主题包装）。 */
private fun Context.findActivity(): Activity? {
    var context: Context? = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return context as? Activity
}

private class WorkspaceState {
    var webView: WebView? = null
    var blobBridge: BlobDownloadBridge? = null
    var blobUnsupported by mutableStateOf(false)
    var entryToken: String? = null
    /** 加密保存的令牌只作为 401 后的一次兜底，不主动重放。 */
    var savedEntryToken: String? = null
    /** 与令牌来源无关：本实例导航过认证入口后，成功进入稳定页面才清一次历史。 */
    var credentialHistoryPending = false
    var activeMainFrameUrl: String? = null
    var lastHttpStatus: Int? = null
    var lastHttpStatusUrl: String? = null
    var generation by mutableIntStateOf(0)
    var loading by mutableStateOf(true)
    var failure by mutableStateOf<Failure?>(null)
    /** 失败对应的主框架 URL：只用来判断“新导航是否该清掉旧提示”，尤其是 HTTP 错误早于 onPageStarted 到达时。 */
    var failureUrl: String? = null
    var rendererGone by mutableStateOf(false)
    /** 已保存令牌只允许在 401 时额外重试一次，避免循环重放。 */
    var savedTokenRetried = false
    /** 返回键退出工作台前的二次确认；网页历史内返回不受影响。 */
    var confirmExit by mutableStateOf(false)
    /** 仅由工厂线程写入的普通字段；在回调里再转成 Compose 状态，避免组合期写状态。 */
    var isolationFailed = false
    /** 网页通过 `<meta name="theme-color">` 声明的状态栏底色；null 表示回退到应用页面底色。 */
    var themeColor by mutableStateOf<Int?>(null)
}

/**
 * 原生 WebView 工作台。设计约束（§7、§8）：
 * - 不叠加持久原生工具栏；返回键先走网页历史，历史起点才退出到连接列表；
 * - 只在失败/离线/渲染进程退出时出现非遮挡式面板；
 * - WebView 实例由 Compose 之外的生命周期持有，旋转/折叠/分屏只改视口，不主动 reload；
 * - 每个连接在首次加载前绑定自己的 WebView Profile（若支持），否则共享存储并明示限制。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HostedWebView(
    p: ConnectionProfile,
    allProfiles: List<ConnectionProfile>,
    repo: ProfileRepository,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
    downloadNetwork: Network? = null,
    active: Boolean = true,
    pausedByMemory: Boolean = false,
    splitMode: Boolean = false,
    onEnterSplit: (() -> Unit)? = null,
    onExitSplit: (() -> Unit)? = null,
    onInactiveInteraction: () -> Unit = {},
    hidden: Boolean = false,
    renderScale: Float = 1f,
) {
    val resources = LocalResources.current
    val context = LocalContext.current
    // WebView 的客户端回调在 factory 里只绑定一次，用 State 读取最新的窗口角色/暂停态，
    // 避免切换主窗或内存降级后仍用创建时的旧值。
    val activeNow = rememberUpdatedState(active)
    val pausedNow = rememberUpdatedState(pausedByMemory)
    val onInactiveInteractionNow = rememberUpdatedState(onInactiveInteraction)
    val renderScaleNow = rememberUpdatedState(renderScale)
    val scope = remember(p.baseUrl) { TrustScope.from(p.baseUrl) }
    val capability = remember { WebViewSessions.capability(context) }
    var isolationFallback by remember { mutableStateOf(false) }
    val sessionPlan = remember(p.id) { WebViewSessions.prepare(context, p) }
    val configuredNotice = remember(p.id, allProfiles, capability) {
        WebViewSessions.limitationNotice(allProfiles, p, capability.multiProfileSupported)
    }
    val limitation = if (isolationFallback) {
        resources.getString(R.string.web_view_screen_this_device_could_not_enable_an_independent)
    } else {
        configuredNotice
    }
    var limitationDismissed by rememberSaveable(p.id) { mutableStateOf(false) }

    val host = remember { WorkspaceState() }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    // 网页用 blob: 生成的文件（DSH 的“下载”就是这种方式）由 JS 桥交回原生保存。
    val blobInbox = remember { BlobDownloadInbox() }
    var pendingDownload by remember { mutableStateOf<DownloadSpec?>(null) }
    var pendingDownloadAgent by remember { mutableStateOf<String?>(null) }
    var downloadMessage by remember { mutableStateOf<String?>(null) }
    // 刚刚保存成功的文件：提示条上的「打开」用它交给系统选择器。
    var lastSaved by remember { mutableStateOf<SavedFile?>(null) }
    val downloadSnackbar = remember { SnackbarHostState() }
    var lastUrl by rememberSaveable(p.id) { mutableStateOf<String?>(null) }
    val network by rememberNetworkSnapshot()
    val downloadScope = rememberCoroutineScope()
    val destroyed = remember { Collections.newSetFromMap(WeakHashMap<WebView, Boolean>()) }

    fun destroyOnce(web: WebView) {
        if (!destroyed.add(web)) return
        if (host.webView === web) {
            host.blobBridge?.close()
            host.blobBridge = null
        }
        WebViewHostTestHooks.detach(web)
        runCatching { (web.parent as? ViewGroup)?.removeView(web) }
        runCatching { web.stopLoading() }
        runCatching { web.webViewClient = WebViewClient() }
        runCatching { web.webChromeClient = null }
        runCatching { web.removeAllViews() }
        runCatching { web.destroy() }
    }

    fun handleRendererGone(web: WebView) {
        destroyOnce(web)
        if (host.webView === web) host.webView = null
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        pendingDownload = null
        host.loading = false
        host.failure = null
        host.failureUrl = null
        host.rendererGone = true
        host.generation++
    }

    fun startSave(spec: DownloadSpec, target: Uri, userAgent: String?) {
        val currentScope = scope ?: return
        // 先固定本次下载使用的 CookieManager（MULTI_PROFILE 时为该连接的 Profile），
        // 避免 SAF 选择期间 WebView 被重建后回落到默认存储、丢失登录态。
        val cookies = WebViewSessions.cookieManagerOrNull(host.webView)
        if (cookies == null) {
            downloadMessage = resources.getString(R.string.web_view_screen_could_not_read_this_connection_s_session)
            runCatching { context.contentResolver.delete(target, null, null) }
            return
        }
        val coordinator = DownloadCoordinator(
            resolver = context.contentResolver,
            scope = currentScope,
            cookieProvider = { url -> runCatching { cookies.getCookie(url) }.getOrNull() },
            connectionFactory = { url ->
                val connection = if (downloadNetwork != null) {
                    downloadNetwork.openConnection(url, Proxy.NO_PROXY)
                } else {
                    url.openConnection()
                }
                connection as HttpURLConnection
            },
        )
        downloadScope.launch {
            downloadMessage = resources.getString(R.string.web_view_screen_downloading)
            lastSaved = null
            val result = coordinator.save(spec, target, userAgent)
            if (result.outcome == DownloadOutcome.SAVED) {
                lastSaved = SavedFile(target, spec.mimeType, spec.suggestedName)
            }
            downloadMessage = result.message
        }
    }

    fun retry() {
        host.failure = null
        host.failureUrl = null
        host.loading = true
        val web = host.webView
        if (web == null) {
            host.rendererGone = false
            host.generation++
            return
        }
        val target = lastUrl
        // 首次加载就没成功时 WebView 可能停在 about:blank，reload 不会重新请求；
        // 这种情况回到最后可信地址，绝不回放启动令牌。
        web.loadUrl(target?.takeIf { scope?.isTrusted(it) == true } ?: p.baseUrl)
    }

    fun external(raw: String?) {
        val clean = raw?.let { NavigationPolicy.externalUrl(it, "token", host.entryToken ?: host.savedEntryToken) }
        if (clean.isNullOrBlank()) {
            downloadMessage = resources.getString(R.string.web_view_screen_blocked_an_external_link_that_could_not)
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean))
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) downloadMessage = resources.getString(R.string.web_view_screen_no_app_is_available_to_open_this)
    }

    fun openSaved(file: SavedFile) {
        lastSaved = null
        downloadScope.launch {
            downloadMessage = resources.getString(R.string.web_view_screen_preparing_to_open)
            val opened = SavedFileOpener.open(context, file)
            when (opened) {
                OpenSavedResult.OPENED -> {
                    // 系统选择器已接管，不需要再留提示。
                    downloadSnackbar.currentSnackbarData?.dismiss()
                    downloadMessage = null
                }
                OpenSavedResult.NO_HANDLER -> downloadMessage = resources.getString(R.string.web_view_screen_no_app_is_available_to_open_this_249)
                OpenSavedResult.COPY_FAILED -> downloadMessage = resources.getString(R.string.web_view_screen_could_not_read_the_saved_file_download)
                OpenSavedResult.SOURCE_UNREADABLE -> downloadMessage = resources.getString(R.string.web_view_screen_the_save_location_is_no_longer_available)
            }
        }
    }

    // 下载状态使用 Material Snackbar：短暂结果自动消失，下载中与需要用户操作的提示保持显示。
    LaunchedEffect(downloadMessage, lastSaved) {
        val message = downloadMessage ?: return@LaunchedEffect
        val savedFile = lastSaved
        val canOpen = message == resources.getString(R.string.web_view_screen_saved_to_the_selected_location) && savedFile != null
        val result = downloadSnackbar.showSnackbar(
            message = message,
            actionLabel = if (canOpen) resources.getString(R.string.profile_list_screen_open) else null,
            withDismissAction = true,
            duration = when {
                message == resources.getString(R.string.web_view_screen_downloading) || message == resources.getString(R.string.web_view_screen_preparing_to_open) -> SnackbarDuration.Indefinite
                message == resources.getString(R.string.web_view_screen_download_canceled) -> SnackbarDuration.Short
                canOpen -> SnackbarDuration.Long
                else -> SnackbarDuration.Long
            },
        )
        if (downloadMessage == message) downloadMessage = null
        if (result == SnackbarResult.ActionPerformed && canOpen) savedFile?.let { openSaved(it) }
    }

    fun openSettings(action: String) {
        val intent = Intent(action)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isFailure) {
            val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS)
            if (context !is Activity) fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
    }

    fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun permissionsForWebOrigin(requested: List<String>): List<String> = requested.filter { grant ->
        when (grant) {
            android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE -> hasPermission(Manifest.permission.CAMERA)
            android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE -> hasPermission(Manifest.permission.RECORD_AUDIO)
            else -> false
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (!activeNow.value) {
            // 选择期间该窗口已不是主窗：不把文件交给非活跃窗口。
            callback?.onReceiveValue(null)
            onInactiveInteractionNow.value()
            return@rememberLauncherForActivityResult
        }
        val uris = if (result.resultCode == Activity.RESULT_OK) collectDocumentUris(result.data) else null
        callback?.onReceiveValue(uris)
    }

    val downloadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spec = pendingDownload
        val agent = pendingDownloadAgent
        pendingDownload = null
        pendingDownloadAgent = null
        val target = result.data?.data
        if (spec == null) return@rememberLauncherForActivityResult
        if (!activeNow.value) {
            onInactiveInteractionNow.value()
            return@rememberLauncherForActivityResult
        }
        if (result.resultCode != Activity.RESULT_OK || target == null) {
            downloadMessage = resources.getString(R.string.web_view_screen_download_canceled)
            return@rememberLauncherForActivityResult
        }
        startSave(spec, target, agent)
    }

    val blobSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = blobInbox.pending.value
        blobInbox.pending.value = null
        if (pending == null) return@rememberLauncherForActivityResult
        val target = result.data?.data
        if (!activeNow.value) {
            onInactiveInteractionNow.value()
            return@rememberLauncherForActivityResult
        }
        if (result.resultCode != Activity.RESULT_OK || target == null) {
            downloadMessage = resources.getString(R.string.web_view_screen_download_canceled)
            return@rememberLauncherForActivityResult
        }
        val saved = runCatching {
            context.contentResolver.openOutputStream(target, "w")?.use { it.write(pending.bytes) }
                ?: error(resources.getString(R.string.web_view_screen_could_not_open_the_destination_file))
        }.isSuccess
        if (saved) {
            lastSaved = SavedFile(target, pending.mimeType, pending.fileName)
        }
        downloadMessage = if (saved) resources.getString(R.string.web_view_screen_saved_to_the_selected_location) else resources.getString(R.string.web_view_screen_could_not_save_please_retry)
    }

    // 桥收到内容后离开 JS 线程，在主线程弹 SAF 保存对话框。
    LaunchedEffect(blobInbox.pending.value) {
        val pending = blobInbox.pending.value ?: return@LaunchedEffect
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = pending.mimeType
            putExtra(Intent.EXTRA_TITLE, pending.fileName)
        }
        if (runCatching { blobSaveLauncher.launch(intent) }.isFailure) {
            blobInbox.pending.value = null
            downloadMessage = resources.getString(R.string.web_view_screen_no_file_saving_interface_is_available)
        }
    }
    LaunchedEffect(blobInbox.message.value) {
        blobInbox.message.value?.let {
            downloadMessage = it
            blobInbox.message.value = null
        }
    }

    if (!CleartextGate.allowed(p.baseUrl, p.allowPrivateHttp)) {
        BlockedCleartext(p.id, p.baseUrl, onRebind) { onExit() }
        return
    }

    LaunchedEffect(p.id) { runCatching { repo.markOpened(p.id) } }

    DisposableEffect(Unit) {
        onDispose {
            WebViewSessions.flush(host.webView)
            host.webView?.let { destroyOnce(it) }
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            pendingDownload = null
        }
    }

    // 非活跃窗口（分屏小窗、被隐藏的阵列窗口）不成为输入/焦点目标；权限与文件选择回调在客户端里拒绝。
    LaunchedEffect(active, host.generation) {
        val web = host.webView ?: return@LaunchedEffect
        web.isFocusable = active
        web.isFocusableInTouchMode = active
        web.descendantFocusability = if (active) ViewGroup.FOCUS_BEFORE_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        web.importantForAccessibility = if (active) {
            android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (!active) {
            runCatching { web.clearFocus() }
            // 窗口在文件选择期间失去主窗身份：立即以 null 结束等待，页面不会卡在“选择文件中”。
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
        }
    }

    // 只暂停该副窗，不调用全局 pauseTimers，不保证画面冻结或脚本停止。
    LaunchedEffect(pausedByMemory, host.generation) {
        val web = host.webView ?: return@LaunchedEffect
        runCatching {
            if (pausedByMemory) web.onPause() else web.onResume()
            WebViewHostTestHooks.memoryPauseObserver?.invoke(web, pausedByMemory)
        }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    host.webView?.onPause()
                    WebViewSessions.flush(host.webView)
                }
                // 内存降级中的副窗不因宿主回前台而恢复渲染，直到切为主窗或退出分屏。
                Lifecycle.Event.ON_RESUME -> if (!pausedNow.value) host.webView?.onResume()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = active && !host.confirmExit) {
        val web = host.webView
        if (host.entryToken == null && web != null && web.canGoBack()) {
            web.goBack()
        } else if (splitMode && onExitSplit != null) {
            // 分屏里网页历史到根：退出分屏回主窗全屏（其余窗口继续运行）。
            onExitSplit.invoke()
        } else {
            host.confirmExit = true
        }
    }
    if (host.confirmExit) {
        // 锤子对话框：标题 18sp 居中，主操作在最右（确认返回），次操作在左（留在页面），
        // 中间一项进入「分屏工作区」（仅全屏工作区；分屏内返回先退出分屏）。
        val canEnterSplit = !splitMode && onEnterSplit != null
        SDialog(
            title = resources.getString(R.string.web_view_screen_return_to_connections),
            body = resources.getString(R.string.web_view_screen_opening_this_connection_again_reloads_the_page),
            confirmText = resources.getString(R.string.web_view_screen_return),
            confirmTag = "web_exit_confirm",
            dismissText = resources.getString(R.string.web_view_screen_stay_on_page),
            neutralText = if (canEnterSplit) resources.getString(R.string.workspace_split_entry) else null,
            onNeutral = if (canEnterSplit) {
                { host.confirmExit = false; onEnterSplit?.invoke() }
            } else null,
            neutralTag = if (canEnterSplit) "web_enter_split" else null,
            onConfirm = {
                host.confirmExit = false
                onExit()
            },
            onDismiss = { host.confirmExit = false },
        )
    }

    // 状态栏/导航栏条带：网页声明了 theme-color 就用它，否则用 Smartisan 页面底色。
    val defaultBarColor = SColor.Page
    val barColor = host.themeColor?.let { Color(it) } ?: defaultBarColor
    // 离开工作台时恢复应用当前主题的状态栏图标明暗（Smartisan 页面可能已是深色）。
    val appDarkForBars = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val hostView = LocalView.current
    // 底色变化时同步状态栏图标的明暗，避免浅色底配白字、深色底配黑字。
    // 根容器被表单页/列表页盖住时主动恢复应用主题；分屏保活不会触发下面的 onDispose。
    LaunchedEffect(barColor, hostView, hidden, appDarkForBars) {
        val window = hostView.context.findActivity()?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, hostView).isAppearanceLightStatusBars =
            if (hidden) !appDarkForBars else barColor.luminance() > 0.5f
    }
    // 离开工作台时恢复应用主题的默认状态栏图标颜色。
    DisposableEffect(hostView, appDarkForBars) {
        onDispose {
            val activity = hostView.context.findActivity() ?: return@onDispose
            WindowCompat.getInsetsController(activity.window, hostView).isAppearanceLightStatusBars =
                !appDarkForBars
        }
    }

    Box(Modifier.fillMaxSize().background(barColor).testTag("web_workspace")) {
        key(host.generation) {
            if (!host.rendererGone) {
                AndroidView(
                    factory = { ctx ->
                        val plan = sessionPlan
                        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull()
                        val desktop = p.desktopSite || p.customUserAgent
                        val web = WebView(ctx)
                        // setProfile 必须发生在对该 WebView 做任何其他操作之前（包括 WebSettings）。
                        val isolated = WebViewSessions.applyProfile(web, plan)
                        host.isolationFailed = !isolated && plan.strategy == IsolationStrategy.MULTI_PROFILE
                        web.apply {
                            layoutParams = ViewGroup.LayoutParams(-1, -1)
                            setBackgroundColor(android.graphics.Color.WHITE)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                allowFileAccessFromFileURLs = false
                                allowUniversalAccessFromFileURLs = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                setSupportMultipleWindows(false)
                                javaScriptCanOpenWindowsAutomatically = false
                                mediaPlaybackRequiresUserGesture = true
                                setSupportZoom(true)
                                builtInZoomControls = desktop
                                displayZoomControls = false
                                if (desktop) {
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                }
                                UserAgentPolicy.forProfile(defaultUa, desktop)?.let { userAgentString = it }
                            }
                            host.blobBridge = BlobDownload.attach(
                                this, NavigationPolicy.origin(p.baseUrl),
                                onReady = {
                                    if (!activeNow.value) {
                                        // 小窗网页生成的文件下载同样被抑制，提示先切为主窗。
                                        onInactiveInteractionNow.value()
                                    } else if (blobInbox.offer(it)) {
                                        WebViewHostTestHooks.recordBlobDownload(it)
                                    }
                                },
                                onError = { blobInbox.message.value = it },
                            )
                            runCatching {
                                addJavascriptInterface(
                                    ThemeColorBridge { parsed -> host.themeColor = parsed },
                                    ThemeColorBridge.BRIDGE_NAME,
                                )
                            }
                            val cookies = WebViewSessions.cookieManager(this)
                            runCatching { cookies.setAcceptCookie(true) }
                            runCatching { cookies.setAcceptThirdPartyCookies(this, false) }
                            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                                if (!activeNow.value) {
                                    // 小窗里的下载请求不弹系统保存界面。
                                    onInactiveInteractionNow.value()
                                    return@setDownloadListener
                                }
                                val spec = DownloadPolicy.plan(url, contentDisposition, mimeType, scope)
                                when (spec.action) {
                                    DownloadAction.SAVE -> {
                                        pendingDownload = spec
                                        pendingDownloadAgent = userAgent
                                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                            addCategory(Intent.CATEGORY_OPENABLE)
                                            type = spec.mimeType
                                            putExtra(Intent.EXTRA_TITLE, spec.suggestedName)
                                        }
                                        if (runCatching { downloadLauncher.launch(intent) }.isFailure) {
                                            pendingDownload = null
                                            pendingDownloadAgent = null
                                            downloadMessage = resources.getString(R.string.web_view_screen_no_file_saving_interface_is_available)
                                        }
                                    }
                                    DownloadAction.REFUSE -> {
                                        pendingDownload = null
                                        downloadMessage = when (spec.reason) {
                                            DownloadReason.OUTSIDE_SCOPE -> resources.getString(R.string.web_view_screen_blocked_a_download_outside_the_trusted_scope)
                                            DownloadReason.BLOB -> if (host.blobBridge == null) BlobDownload.UNSUPPORTED_MESSAGE else resources.getString(R.string.web_view_screen_use_the_webpage_s_download_button_to)
                                            DownloadReason.DATA_URL -> resources.getString(R.string.web_view_screen_blocked_a_data_download)
                                            else -> resources.getString(R.string.web_view_screen_this_download_address_is_unsupported)
                                        }
                                    }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                                    if (!activeNow.value) {
                                        // 小窗不呈现权限请求：直接拒绝并提示切为主窗，避免后台网页卡在等待授权。
                                        runCatching { request.deny() }
                                        onInactiveInteractionNow.value()
                                        return
                                    }
                                    // 只对可信 Origin 放行，且依赖系统运行时权限；拒绝时回调一次，不留悬挂请求。
                                    val trustedOrigin = scope?.sameOrigin(request.origin.toString()) == true
                                    val grants = if (trustedOrigin) permissionsForWebOrigin(request.resources.toList()) else emptyList()
                                    if (grants.isEmpty()) {
                                        runCatching { request.deny() }
                                        return
                                    }
                                    runCatching { request.grant(grants.toTypedArray()) }
                                }
                                override fun onShowFileChooser(
                                    view: WebView,
                                    filePathCallback: ValueCallback<Array<Uri>>,
                                    fileChooserParams: FileChooserParams,
                                ): Boolean {
                                    if (!activeNow.value) {
                                        // 小窗不打开系统文档选择器：立即以 null 回调结束请求并提示。
                                        runCatching { filePathCallback.onReceiveValue(null) }
                                        onInactiveInteractionNow.value()
                                        return true
                                    }
                                    pendingFileCallback?.onReceiveValue(null)
                                    pendingFileCallback = null
                                    pendingFileCallback = filePathCallback
                                    val intent = documentsIntent(fileChooserParams)
                                    if (runCatching { fileLauncher.launch(intent) }.isFailure) {
                                        pendingFileCallback = null
                                        filePathCallback.onReceiveValue(null)
                                    }
                                    // 始终返回 true：即使启动失败也已经回调 null，页面不会卡在“选择文件中”。
                                    return true
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                private fun allowsRequest(url: String) =
                                    CleartextGate.allowsWebRequest(url, scope, p.allowPrivateHttp)

                                private fun reportBlockedCleartext() {
                                    host.failure = Failure(FailureKind.BLOCKED_SCOPE, detail = resources.getString(R.string.web_view_screen_blocked_an_http_request_outside_this_connection))
                                    host.failureUrl = null
                                    host.loading = false
                                }

                                private fun reportUnsupportedHttpAuthentication() {
                                    host.failure = Failure(FailureKind.HTTP_AUTH_UNSUPPORTED)
                                    host.failureUrl = null
                                    host.loading = false
                                }

                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (allowsRequest(request.url.toString())) return null
                                    return WebResourceResponse(
                                        "text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                                        ByteArrayInputStream(ByteArray(0)),
                                    )
                                }

                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val decision = NavigationRules.decide(
                                        rawUrl = request.url?.toString(),
                                        scope = scope,
                                        isMainFrame = request.isForMainFrame,
                                        hasGesture = request.hasGesture(),
                                        allowExternal = p.openExternalLinksInBrowser,
                                    )
                                    return when (decision.action) {
                                        NavAction.LOAD -> {
                                            val blocked = !allowsRequest(request.url.toString())
                                            if (blocked && request.isForMainFrame) reportBlockedCleartext()
                                            blocked
                                        }
                                        NavAction.EXTERNAL -> {
                                            external(request.url?.toString())
                                            true
                                        }
                                        NavAction.BLOCK -> {
                                            val blocked = when (decision.reason) {
                                                NavReason.EXTERNAL_ORIGIN -> resources.getString(R.string.web_view_screen_blocked_a_cross_origin_automatic_redirect)
                                                NavReason.OUTSIDE_MOUNT -> resources.getString(R.string.web_view_screen_blocked_an_automatic_redirect_outside_the_mount)
                                                NavReason.UNSAFE_SCHEME -> resources.getString(R.string.web_view_screen_blocked_an_unsafe_link)
                                                else -> resources.getString(R.string.web_view_screen_this_link_was_blocked)
                                            }
                                            host.failure = Failure(FailureKind.BLOCKED_SCOPE, detail = blocked)
                                            host.failureUrl = null
                                            host.loading = false
                                            true
                                        }
                                    }
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                    if (!allowsRequest(url)) {
                                        view.stopLoading()
                                        reportBlockedCleartext()
                                        return
                                    }
                                    host.activeMainFrameUrl = url
                                    host.blobUnsupported = host.blobBridge == null
                                    host.loading = true
                                    // 新页面可能不声明主题色：先回退到默认底色，等 onPageFinished 注入脚本后再更新。
                                    host.themeColor = null
                                    if (host.isolationFailed && !isolationFallback) isolationFallback = true
                                    // HTTP 错误可能早于 onPageStarted 到达（真机 WebView 156 已验证）：
                                    // 只有确认是“另一个 URL”的新导航时才清旧提示，避免把本次错误抹掉。
                                    if (host.failure != null && host.failure?.kind != FailureKind.BLOCKED_SCOPE &&
                                        host.failureUrl != null && host.failureUrl != url
                                    ) {
                                        host.failure = null
                                        host.failureUrl = null
                                    }
                                    if (scope?.isTrusted(url) == true && TokenUrl.parse(url)?.credentialParamName == null) {
                                        // 只保存去掉 fragment 与已知敏感 query 的稳定地址，避免进程恢复时
                                        // 把会话参数写进 Android 保存的实例状态。
                                        UrlNormalizer.normalize(url)?.baseUrl?.let { lastUrl = it }

                                    }
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    host.loading = false
                                    host.blobUnsupported = host.blobBridge == null
                                    WebViewSessions.flush(view)
                                    // 读取并持续跟踪网页的 theme-color，用于填充状态栏；失败时保持默认底色。
                                    runCatching { view.evaluateJavascript(ThemeColorBridge.SCRIPT, null) }
                                    // 带启动令牌的入口在第一次成功跳转后清一次历史，避免返回时再次携带凭据；
                                    // 只清一次，否则后续用户点击形成的正常历史也会被抹掉。
                                    // 401 启动恢复后，旧页面的 onPageFinished 仍可能到达；不能把它当成认证成功。
                                    val errorPage = host.lastHttpStatusUrl == url && (host.lastHttpStatus ?: 0) in 400..599
                                    if (host.credentialHistoryPending && host.activeMainFrameUrl == url &&
                                        view.url == url && host.failure == null && !errorPage &&
                                        scope?.isTrusted(url) == true
                                    ) {
                                        view.clearHistory()
                                        host.credentialHistoryPending = false
                                        host.entryToken = null
                                        // 保留加密保存的令牌用于“本会话仅一次”的 401 恢复与脱敏；
                                        // 是否已重试由 savedTokenRetried 控制，绝不循环回放。
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    response: WebResourceResponse,
                                ) {
                                    if (!request.isForMainFrame || scope?.isTrusted(request.url?.toString()) != true) return
                                    host.lastHttpStatus = response.statusCode
                                    host.lastHttpStatusUrl = request.url?.toString()
                                    FailureClassifier.fromHttpStatus(response.statusCode)?.let { classified ->
                                        // 网页登录态失效时，只回放“加密保存”的令牌一次；临时入口失败不重复发送。
                                        val token = host.savedEntryToken
                                        val unsupportedChallenge = HttpAuthentication.hasUnsupportedChallenge(response.responseHeaders.orEmpty().entries
                                            .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) || it.key.equals("Proxy-Authenticate", ignoreCase = true) }
                                            .map { it.value })
                                        if (classified.kind == FailureKind.AUTH && unsupportedChallenge) {
                                            reportUnsupportedHttpAuthentication()
                                            return
                                        }
                                        if (classified.kind == FailureKind.AUTH && token != null && !host.savedTokenRetried) {
                                            host.savedTokenRetried = true
                                            host.entryToken = token
                                            host.failure = null
                                            host.failureUrl = null
                                            host.loading = true
                                            val entry = TokenUrl.assemble(p.baseUrl, "token", token)
                                            host.credentialHistoryPending = true
                                            host.activeMainFrameUrl = entry
                                            view.loadUrl(entry)
                                            return
                                        }
                                        host.failure = classified
                                        host.failureUrl = request.url?.toString()
                                        host.loading = false
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    error: WebResourceError,
                                ) {
                                    if (!request.isForMainFrame) return
                                    val description = runCatching { error.description?.toString() }.getOrNull()
                                    if (description?.contains("ERR_ABORTED", ignoreCase = true) == true) return
                                    host.failure = FailureClassifier.fromWebViewError(error.errorCode, description)
                                    host.failureUrl = request.url?.toString()
                                    host.loading = false
                                }

                                override fun onReceivedSslError(
                                    view: WebView,
                                    handler: SslErrorHandler,
                                    error: android.net.http.SslError,
                                ) {
                                    // 设计约束：TLS 错误一律拒绝，不提供“继续访问”。
                                    handler.cancel()
                                    host.loading = false
                                    host.failure = Failure(FailureKind.TLS)
                                    host.failureUrl = runCatching { view.url }.getOrNull()
                                }

                                override fun onReceivedHttpAuthRequest(
                                    view: WebView,
                                    handler: HttpAuthHandler,
                                    host: String,
                                    realm: String,
                                ) {
                                    // 回调缺少挑战 URL/scheme/port，无法证明精确 Origin；一律拒绝代答。
                                    handler.cancel()
                                    reportUnsupportedHttpAuthentication()
                                }

                                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                    handleRendererGone(view)
                                    return true
                                }
                            }
                            WebViewHostTestHooks.attach(this) { handleRendererGone(it) }
                            // 诊断/测试按连接定位分屏里的具体 WebView；不影响网页内容。
                            tag = "workspace_web_${p.id}"
                            // 非活跃窗口默认不可聚焦：小窗点击只用于交换主窗，不唤起键盘/输入。
                            isFocusable = activeNow.value
                            isFocusableInTouchMode = activeNow.value
                            descendantFocusability = if (activeNow.value) {
                                ViewGroup.FOCUS_BEFORE_DESCENDANTS
                            } else {
                                ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            }
                            host.webView = this
                            val transient = TransientEntries.take(p.id, p.baseUrl)?.takeIf { scope?.isTrusted(it) == true }
                            // 保存的令牌不主动拼到每次入口；先走稳定 baseUrl，只有 401 时才用一次。
                            val saved = if (transient == null) {
                                runCatching { repo.savedEntryUrl(p.id) }
                                    .onFailure {
                                        // 解密失败/KeyStore 不可用：保留配置，加载稳定地址并提示重新填写。
                                        host.failure = Failure(FailureKind.AUTH, detail = "saved-token-unreadable")
                                    }
                                    .getOrNull()
                            } else null
                            host.entryToken = transient?.let { TokenUrl.parse(it)?.token }
                            host.credentialHistoryPending = transient != null
                            host.savedEntryToken = saved?.takeIf { scope?.isTrusted(it) == true }
                                ?.let { TokenUrl.parse(it)?.token }
                            val restored = lastUrl?.takeIf { scope?.isTrusted(it) == true }
                            // 保存的令牌不主动拼到入口：先走稳定 baseUrl；只有主框架 401 时才恢复一次，
                            // 避免每次打开都重复交换令牌，也避免服务端把令牌当一次性凭据时误用。
                            loadUrl(transient ?: restored ?: p.baseUrl)
                        }
                        ScaledTouchWebViewContainer(ctx, web).also {
                            it.setRenderScale(renderScaleNow.value)
                        }
                    },
                    update = { container -> container.setRenderScale(renderScaleNow.value) },
                    modifier = Modifier.fillMaxSize()
                        .then(
                            // 分屏里 IME 只让整个分屏页上移，不压缩 WebView 的布局视口；
                            // 全屏工作区保持原来的 adjustResize 行为。
                            if (splitMode) Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                            else Modifier.safeDrawingPadding(),
                        )
                        .testTag("web_content"),
                )
            }
        }

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        ) {
            // 顶部 2dp 细蓝线代替 M3 的 LinearProgressIndicator；进度语义保留为 Indeterminate。
            if (host.loading && !host.rendererGone) {
                SWebProgressLine(Modifier.fillMaxWidth().testTag("web_progress"))
            }
            if (host.blobUnsupported && !host.rendererGone) {
                SWebNotice(
                    title = resources.getString(R.string.web_view_screen_this_webview_cannot_download_securely_inside_the),
                    body = resources.getString(R.string.web_view_screen_update_system_webview_and_reopen_the_connection),
                    testTag = "web_download_unsupported",
                ) {}
            }
            if (!network.online) {
                SWebNotice(
                    title = resources.getString(R.string.web_view_screen_network_disconnected),
                    body = resources.getString(R.string.web_view_screen_the_page_and_your_input_are_kept),
                    testTag = "web_offline",
                    tone = SWebNoticeTone.Warning,
                ) {
                    SWebTextAction(resources.getString(R.string.settings_screen_retry)) { retry() }
                    SWebTextAction(resources.getString(R.string.web_view_screen_network_settings)) { openSettings(Settings.ACTION_WIRELESS_SETTINGS) }
                }
            }
            if (!limitationDismissed && limitation != null) {
                SWebNotice(
                    title = resources.getString(R.string.web_view_screen_this_device_cannot_fully_isolate_connections_on),
                    body = limitation,
                    testTag = "web_session_notice",
                ) {
                    SWebTextAction(resources.getString(R.string.web_view_screen_got_it)) { limitationDismissed = true }
                }
            }
        }

        if (host.rendererGone) {
            SWebPanel(Modifier.align(Alignment.Center).padding(horizontal = 24.dp).testTag("web_renderer_gone")) {
                SWebPanelTitle(resources.getString(R.string.web_view_screen_the_web_rendering_process_exited))
                SWebPanelBody(resources.getString(R.string.web_view_screen_you_can_reopen_the_connection_current_page))
                SWebPanelPrimary(
                    text = resources.getString(R.string.web_view_screen_reopen_this_connection),
                    modifier = Modifier.testTag("web_renderer_recover"),
                ) {
                    host.rendererGone = false
                    host.failure = null
                    host.loading = true
                    host.generation++
                }
                STextButton(resources.getString(R.string.vpn_workspace_gate_back_to_connections), onClick = { host.confirmExit = true })
            }
        }

        host.failure?.let { current ->
            val authFailure = current.kind == FailureKind.AUTH
            SWebPanel(
                Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("web_error"),
            ) {
                SWebPanelTitle(FailureMessages.title(current, p.connectionMode))
                FailureMessages.hint(current, p.connectionMode)?.let { SWebPanelBody(it) }
                // 登录失效时主操作是重新绑定；其他失败的主操作是重试（tag 跟着可点的那个按钮走）。
                SWebPanelPrimary(
                    text = if (authFailure) resources.getString(R.string.web_view_screen_update_connection) else resources.getString(R.string.settings_screen_retry),
                    modifier = if (authFailure) Modifier else Modifier.testTag("web_retry"),
                ) {
                    if (authFailure) onRebind(p.id) else retry()
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (authFailure) {
                        STextButton(resources.getString(R.string.settings_screen_retry), Modifier.testTag("web_retry"), onClick = { retry() })
                    }
                    if (FailureMessages.offersNetworkSettings(current)) {
                        STextButton(resources.getString(R.string.web_view_screen_network_settings), onClick = { openSettings(Settings.ACTION_WIRELESS_SETTINGS) })
                    }
                    if (FailureMessages.offersVpnSettings(current, p.connectionMode)) {
                        STextButton(resources.getString(R.string.web_view_screen_vpn_settings), onClick = { openSettings(Settings.ACTION_VPN_SETTINGS) })
                    }
                    STextButton(resources.getString(R.string.web_view_screen_close), onClick = { host.failure = null })
                }
            }
        }

        // 下载提示：底部白卡浮层（圆角 6、0.8dp 描边、14sp），下载中在卡片顶部显示 2dp 细蓝线。
        SWebDownloadToast(
            hostState = downloadSnackbar,
            modifier = Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun BlockedCleartext(
    profileId: String,
    baseUrl: String,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
) {
    val resources = LocalResources.current
    SPage {
        Box(Modifier.fillMaxSize().testTag("web_cleartext_blocked"), contentAlignment = Alignment.Center) {
            SWebPanel(Modifier.padding(horizontal = 24.dp)) {
                SWebPanelTitle(resources.getString(R.string.web_view_screen_plain_http_connection_blocked))
                SWebPanelBody(resources.getString(R.string.web_view_screen_this_connection_uses_http_enable_allow_plain))
                Text(
                    baseUrl,
                    modifier = Modifier.fillMaxWidth(),
                    style = TextStyle(fontSize = 12.sp, color = SColor.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SWebPanelPrimary(text = resources.getString(R.string.bind_screen_edit_connection)) { onRebind(profileId) }
                STextButton(resources.getString(R.string.vpn_workspace_gate_back_to_connections), onClick = onExit)
            }
        }
    }
}

// ---------------------------------------------------------------- 工作台浮层（锤子风格）

/** 浮层白卡的正文色：规范里的对话框正文 `#656565`。 */
private val SWebPanelBodyColor = Color(0xFF656565)

/**
 * 工作台浮层白卡（加载失败、渲染进程退出、明文被拦）：圆角 10、0.8dp 描边、
 * 极淡投影；标题 17sp 居中、正文 13sp `#656565`；主操作收窄到 260dp，不整屏拉伸。
 */
@Composable
private fun SWebPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .shadow(
                elevation = 10.dp,
                shape = SShape.Card,
                ambientColor = Color.Black.copy(alpha = 0.06f),
                spotColor = Color.Black.copy(alpha = 0.06f),
            )
            .clip(SShape.Card)
            .background(SColor.Card)
            .border(0.8.dp, SColor.Border, SShape.Card)
            .padding(horizontal = 18.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun SWebPanelTitle(text: String, maxLines: Int = 3) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth(),
        style = TextStyle(
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = SColor.TextTitle,
            lineHeight = 24.sp,
        ),
        textAlign = TextAlign.Center,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun SWebPanelBody(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth(),
        style = TextStyle(fontSize = 13.sp, color = SWebPanelBodyColor, lineHeight = 20.sp),
    )
}

/** 浮层主按钮：按规范收窄到 260dp 左右，窄屏上按可用宽度收缩。 */
@Composable
private fun SWebPanelPrimary(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    SPrimaryButton(
        text = text,
        modifier = modifier.widthIn(max = 260.dp).fillMaxWidth(),
        onClick = onClick,
    )
}

/**
 * 工作台浮层提示（断网、同主机隔离限制）。锤子没有 notice/banner 组件，
 * 这里按「白底或暖黄底 + 0.8dp 描边 + 圆角 6」推导：标题 13sp、正文 12sp，
 * 操作用 12sp 蓝字。
 */
@Composable
private fun SWebNotice(
    title: String,
    body: String,
    testTag: String,
    tone: SWebNoticeTone = SWebNoticeTone.Neutral,
    modifier: Modifier = Modifier,
    actions: (@Composable () -> Unit)? = null,
) {
    val background = when (tone) {
        SWebNoticeTone.Neutral -> SColor.Card
        SWebNoticeTone.Warning -> SColor.ToastBg
    }
    val stroke = when (tone) {
        SWebNoticeTone.Neutral -> SColor.Border
        SWebNoticeTone.Warning -> Color(0xFFEDE0C6)
    }
    val titleColor = when (tone) {
        SWebNoticeTone.Neutral -> SColor.TextBody
        SWebNoticeTone.Warning -> SColor.ToastText
    }
    val bodyColor = when (tone) {
        SWebNoticeTone.Neutral -> SColor.TextSubtitle
        SWebNoticeTone.Warning -> SColor.ToastText
    }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = SDimen.CardMargin, vertical = 6.dp)
            .clip(SShape.Control)
            .background(background)
            .border(0.8.dp, stroke, SShape.Control)
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 6.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = titleColor))
        Text(body, style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = bodyColor))
        if (actions != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
        }
    }
}

private enum class SWebNoticeTone { Neutral, Warning }

/** 提示条 / 下载浮层里的文字操作：12–14sp 蓝字，按下瞬变换深，没有 ripple。 */
@Composable
private fun SWebTextAction(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 12.sp,
    onClick: () -> Unit,
) {
    SPressable(onClick = onClick, modifier = modifier) { pressed ->
        Box(Modifier.heightIn(min = 36.dp).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text,
                style = TextStyle(
                    fontSize = fontSize,
                    fontWeight = FontWeight.SemiBold,
                    color = if (pressed) SColor.BluePressed else SColor.BlueText,
                ),
            )
        }
    }
}

/**
 * 顶部加载进度：锤子没有 M3 的 LinearProgressIndicator 造型，这里用 2dp 细蓝线，
 * 进度语义保留为 Indeterminate（`web_progress` tag 由调用方加在节点上）。
 */
@Composable
private fun SWebProgressLine(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "webProgress")
    val fraction by transition.animateFloat(
        initialValue = 0.12f,
        targetValue = 0.58f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "webProgressFraction",
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(SColor.Divider)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
    ) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(SColor.BlueTop))
    }
}

/**
 * 底部下载浮层：白底卡片、圆角 6、0.8dp 描边、14sp 正文，操作文字按钮在右。
 * 沿用 [SnackbarHostState] 的 API，`showSnackbar(...)` 的 Short/Long/Indefinite 语义与
 * action 结果不变；下载中（常驻且无 action）在卡片顶部显示 2dp 细蓝线。
 */
@Composable
private fun SWebDownloadToast(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val data = hostState.currentSnackbarData
    LaunchedEffect(data) {
        if (data == null) return@LaunchedEffect
        val millis = when (data.visuals.duration) {
            SnackbarDuration.Short -> 4_000L
            SnackbarDuration.Long -> 10_000L
            SnackbarDuration.Indefinite -> Long.MAX_VALUE
        }
        if (millis != Long.MAX_VALUE) {
            delay(millis)
            data.dismiss()
        }
    }
    Box(modifier, contentAlignment = Alignment.BottomCenter) {
        data?.let { current ->
            Column(
                Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .shadow(
                        elevation = 8.dp,
                        shape = SShape.Control,
                        ambientColor = Color.Black.copy(alpha = 0.06f),
                        spotColor = Color.Black.copy(alpha = 0.06f),
                    )
                    .clip(SShape.Control)
                    .background(SColor.Card)
                    .border(0.8.dp, SColor.Border, SShape.Control),
            ) {
                if (current.visuals.duration == SnackbarDuration.Indefinite &&
                    current.visuals.actionLabel == null
                ) {
                    SWebProgressLine()
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        current.visuals.message,
                        modifier = Modifier.weight(1f).padding(vertical = 10.dp).testTag("web_download_message"),
                        style = TextStyle(fontSize = 14.sp, color = SColor.TextBody, lineHeight = 20.sp),
                    )
                    current.visuals.actionLabel?.let { label ->
                        SWebTextAction(label, fontSize = 14.sp) { current.performAction() }
                    }
                    SPressable(onClick = { current.dismiss() }) { pressed ->
                        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = resources.getString(R.string.web_view_screen_close),
                                tint = if (pressed) SColor.TextBody else SColor.TextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberNetworkSnapshot(): State<NetworkSnapshot> {
    val context = LocalContext.current
    return produceState(initialValue = NetworkStatusReader.snapshot(context)) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@produceState
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                value = NetworkStatusReader.snapshot(context)
            }

            override fun onLost(network: Network) {
                value = NetworkStatusReader.snapshot(context)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                value = NetworkStatusReader.snapshot(context)
            }
        }
        if (runCatching { manager.registerDefaultNetworkCallback(callback) }.isFailure) return@produceState
        awaitDispose { runCatching { manager.unregisterNetworkCallback(callback) } }
    }
}

/** 只用系统 DocumentsUI：ACTION_OPEN_DOCUMENT + CATEGORY_OPENABLE，返回的只能是文档，不会是目录。 */
private fun documentsIntent(params: WebChromeClient.FileChooserParams): Intent {
    val types = params.acceptTypes
        .flatMap { it.split(',') }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { if (it.startsWith('.')) mimeForExtension(it) else it }
        .filter { it.contains('/') && !it.contains(Regex("[\\r\\n]")) }
        .distinct()
    val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
    return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        if (types.isEmpty() || types.any { it == "*/*" }) {
            type = "*/*"
        } else {
            type = types.first()
            if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        }
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
    }
}

private fun mimeForExtension(extension: String): String = when (extension.lowercase()) {
    ".txt" -> "text/plain"
    ".csv" -> "text/csv"
    ".json" -> "application/json"
    ".pdf" -> "application/pdf"
    ".png" -> "image/png"
    ".jpg", ".jpeg" -> "image/jpeg"
    ".gif" -> "image/gif"
    ".webp" -> "image/webp"
    ".zip" -> "application/zip"
    else -> "*/*"
}

/** 取消时返回 null，保证 onShowFileChooser 的回调只完成一次；只接受 content:// 文档。 */
private fun collectDocumentUris(intent: Intent?): Array<Uri>? {
    if (intent == null) return null
    val collected = LinkedHashSet<Uri>()
    intent.clipData?.let { clip ->
        for (index in 0 until clip.itemCount) {
            clip.getItemAt(index)?.uri?.let { collected += it }
        }
    }
    intent.data?.let { collected += it }
    val documents = collected.filter { it.scheme == "content" }
    return documents.takeIf { it.isNotEmpty() }?.toTypedArray()
}

/**
 * 仅测试/诊断：让仪器测试能在真实设备上走一次与 onRenderProcessGone 相同的恢复路径，
 * 不需要真的杀死 renderer 进程。生产代码不暴露给网页，也不参与导航。
 */
/** JS 桥与 Compose 之间的投递盒：桥只写状态，界面负责弹 SAF 与提示。 */
internal class BlobDownloadInbox {
    val pending = mutableStateOf<com.bbbond.dshapp.web.PendingBlobDownload?>(null)
    val message = mutableStateOf<String?>(null)

    fun offer(download: PendingBlobDownload): Boolean {
        if (pending.value != null) {
            message.value = BlobDownload.BUSY_MESSAGE
            return false
        }
        pending.value = download
        return true
    }
}

object WebViewHostTestHooks {
    @Volatile
    var memoryPauseObserver: ((WebView, Boolean) -> Unit)? = null

    @Volatile
    private var attached: Pair<WebView, (WebView) -> Unit>? = null

    fun attach(view: WebView, trigger: (WebView) -> Unit) {
        attached = view to trigger
    }

    fun detach(view: WebView) {
        if (attached?.first === view) attached = null
    }

    /** 记录 JS 桥交回的 blob 内容，供仪器测试断言“网页生成的文件确实到达原生”。 */
    @Volatile
    private var blobSink: ((com.bbbond.dshapp.web.PendingBlobDownload) -> Unit)? = null

    fun watchBlobDownloads(sink: ((com.bbbond.dshapp.web.PendingBlobDownload) -> Unit)?) { blobSink = sink }

    fun recordBlobDownload(pending: com.bbbond.dshapp.web.PendingBlobDownload) {
        blobSink?.invoke(pending)
    }

    fun triggerRendererGone(): Boolean {
        val current = attached ?: return false
        current.second(current.first)
        return true
    }
}


/**
 * AndroidView 跑在 Compose 的 AndroidViewsHandler 里，触摸分发走 Android 原生 View 坐标；
 * 外层的 Compose graphicsLayer 缩放（workspaceViewport）只参与绘制，不会出现在
 * View.dispatchTouchEvent 的坐标里。这里在把事件交给 WebView 前按当前缩放比例逆变换，
 * 让点击命中的位置与屏幕上看到的位置一致。只在分屏缩放时生效，全屏 scale=1 原样透传。
 */
private class ScaledTouchWebViewContainer(
    context: android.content.Context,
    val web: WebView,
) : android.widget.FrameLayout(context) {
    private var inverseScale = 1f

    init {
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setRenderScale(scale: Float) {
        inverseScale = if (scale > 0.0001f && scale != 1f) 1f / scale else 1f
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (inverseScale == 1f) return super.dispatchTouchEvent(event)
        val copy = android.view.MotionEvent.obtain(event)
        try {
            copy.transform(android.graphics.Matrix().apply {
                setScale(inverseScale, inverseScale)
            })
            return super.dispatchTouchEvent(copy)
        } finally {
            copy.recycle()
        }
    }
}
