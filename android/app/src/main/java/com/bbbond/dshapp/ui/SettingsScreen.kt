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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bbbond.dshapp.store.MigrationIssue
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.ui.smartisan.SAppBar
import com.bbbond.dshapp.ui.smartisan.SSegmented
import com.bbbond.dshapp.ui.smartisan.SPressable
import com.bbbond.dshapp.ui.smartisan.SmartisanAccent
import com.bbbond.dshapp.ui.smartisan.SCard
import com.bbbond.dshapp.ui.smartisan.SCheckRow
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SDialog
import com.bbbond.dshapp.ui.smartisan.SDimen
import com.bbbond.dshapp.ui.smartisan.SListRow
import com.bbbond.dshapp.ui.smartisan.SPage
import com.bbbond.dshapp.ui.smartisan.SCardActions
import com.bbbond.dshapp.ui.smartisan.SCardParagraph
import com.bbbond.dshapp.ui.smartisan.SCardSectionLabel
import com.bbbond.dshapp.ui.smartisan.SKeyValueRow
import com.bbbond.dshapp.ui.smartisan.SPrimaryButton
import com.bbbond.dshapp.ui.smartisan.SSecondaryButton
import com.bbbond.dshapp.ui.smartisan.SSectionTitle
import com.bbbond.dshapp.ui.smartisan.SSwitchRow
import com.bbbond.dshapp.ui.smartisan.STextButton
import com.bbbond.dshapp.ui.smartisan.SToastHost
import com.bbbond.dshapp.ui.smartisan.SType
import com.bbbond.dshapp.update.AppVersion
import com.bbbond.dshapp.update.UpdateCenter
import com.bbbond.dshapp.update.UpdateUiState
import com.bbbond.dshapp.update.updateStatusText
import com.bbbond.dshapp.web.NetworkStatusReader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/** 主题使用紧凑分段控件，设置值与存储键保持一致。 */
private val themeOptions: List<Pair<ThemeMode, String>> = listOf(
    ThemeMode.system to "跟随系统",
    ThemeMode.light to "浅色",
    ThemeMode.dark to "深色",
)

/**
 * 应用设置：只管理原生管理层外观与全局网页数据。
 * 诊断信息在本地生成，一键复制的内容不含连接名称、URL、查询参数、Token 或 Cookie。
 *
 * 外观走 `ui/smartisan` 的组件层（无 ripple、灰阶文字、卡片分组），业务状态与副作用
 * （DataStore 写入、权限请求、图标 alias 切换、检查更新）与改造前完全一致。
 */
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
    // 「系统取色」行展示 Android 12+ 动态色方案的真实主色；取不到时显示回退色。
    val settingsDark = isAppThemeDark(settings)
    val systemAccentSwatch = remember(context, settingsDark) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                if (settingsDark) {
                    androidx.compose.material3.dynamicDarkColorScheme(context).primary
                } else {
                    androidx.compose.material3.dynamicLightColorScheme(context).primary
                }
            }.getOrNull()
        } else null
    }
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

    // 干净的实色底与分组卡片；Toast 叠在内容之上。
    SPage(modifier = Modifier.avoidOccludingHinge(fold)) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                SAppBar(title = "设置", onBack = onBack)
                Box(
                    Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        Modifier
                            .widthIn(max = 720.dp)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 6.dp, bottom = 24.dp),
                    ) {
                        // ---------------------------------------------------------------- 外观
                        SSectionTitle("外观", Modifier.semantics { heading() })
                        SCard {
                            CardSubTitle("主题")
                            SSegmented(
                                options = themeOptions.map { it.second },
                                selectedIndex = themeOptions.indexOfFirst { it.first == settings.themeMode },
                                onSelect = { index ->
                                    val mode = themeOptions[index].first
                                    if (settings.themeMode != mode) scope.launch { UiPreferences.setThemeMode(context, mode) }
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("settings_theme"),
                                optionModifier = { index -> Modifier.testTag("theme_${themeOptions[index].first.storageValue}") },
                            )
                            CardSubTitle("主题色")
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("settings_accent"),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                SmartisanAccent.entries.chunked(3).forEach { accents ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        accents.forEach { accent ->
                                            val selected = settings.accent == accent
                                            val swatch = if (accent == SmartisanAccent.System) systemAccentSwatch ?: accent.swatch else accent.swatch
                                            SPressable(
                                                onClick = { if (!selected) scope.launch { UiPreferences.setAccent(context, accent) } },
                                                modifier = Modifier.weight(1f).testTag("accent_${accent.storage}")
                                                    .semantics { this.selected = selected; contentDescription = accent.label },
                                            ) { pressed ->
                                                Column(
                                                    Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(vertical = 8.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Box(
                                                        Modifier.size(34.dp).border(
                                                            if (selected) 2.dp else 0.dp,
                                                            if (selected) SColor.BlueText else Color.Transparent,
                                                            CircleShape,
                                                        ).padding(4.dp).background(swatch.copy(alpha = if (pressed) 0.65f else 1f), CircleShape),
                                                    )
                                                    Text(accent.label, style = SType.Hint.copy(color = if (selected) SColor.TextBody else SColor.TextSubtitle), maxLines = 1)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                                CardParagraph("系统取色需要 Android 12 及以上；当前系统会回退为锤子蓝。")
                            }
                            SSwitchRow(
                                title = "减少动画",
                                checked = settings.reduceMotion,
                                onCheckedChange = { scope.launch { UiPreferences.setReduceMotion(context, it) } },
                                modifier = Modifier.testTag("settings_reduce_motion"),
                                subtitle = if (systemReduceMotion) {
                                    "系统已关闭动画，原生弹层会瞬时完成"
                                } else {
                                    "减少页面切换与按压的弹性动效"
                                },
                                showDivider = false,
                            )
                        }

                        // ---------------------------------------------------------------- 图标样式
                        SSectionTitle("图标样式", Modifier.semantics { heading() })
                        SCard {
                            CardParagraph("桌面图标有两套配色。切换后启动器通常会自动刷新，个别桌面需要稍等或重启桌面才更新。")
                            Column(Modifier.testTag("settings_icon_style")) {
                                LauncherIconStyle.entries.forEachIndexed { index, style ->
                                    SCheckRow(
                                        title = style.label,
                                        checked = iconStyle == style,
                                        onCheckedChange = {
                                            if (iconStyle != style) {
                                                if (LauncherIcon.apply(context, style)) {
                                                    iconStyle = style
                                                    iconNotice = null
                                                } else {
                                                    iconNotice = "切换失败：系统拒绝启用该入口，图标保持不变。"
                                                }
                                            }
                                        },
                                        modifier = Modifier.testTag("icon_style_${style.name}"),
                                        subtitle = if (iconStyle == style) style.description else null,
                                        showDivider = index != LauncherIconStyle.entries.lastIndex || iconNotice != null,
                                    )
                                }
                            }
                            iconNotice?.let { CardParagraph(it, danger = true) }
                        }

                        // ---------------------------------------------------------------- 权限
                        SSectionTitle("权限", Modifier.semantics { heading() })
                        SCard {
                            CardParagraph("只有应用获得系统权限，且请求来自已保存连接的可信 DSH Origin，网页才能使用摄像头/麦克风；其他站点会被拒绝。")
                            PermissionBlock(
                                title = "摄像头",
                                supporting = if (cameraGranted) {
                                    "已授权，DSH 网页可在可信 Origin 内请求视频采集。"
                                } else {
                                    "用于网页拍照、扫码或视频采集；未授权时网页请求会被拒绝。"
                                },
                                icon = Icons.Default.Videocam,
                                granted = cameraGranted,
                                tag = "settings_camera_permission",
                                onGrant = { cameraPermission.launch(Manifest.permission.CAMERA) },
                                onOpenSettings = ::openAppSettings,
                                showDivider = true,
                            )
                            PermissionBlock(
                                title = "麦克风",
                                supporting = if (micGranted) {
                                    "已授权，DSH 网页可在可信 Origin 内请求音频采集。"
                                } else {
                                    "用于网页语音输入或录音；未授权时网页请求会被拒绝。"
                                },
                                icon = Icons.Default.Mic,
                                granted = micGranted,
                                tag = "settings_microphone_permission",
                                onGrant = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                                onOpenSettings = ::openAppSettings,
                                showDivider = false,
                            )
                            CardParagraph("权限变更后返回应用会自动刷新状态；如果系统不再弹窗，请使用“系统设置”手动开启。")
                        }

                        // ---------------------------------------------------------------- 隐私
                        SSectionTitle("隐私", Modifier.semantics { heading() })
                        SCard {
                            CardParagraph("网页 Cookie、LocalStorage 与 IndexedDB 由 Android System WebView 管理；启动令牌不写入连接配置，应用日志不记录地址查询参数。")
                            CardParagraph(
                                "不支持 HTTP Basic/Digest 等原生用户名、密码认证；应用不会收集、保存或提交此类凭据。DSH Token/Cookie 登录不受影响。" +
                                    "添加连接时不会自动读取剪贴板，只有点击“从剪贴板粘贴”才会读取一次。",
                            )
                            SSwitchRow(
                                title = "禁止最近任务预览",
                                checked = settings.blockScreenshots,
                                onCheckedChange = { scope.launch { UiPreferences.setBlockScreenshots(context, it) } },
                                modifier = Modifier.testTag("settings_block_screenshots"),
                                subtitle = "在系统最近任务中隐藏 DSH 页面内容（截屏保护）",
                            )
                            CardParagraph("这是全局操作：会清除所有连接共享的 Cookie 与站点存储，但不会删除连接配置。单个连接的数据请在列表中管理。")
                            CardActions {
                                SSecondaryButton(
                                    "清除所有网页数据",
                                    danger = true,
                                    height = SDimen.InCardButton,
                                    modifier = Modifier.testTag("settings_clear_web_data"),
                                    onClick = { confirmClear = true },
                                )
                            }
                        }

                        // ---------------------------------------------------------------- 诊断
                        SSectionTitle("诊断", Modifier.semantics { heading() })
                        SCard {
                            migrationIssue?.let { issue ->
                                ValueRow(
                                    label = "旧数据迁移",
                                    value = issue.message ?: "迁移未完成",
                                    valueColor = SColor.Danger,
                                )
                                CardActions {
                                    STextButton("重新读取") {
                                        repo.reload()
                                        migrationIssue = repo.lastMigrationIssue
                                    }
                                }
                            }
                            ValueRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                            ValueRow("System WebView", webViewPackage?.versionName ?: "未知")
                            ValueRow("应用版本", appVersion)
                            ValueRow("网络", network)
                            ValueRow("连接隔离", capability.label)
                            ValueRow("已保存连接", "${vault.profiles.size}", showDivider = false)
                            CardParagraph("复制内容只包含系统、WebView、网络与隔离能力，不含地址、连接名、Token 或 Cookie。")
                            CardActions {
                                SPrimaryButton(
                                    "复制诊断信息",
                                    height = SDimen.InCardButton,
                                    modifier = Modifier.testTag("settings_copy_diagnostics"),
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
                                )
                            }
                        }

                        // ---------------------------------------------------------------- 关于
                        SSectionTitle("关于", Modifier.semantics { heading() })
                        SCard {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text("DSH Remote · Android WebView 容器", style = SType.RowTitle)
                                Text(
                                    "连接管理覆盖手机、折叠屏、平板与分屏。支持 Tailscale 和 WireGuard 接入，工作台直接显示 DSH Web。",
                                    style = SType.Hint.copy(color = SColor.TextSubtitle, lineHeight = 18.sp),
                                )
                            }
                            SListRow(title = "当前版本", detail = appVersion)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_update_section")
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("版本更新", style = SType.RowTitle)
                                Text(
                                    updateStatusText(updateState),
                                    style = if (updateState is UpdateUiState.Failed) {
                                        SType.Hint.copy(color = SColor.Danger)
                                    } else {
                                        SType.Hint.copy(color = SColor.TextSubtitle)
                                    },
                                    modifier = Modifier.testTag("settings_update_status"),
                                )
                                // 按钮竖排：大字号/窄屏下不会互相挤压或被截断。
                                when (val state = updateState) {
                                    is UpdateUiState.Checking -> Row(
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = SColor.BlueTop,
                                            strokeWidth = 2.dp,
                                        )
                                        Text("请稍候…", style = SType.Hint)
                                    }
                                    is UpdateUiState.Available -> {
                                        SPrimaryButton(
                                            "打开下载页",
                                            height = SDimen.InCardButton,
                                            modifier = Modifier.testTag("settings_open_download"),
                                            onClick = { openDownloadPage(state.download.url) },
                                        )
                                        state.download.sha256Url?.let { checksumUrl ->
                                            SSecondaryButton(
                                                "SHA-256 校验文件",
                                                height = SDimen.InCardButton,
                                                modifier = Modifier.testTag("settings_open_checksum"),
                                                onClick = { openDownloadPage(checksumUrl) },
                                            )
                                        }
                                    }
                                    is UpdateUiState.Failed -> SPrimaryButton(
                                        "重试",
                                        height = SDimen.InCardButton,
                                        modifier = Modifier.testTag("settings_retry_update"),
                                        onClick = { UpdateCenter.check(versionName) },
                                    )
                                    else -> SPrimaryButton(
                                        "检查更新",
                                        height = SDimen.InCardButton,
                                        modifier = Modifier.testTag("settings_check_update"),
                                        onClick = { UpdateCenter.check(versionName) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // 暖黄 Toast 叠在内容之上；页面里既有的 snackbar.showSnackbar(...) 不用改。
            SToastHost(snackbar)
        }
    }

    if (confirmClear) {
        SDialog(
            title = "清除所有网页数据？",
            body = "将清除所有连接共享的系统 WebView Cookie、站点存储与缓存。连接配置会保留，" +
                "但下次打开各连接时可能需要重新认证。此操作不会删除任何连接。",
            confirmText = "全部清除",
            dismissText = "取消",
            destructive = true,
            onConfirm = {
                WebViewSessions.clearAllWebData(context)
                confirmClear = false
                scope.launch { snackbar.showSnackbar("已清除所有连接的网页数据；连接配置保留") }
            },
            onDismiss = { confirmClear = false },
        )
    }
}

// ---------------------------------------------------------------- 页面内的小块

/** 卡片里的说明文字：12sp、可换行，危险提示走红字。 */
@Composable
private fun CardParagraph(text: String, modifier: Modifier = Modifier, danger: Boolean = false) {
    SCardParagraph(text, modifier, danger)
}


/** 卡片内的子分组标签（例如「主题」）。 */
@Composable
private fun CardSubTitle(text: String, modifier: Modifier = Modifier) {
    SCardSectionLabel(text, modifier)
}


/**
 * 只读的「标签 + 值」行：最小 60dp，值与标签同处一行、右对齐可折行。
 * 诊断值里有长串（连接隔离能力），不能用单行省略的 detail，否则标签会被挤没。
 */
@Composable
private fun ValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: androidx.compose.ui.graphics.Color = SColor.TextSubtitle,
    showDivider: Boolean = true,
) {
    SKeyValueRow(label, value, modifier, valueColor, showDivider)
}


/** 卡片内的按钮区：左右各 12dp，与列表行文字对齐。 */
@Composable
private fun CardActions(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    SCardActions(modifier, content = content)
}


/**
 * 权限块：标题行（含状态勾选）+ 说明 + 操作。
 * 「授权」是主操作走蓝色主按钮；已授权时只留一个次要按钮回到系统设置。
 */
@Composable
private fun PermissionBlock(
    title: String,
    supporting: String,
    icon: ImageVector,
    granted: Boolean,
    tag: String,
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit,
    showDivider: Boolean,
) {
    Column(Modifier.testTag(tag)) {
        SListRow(
            title = title,
            leading = {
                Icon(icon, contentDescription = null, tint = SColor.IconGray, modifier = Modifier.size(20.dp))
            },
            trailing = {
                if (granted) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "已授权",
                        tint = SColor.BlueTop,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            showDivider = false,
        )
        CardParagraph(supporting)
        CardActions {
            if (granted) {
                SSecondaryButton(
                    "已授权 · 系统设置",
                    height = SDimen.InCardButton,
                    onClick = onOpenSettings,
                )
            } else {
                // 卡片内两个操作同尺寸（48dp），不抢页面主按钮的视觉重量。
                SPrimaryButton(
                    "授权",
                    height = SDimen.InCardButton,
                    modifier = Modifier.testTag("${tag}_grant"),
                    onClick = onGrant,
                )
                SSecondaryButton("系统设置", height = SDimen.InCardButton, onClick = onOpenSettings)
            }
        }
        if (showDivider) {
            Box(Modifier.fillMaxWidth().height(0.8.dp).background(SColor.Divider))
        }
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
        appendLine("明文 HTTP: 回环地址，或已逐连接明确允许的任意主机")
        appendLine("已保存连接数: $profileCount")
        append("说明: 本报告不含连接名称、URL、Token、Cookie 或页面内容。")
    }
}

private fun copyText(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("DSH 诊断", text))
}
