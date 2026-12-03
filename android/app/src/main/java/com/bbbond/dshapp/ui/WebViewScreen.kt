package com.bbbond.dshapp.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.webkit.HttpAuthHandler
import android.provider.Settings
import android.view.ViewGroup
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
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.token.NavigationPolicy
import com.bbbond.dshapp.token.UrlNormalizer
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import com.bbbond.dshapp.web.*
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.util.Collections
import java.util.WeakHashMap

@Composable
fun WebViewScreen(profileId: String, onRebind: (String) -> Unit, onExit: () -> Unit) {
    val repo = ProfileRepository.get(LocalContext.current)
    val state by repo.state.collectAsState()
    val profile = state.profiles.firstOrNull { it.id == profileId }
    if (profile == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("连接配置已删除")
                TextButton(onClick = onExit) { Text("返回连接列表") }
            }
        }
        return
    }
    key(profile.id, profile.baseUrl, profile.connectionMode) {
        if (profile.connectionMode == ConnectionMode.direct ||
            !CleartextGate.allowed(profile.baseUrl, profile.allowPrivateHttp)
        ) {
            HostedWebView(profile, state.profiles, repo, onRebind, onExit)
        } else {
            VpnWorkspaceGate(profile, onEdit = { onRebind(profile.id) }, onExit = onExit) { network ->
                HostedWebView(profile, state.profiles, repo, onRebind, onExit, network)
            }
        }
    }
}

private class WorkspaceState {
    var webView: WebView? = null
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
) {
    val context = LocalContext.current
    val auth = rememberBrowserAuth()
    val scope = remember(p.baseUrl) { TrustScope.from(p.baseUrl) }
    val capability = remember { WebViewSessions.capability(context) }
    var isolationFallback by remember { mutableStateOf(false) }
    val sessionPlan = remember(p.id) { WebViewSessions.prepare(context, p) }
    val configuredNotice = remember(p.id, allProfiles, capability) {
        WebViewSessions.limitationNotice(allProfiles, p, capability.multiProfileSupported)
    }
    val limitation = if (isolationFallback) {
        "此设备未能为该连接启用独立 WebView 配置，登录状态可能与其他连接共用。"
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
    var downloadFallbackAvailable by remember { mutableStateOf(false) }
    val downloadSnackbar = remember { SnackbarHostState() }
    var lastUrl by rememberSaveable(p.id) { mutableStateOf<String?>(null) }
    val network by rememberNetworkSnapshot()
    val downloadScope = rememberCoroutineScope()
    val destroyed = remember { Collections.newSetFromMap(WeakHashMap<WebView, Boolean>()) }

    fun destroyOnce(web: WebView) {
        if (!destroyed.add(web)) return
        WebViewHostTestHooks.detach(web)
        runCatching { (web.parent as? ViewGroup)?.removeView(web) }
        runCatching { web.stopLoading() }
        runCatching { web.webViewClient = WebViewClient() }
        runCatching { web.webChromeClient = null }
        runCatching { web.removeAllViews() }
        runCatching { web.destroy() }
    }

    fun handleRendererGone(web: WebView) {
        auth.cancel()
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
            downloadMessage = "无法读取此连接的会话，已取消下载"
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
            downloadMessage = "正在下载…"
            val result = coordinator.save(spec, target, userAgent)
            downloadMessage = result.message
            downloadFallbackAvailable = false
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
            downloadMessage = "已阻止无法安全打开的外部链接"
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean))
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        if (!opened) downloadMessage = "没有可以打开此链接的应用"
    }

    // 下载状态使用 Material Snackbar：短暂结果自动消失，下载中与需要用户操作的提示保持显示。
    LaunchedEffect(downloadMessage, downloadFallbackAvailable) {
        val message = downloadMessage ?: return@LaunchedEffect
        val hasFallback = downloadFallbackAvailable
        val result = downloadSnackbar.showSnackbar(
            message = message,
            actionLabel = if (hasFallback) "在浏览器打开" else null,
            withDismissAction = true,
            duration = when {
                hasFallback || message == "正在下载…" -> SnackbarDuration.Indefinite
                message == "已取消下载" || message == "已保存到所选位置" -> SnackbarDuration.Short
                else -> SnackbarDuration.Long
            },
        )
        if (downloadMessage == message) downloadMessage = null
        downloadFallbackAvailable = false
        if (hasFallback && result == SnackbarResult.ActionPerformed) external(p.baseUrl)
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
        if (result.resultCode != Activity.RESULT_OK || target == null) {
            downloadMessage = "已取消下载"
            return@rememberLauncherForActivityResult
        }
        startSave(spec, target, agent)
    }

    val blobSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val pending = blobInbox.pending.value
        blobInbox.pending.value = null
        if (pending == null) return@rememberLauncherForActivityResult
        val target = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || target == null) {
            downloadMessage = "已取消下载"
            return@rememberLauncherForActivityResult
        }
        val saved = runCatching {
            context.contentResolver.openOutputStream(target, "w")?.use { it.write(pending.bytes) }
                ?: error("无法打开目标文件")
        }.isSuccess
        downloadMessage = if (saved) "已保存到所选位置" else "保存失败，请重试"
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
            downloadMessage = "没有可用的文件保存界面"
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
            auth.cancel()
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
                Lifecycle.Event.ON_RESUME -> host.webView?.onResume()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = !host.confirmExit) {
        val web = host.webView
        if (host.entryToken == null && web != null && web.canGoBack()) {
            web.goBack()
        } else {
            host.confirmExit = true
        }
    }
    if (host.confirmExit) {
        AlertDialog(
            onDismissRequest = { host.confirmExit = false },
            title = { Text("返回连接列表？") },
            text = { Text("再次打开连接时会重新加载网页，并尝试复用该连接的登录状态。网页中未提交的内容可能丢失。") },
            confirmButton = {
                TextButton(onClick = {
                    host.confirmExit = false
                    onExit()
                }) { Text("确认返回") }
            },
            dismissButton = { TextButton(onClick = { host.confirmExit = false }) { Text("留在页面") } },
        )
    }

    Box(Modifier.fillMaxSize().testTag("web_workspace")) {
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
                            runCatching {
                                addJavascriptInterface(
                                    BlobDownloadBridge(
                                        onReady = {
                                            WebViewHostTestHooks.recordBlobDownload(it)
                                            blobInbox.pending.value = it
                                        },
                                        onError = { blobInbox.message.value = it },
                                    ),
                                    BlobDownload.BRIDGE_NAME,
                                )
                            }
                            BlobDownload.inject(this, NavigationPolicy.origin(p.baseUrl))
                            val cookies = WebViewSessions.cookieManager(this)
                            runCatching { cookies.setAcceptCookie(true) }
                            runCatching { cookies.setAcceptThirdPartyCookies(this, false) }
                            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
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
                                            downloadMessage = "没有可用的文件保存界面"
                                        }
                                    }
                                    DownloadAction.OPEN_EXTERNAL -> {
                                        pendingDownload = null
                                        downloadMessage = "网页生成的下载（blob:）无法安全地直接写入文件。可用系统浏览器打开该连接后重试。"
                                        downloadFallbackAvailable = true
                                    }
                                    DownloadAction.REFUSE -> {
                                        pendingDownload = null
                                        downloadMessage = when (spec.reason) {
                                            DownloadReason.OUTSIDE_SCOPE -> "已阻止向可信范围外的站点下载文件"
                                            DownloadReason.DATA_URL -> "已阻止 data: 下载"
                                            else -> "不支持此下载地址"
                                        }
                                    }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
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
                                    host.failure = Failure(FailureKind.BLOCKED_SCOPE, detail = "已阻止当前连接范围外的明文 HTTP 请求。")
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
                                                NavReason.EXTERNAL_ORIGIN -> "已阻止跨源自动跳转"
                                                NavReason.OUTSIDE_MOUNT -> "已阻止跳出挂载路径的自动跳转"
                                                NavReason.UNSAFE_SCHEME -> "已阻止不安全的链接"
                                                else -> "已阻止此链接"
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
                                    host.loading = true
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
                                    WebViewSessions.flush(view)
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
                                    val baseHost = runCatching { java.net.URI(p.baseUrl).host }.getOrNull()
                                    val pageUrl = runCatching { view.url }.getOrNull()
                                    val trustedPage = pageUrl != null && scope?.sameOrigin(pageUrl) == true
                                    if (trustedPage && baseHost != null && host.equals(baseHost, ignoreCase = true)) {
                                        auth.request(handler, host, realm)
                                    } else {
                                        handler.cancel()
                                    }
                                }

                                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                    handleRendererGone(view)
                                    return true
                                }
                            }
                            WebViewHostTestHooks.attach(this) { handleRendererGone(it) }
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
                    },
                    modifier = Modifier.fillMaxSize().safeDrawingPadding().testTag("web_content"),
                )
            }
        }

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        ) {
            if (!network.online) {
                NoticeCard(
                    title = "网络已断开",
                    body = "页面与已输入内容会保留；恢复网络后手动重试，客户端不会自动重载。",
                    testTag = "web_offline",
                    actions = {
                        TextButton(onClick = { retry() }) { Text("重试") }
                        TextButton(onClick = { openSettings(Settings.ACTION_WIRELESS_SETTINGS) }) { Text("网络设置") }
                    },
                )
            }
            if (!limitationDismissed && limitation != null) {
                NoticeCard(
                    title = "此设备无法完全隔离同主机连接",
                    body = limitation,
                    testTag = "web_session_notice",
                    actions = {
                        TextButton(onClick = { limitationDismissed = true }) { Text("知道了") }
                    },
                )
            }
            if (host.loading && !host.rendererGone) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("web_progress"))
            }
        }

        if (host.rendererGone) {
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(24.dp).testTag("web_renderer_gone"),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("网页渲染进程已退出", style = MaterialTheme.typography.titleMedium)
                    Text("可以重新打开该连接；当前页面输入不保证恢复。", style = MaterialTheme.typography.bodyMedium)
                    Button(
                        onClick = {
                            host.rendererGone = false
                            host.failure = null
                            host.loading = true
                            host.generation++
                        },
                        modifier = Modifier.testTag("web_renderer_recover"),
                    ) { Text("重新打开当前连接") }
                    TextButton(onClick = { host.confirmExit = true }) { Text("返回连接列表") }
                }
            }
        }

        host.failure?.let { current ->
            val colors = MaterialTheme.colorScheme
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp).testTag("web_error"),
                shape = MaterialTheme.shapes.large,
                color = colors.errorContainer,
                contentColor = colors.onErrorContainer,
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        FailureMessages.title(current, p.connectionMode),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FailureMessages.hint(current, p.connectionMode)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (current.kind == FailureKind.AUTH) {
                            Button(onClick = { onRebind(p.id) }) { Text("重新绑定") }
                        }
                        OutlinedButton(
                            onClick = { retry() },
                            modifier = Modifier.testTag("web_retry"),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onErrorContainer),
                        ) { Text("重试") }
                        if (FailureMessages.offersNetworkSettings(current)) {
                            TextButton(
                                onClick = { openSettings(Settings.ACTION_WIRELESS_SETTINGS) },
                                colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                            ) { Text("网络设置") }
                        }
                        if (FailureMessages.offersVpnSettings(current, p.connectionMode)) {
                            TextButton(
                                onClick = { openSettings(Settings.ACTION_VPN_SETTINGS) },
                                colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                            ) { Text("VPN 设置") }
                        }
                        TextButton(
                            onClick = { host.failure = null },
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                        ) { Text("关闭") }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = downloadSnackbar,
            modifier = Modifier.align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
        ) { data ->
            Snackbar(
                snackbarData = data,
                modifier = Modifier.testTag("web_download_message"),
                shape = MaterialTheme.shapes.medium,
                actionOnNewLine = data.visuals.actionLabel != null,
            )
        }
    }
}

@Composable
private fun BlockedCleartext(
    profileId: String,
    baseUrl: String,
    onRebind: (String) -> Unit,
    onExit: () -> Unit,
) {
    Box(Modifier.fillMaxSize().testTag("web_cleartext_blocked"), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.padding(24.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已阻止明文 HTTP 连接", style = MaterialTheme.typography.titleMedium)
                Text(
                    "此连接的地址是 HTTP，但没有启用“允许私有网络明文”。HTTP 会暴露 Cookie 与页面内容。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(baseUrl, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onRebind(profileId) }) { Text("编辑连接") }
                    TextButton(onClick = onExit) { Text("返回连接列表") }
                }
            }
        }
    }
}

@Composable
private fun NoticeCard(
    title: String,
    body: String,
    testTag: String,
    actions: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag(testTag),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), content = actions)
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
}

object WebViewHostTestHooks {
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
