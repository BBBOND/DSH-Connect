package com.bbbond.dshapp.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Videocam
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bbbond.dshapp.store.MigrationIssue
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.update.AppVersion
import com.bbbond.dshapp.update.UpdateCenter
import com.bbbond.dshapp.update.UpdateUiState
import com.bbbond.dshapp.update.updateStatusText
import com.bbbond.dshapp.web.NetworkStatusReader
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 应用设置：只管理原生管理层外观与全局网页数据。
 * 诊断信息在本地生成，一键复制的内容不含连接名称、URL、查询参数、Token 或 Cookie。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository.get(context) }
    val vault by repo.state.collectAsState()
    val settingsFlow = remember(context) { UiPreferences.settings(context.applicationContext) }
    val settings by settingsFlow.collectAsState(initial = UiSettings())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var confirmClear by remember { mutableStateOf(false) }
    var migrationIssue by remember { mutableStateOf<MigrationIssue?>(repo.lastMigrationIssue) }
    val systemReduceMotion = systemAnimationsDisabled()
    var iconStyle by remember { mutableStateOf(LauncherIcon.current(context)) }
    var iconNotice by remember { mutableStateOf<String?>(null) }
    var permissionEpoch by remember { mutableIntStateOf(0) }
    val cameraGranted = remember(permissionEpoch) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    val micGranted = remember(permissionEpoch) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionEpoch++
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionEpoch++
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionEpoch++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
    val webViewPackage = remember { runCatching { WebView.getCurrentWebViewPackage() }.getOrNull() }
    // versionName 由 PackageManager 读取（不依赖 BuildConfig）；检查更新时用它和 release tag 比较。
    val versionName = remember { AppVersion.current(context) }
    val appVersion = versionName ?: "未知"
    val updateState by UpdateCenter.state.collectAsState()
    fun openDownloadPage(url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "http" && scheme != "https")) {
            scope.launch { snackbar.showSnackbar("下载地址无效，无法打开") }
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, uri)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }.isSuccess) {
            scope.launch { snackbar.showSnackbar("没有可用的浏览器，无法打开下载页") }
        }
    }
    val capability = remember { WebViewSessions.capability(context) }
    val fold = rememberFoldInfo()
    val network = remember {
        val snapshot = NetworkStatusReader.snapshot(context)
        buildString {
            append(if (snapshot.online) "在线" else "离线")
            if (snapshot.vpnActive) append(" · VPN")
            append(if (snapshot.validated) " · 已验证" else " · 未验证")
            if (snapshot.metered) append(" · 计费网络")
        }
    }

    Scaffold(
        modifier = Modifier.avoidOccludingHinge(fold),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionCard("外观") {
                Text("主题", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("settings_theme")) {
                    val modes = listOf(ThemeMode.system to "跟随系统", ThemeMode.light to "浅色", ThemeMode.dark to "深色")
                    modes.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { scope.launch { UiPreferences.setThemeMode(context, mode) } },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                            modifier = Modifier.testTag("theme_${mode.storageValue}"),
                        ) { Text(label) }
                    }
                }
                SettingSwitch(
                    title = "动态取色（Material You）",
                    supporting = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) "当前系统低于 Android 12，使用内置配色" else "跟随系统壁纸生成原生管理层配色",
                    checked = settings.dynamicColor,
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                    tag = "settings_dynamic_color",
                ) { scope.launch { UiPreferences.setDynamicColor(context, it) } }
                SettingSwitch(
                    title = "液态玻璃效果",
                    supporting = "关闭后使用不透明 Material Surface，文字对比度更稳定",
                    checked = settings.glassEnabled,
                    tag = "settings_glass",
                ) { scope.launch { UiPreferences.setGlassEnabled(context, it) } }
                SettingSwitch(
                    title = "减少动画",
                    supporting = if (systemReduceMotion) "系统已关闭动画，原生弹层会瞬时完成" else "减少页面切换与按压的弹性动效",
                    checked = settings.reduceMotion,
                    tag = "settings_reduce_motion",
                ) { scope.launch { UiPreferences.setReduceMotion(context, it) } }
            }

            SectionCard("图标样式") {
                Text(
                    "桌面图标有两套配色。切换后启动器通常会自动刷新，个别桌面需要稍等或重启桌面才更新。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("settings_icon_style")) {
                    LauncherIconStyle.entries.forEachIndexed { index, style ->
                        SegmentedButton(
                            selected = iconStyle == style,
                            onClick = {
                                if (iconStyle == style) return@SegmentedButton
                                val ok = LauncherIcon.apply(context, style)
                                if (ok) {
                                    iconStyle = style
                                    iconNotice = null
                                } else {
                                    iconNotice = "切换失败：系统拒绝启用该入口，图标保持不变。"
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = LauncherIconStyle.entries.size),
                            modifier = Modifier.testTag("icon_style_${style.name}"),
                        ) { Text(style.label) }
                    }
                }
                Text(
                    iconStyle.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                iconNotice?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            SectionCard("权限") {
                Text(
                    "只有应用获得系统权限，且请求来自已保存连接的可信 DSH Origin，网页才能使用摄像头/麦克风；其他站点会被拒绝。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                PermissionRow(
                    title = "摄像头",
                    supporting = if (cameraGranted) "已授权，DSH 网页可在可信 Origin 内请求视频采集。" else "用于网页拍照、扫码或视频采集；未授权时网页请求会被拒绝。",
                    granted = cameraGranted,
                    tag = "settings_camera_permission",
                    onGrant = { cameraPermission.launch(Manifest.permission.CAMERA) },
                    onOpenSettings = ::openAppSettings,
                )
                PermissionRow(
                    title = "麦克风",
                    supporting = if (micGranted) "已授权，DSH 网页可在可信 Origin 内请求音频采集。" else "用于网页语音输入或录音；未授权时网页请求会被拒绝。",
                    granted = micGranted,
                    tag = "settings_microphone_permission",
                    onGrant = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                    onOpenSettings = ::openAppSettings,
                )
                Text(
                    "权限变更后返回应用会自动刷新状态；如果系统不再弹窗，请使用“系统设置”手动开启。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("隐私") {
                Text(
                    "网页 Cookie、LocalStorage 与 IndexedDB 由 Android System WebView 管理；启动令牌不写入连接配置，应用日志不记录地址查询参数。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "HTTP Basic Auth 凭据只保存在本次应用会话内，不写入连接配置或磁盘；删除连接或关闭应用后自动失效。" +
                        "添加连接时不会自动读取剪贴板，只有点击“从剪贴板粘贴”才会读取一次。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SettingSwitch(
                    title = "禁止最近任务预览",
                    supporting = "在系统最近任务中隐藏 DSH 页面内容（截屏保护）",
                    checked = settings.blockScreenshots,
                    tag = "settings_block_screenshots",
                ) { scope.launch { UiPreferences.setBlockScreenshots(context, it) } }
                OutlinedButton(
                    onClick = { confirmClear = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_clear_web_data"),
                ) { Text("清除所有网页数据") }
                Text(
                    "这是全局操作：会清除所有连接共享的 Cookie 与站点存储，但不会删除连接配置。单个连接的数据请在列表中管理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionCard("诊断") {
                migrationIssue?.let { issue ->
                    LabeledContent("旧数据迁移", issue.message ?: "迁移未完成")
                    TextButton(
                        onClick = { repo.reload(); migrationIssue = repo.lastMigrationIssue },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("重新读取") }
                }
                LabeledContent("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                LabeledContent("System WebView", webViewPackage?.versionName ?: "未知")
                LabeledContent("应用版本", appVersion)
                LabeledContent("网络", network)
                LabeledContent("连接隔离", capability.label)
                LabeledContent("已保存连接", "${vault.profiles.size}")
                Text(
                    "复制内容只包含系统、WebView、网络与隔离能力，不含地址、连接名、Token 或 Cookie。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        val report = buildDiagnosticsReport(
                            context = context,
                            appVersion = appVersion,
                            webViewVersion = webViewPackage?.versionName ?: "未知",
                            network = network,
                            isolation = capability.label,
                            profileCount = vault.profiles.size,
                        )
                        copyText(context, report)
                        scope.launch { snackbar.showSnackbar("诊断信息已复制（不含地址与凭据）") }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_copy_diagnostics"),
                ) { Text("复制诊断信息") }
            }

            SectionCard("关于") {
                Text("DSH Remote · Android WebView 容器", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "连接管理覆盖手机、折叠屏、平板与分屏。支持 Tailscale 和 WireGuard 接入，工作台直接显示 DSH Web。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LabeledContent("当前版本", appVersion)
                Column(
                    Modifier.fillMaxWidth().testTag("settings_update_section"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("版本更新", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        updateStatusText(updateState),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (updateState is UpdateUiState.Failed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("settings_update_status"),
                    )
                    // 按钮竖排：大字号/窄屏下不会互相挤压或被截断。
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when (val state = updateState) {
                            is UpdateUiState.Checking -> Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text("请稍候…", style = MaterialTheme.typography.bodySmall)
                            }
                            is UpdateUiState.Available -> {
                                Button(
                                    onClick = { openDownloadPage(state.download.url) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_open_download"),
                                ) { Text("打开下载页") }
                                state.download.sha256Url?.let { checksumUrl ->
                                    TextButton(
                                        onClick = { openDownloadPage(checksumUrl) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_open_checksum"),
                                    ) { Text("SHA-256 校验文件") }
                                }
                            }
                            is UpdateUiState.Failed -> Button(
                                onClick = { UpdateCenter.check(versionName) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("settings_retry_update"),
                            ) { Text("重试") }
                            else -> Button(
                                onClick = { UpdateCenter.check(versionName) },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("settings_check_update"),
                            ) { Text("检查更新") }
                        }
                    }
                }
            }
        }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清除所有网页数据？") },
            text = {
                Text(
                    "将清除所有连接共享的系统 WebView Cookie、站点存储与缓存。连接配置会保留，但下次打开各连接时可能需要重新认证。" +
                        "此操作不会删除任何连接。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    WebViewSessions.clearAllWebData(context)
                    confirmClear = false
                    scope.launch { snackbar.showSnackbar("已清除所有连接的网页数据；连接配置保留") }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text("全部清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") } },
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    supporting: String,
    granted: Boolean,
    tag: String,
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(
                if (title == "摄像头") Icons.Default.Videocam else Icons.Default.Mic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(supporting, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (granted) Icon(Icons.Default.CheckCircle, contentDescription = "已授权", tint = MaterialTheme.colorScheme.primary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (granted) {
                FilledTonalButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 44.dp)) { Text("已授权 · 系统设置") }
            } else {
                Button(onClick = onGrant, modifier = Modifier.heightIn(min = 44.dp).testTag("${tag}_grant")) { Text("授权") }
                TextButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = 44.dp)) { Text("系统设置") }
            }
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    supporting: String? = null,
    checked: Boolean,
    enabled: Boolean = true,
    tag: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            supporting?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
    }
}

@Composable
private fun LabeledContent(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.38f),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.62f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

private fun buildDiagnosticsReport(
    context: Context,
    appVersion: String,
    webViewVersion: String,
    network: String,
    isolation: String,
    profileCount: Int,
): String {
    val time = Instant.now().atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z"))
    return buildString {
        appendLine("DSH Remote 诊断")
        appendLine("时间: $time")
        appendLine("应用: $appVersion")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("System WebView: $webViewVersion")
        appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("网络: $network")
        appendLine("连接隔离: $isolation")
        appendLine("明文 HTTP: 仅本机回环地址（构建配置）")
        appendLine("已保存连接数: $profileCount")
        append("说明: 本报告不含连接名称、URL、Token、Cookie 或页面内容。")
    }
}

private fun copyText(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("DSH 诊断", text))
}
