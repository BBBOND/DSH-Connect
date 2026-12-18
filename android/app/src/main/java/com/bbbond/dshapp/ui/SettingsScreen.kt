package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import com.bbbond.dshapp.localization.AppLanguage
import android.app.Activity
import android.content.ClipData
import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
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
import com.bbbond.dshapp.update.AppUpdateManager
import com.bbbond.dshapp.update.InstallUiState
import com.bbbond.dshapp.update.RetryKind
import com.bbbond.dshapp.update.UpdateAction
import com.bbbond.dshapp.update.UpdateCenter
import com.bbbond.dshapp.update.UpdateChannels
import com.bbbond.dshapp.update.UpdatePolicy
import com.bbbond.dshapp.update.UpdateUiState
import com.bbbond.dshapp.update.canStartDownloadFor
import com.bbbond.dshapp.update.updateStatusText
import com.bbbond.dshapp.web.NetworkStatusReader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/** 主题使用紧凑分段控件，设置值与存储键保持一致。 */
private val themeOptions: List<Pair<ThemeMode, String>>
    get() = listOf(
    ThemeMode.system to AppStrings.get(R.string.settings_screen_follow_system),
    ThemeMode.light to AppStrings.get(R.string.launcher_icon_light),
    ThemeMode.dark to AppStrings.get(R.string.launcher_icon_dark),
)

/**
 * 应用设置：只管理原生管理层外观与全局网页数据。
 * 诊断信息在本地生成，一键复制的内容不含连接名称、URL、查询参数、Token 或 Cookie。
 *
 * 外观走 `ui/smartisan` 的组件层（无 ripple、灰阶文字、卡片分组），业务状态与副作用
 * （DataStore 写入、权限请求、图标 alias 切换、检查更新）与改造前完全一致。
 */
@Composable
fun SettingsScreen(onBack: () -> Unit, onAllWebDataCleared: () -> Unit = {}) {
    val resources = LocalResources.current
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
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionEpoch++
                // 回到前台时按实际安装状态、授权和已持久化的候选文件对账。
                AppUpdateManager.onForeground(context.applicationContext)
            }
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
    val appVersion = versionName ?: resources.getString(R.string.settings_screen_unknown)
    val updateState by UpdateCenter.state.collectAsState()
    val installState by AppUpdateManager.state.collectAsState()
    val activity = remember(context) { context.findActivity() }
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
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_screen_invalid_download_address_cannot_open_it)) }
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, uri)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { context.startActivity(intent) }.isSuccess) {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_screen_no_browser_is_available_to_open_the)) }
        }
    }
    val capability = remember { WebViewSessions.capability(context) }
    val fold = rememberFoldInfo()
    val network = remember {
        val snapshot = NetworkStatusReader.snapshot(context)
        buildString {
            append(if (snapshot.online) resources.getString(R.string.settings_screen_online) else resources.getString(R.string.settings_screen_offline))
            if (snapshot.vpnActive) append(" · VPN")
            append(if (snapshot.validated) resources.getString(R.string.settings_screen_validated) else resources.getString(R.string.settings_screen_not_validated))
            if (snapshot.metered) append(resources.getString(R.string.settings_screen_metered))
        }
    }

    // 干净的实色底与分组卡片；Toast 叠在内容之上。
    SPage(modifier = Modifier.avoidOccludingHinge(fold)) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                SAppBar(title = resources.getString(R.string.profile_list_screen_settings), onBack = onBack)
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
                        SSectionTitle(resources.getString(R.string.language_title), Modifier.semantics { heading() })
                        SCard {
                            AppLanguage.entries.forEachIndexed { index, language ->
                                SCheckRow(
                                    title = resources.getString(language.labelRes),
                                    checked = AppLanguage.current() == language,
                                    onCheckedChange = { language.apply() },
                                    modifier = Modifier.testTag("language_${language.name.lowercase()}"),
                                    showDivider = index != AppLanguage.entries.lastIndex,
                                )
                            }
                        }

                        SSectionTitle(resources.getString(R.string.settings_screen_appearance), Modifier.semantics { heading() })
                        SCard {
                            CardSubTitle(resources.getString(R.string.settings_screen_theme))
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
                            CardSubTitle(resources.getString(R.string.accent_title))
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
                                CardParagraph(resources.getString(R.string.settings_screen_system_colors_require_android_or_later_this))
                            }
                            SSwitchRow(
                                title = resources.getString(R.string.settings_screen_reduce_motion),
                                checked = settings.reduceMotion,
                                onCheckedChange = { scope.launch { UiPreferences.setReduceMotion(context, it) } },
                                modifier = Modifier.testTag("settings_reduce_motion"),
                                subtitle = if (systemReduceMotion) {
                                    resources.getString(R.string.settings_screen_system_animations_are_off_native_overlays_appear)
                                } else {
                                    resources.getString(R.string.settings_screen_reduce_animations_in_page_transitions_and_button)
                                },
                                showDivider = false,
                            )
                        }

                        // ---------------------------------------------------------------- 图标样式
                        SSectionTitle(resources.getString(R.string.settings_screen_app_icon), Modifier.semantics { heading() })
                        SCard {
                            CardParagraph(resources.getString(R.string.settings_screen_choose_from_two_app_icon_color_schemes))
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
                                                    iconNotice = resources.getString(R.string.settings_screen_could_not_switch_icons_the_system_refused)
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
                        SSectionTitle(resources.getString(R.string.settings_screen_permissions), Modifier.semantics { heading() })
                        SCard {
                            CardParagraph(resources.getString(R.string.settings_screen_webpages_can_use_the_camera_or_microphone))
                            PermissionBlock(
                                title = resources.getString(R.string.settings_screen_camera),
                                supporting = if (cameraGranted) {
                                    resources.getString(R.string.settings_screen_allowed_dsh_webpages_can_request_video_capture)
                                } else {
                                    resources.getString(R.string.settings_screen_used_for_photos_scanning_or_video_capture)
                                },
                                icon = Icons.Default.Videocam,
                                granted = cameraGranted,
                                tag = "settings_camera_permission",
                                onGrant = { cameraPermission.launch(Manifest.permission.CAMERA) },
                                onOpenSettings = ::openAppSettings,
                                showDivider = true,
                            )
                            PermissionBlock(
                                title = resources.getString(R.string.settings_screen_microphone),
                                supporting = if (micGranted) {
                                    resources.getString(R.string.settings_screen_allowed_dsh_webpages_can_request_audio_capture)
                                } else {
                                    resources.getString(R.string.settings_screen_used_for_voice_input_or_recording_on)
                                },
                                icon = Icons.Default.Mic,
                                granted = micGranted,
                                tag = "settings_microphone_permission",
                                onGrant = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                                onOpenSettings = ::openAppSettings,
                                showDivider = false,
                            )
                            CardParagraph(resources.getString(R.string.settings_screen_permission_status_refreshes_when_you_return_to))
                        }

                        // ---------------------------------------------------------------- 隐私
                        SSectionTitle(resources.getString(R.string.settings_screen_privacy), Modifier.semantics { heading() })
                        SCard {
                            CardParagraph(resources.getString(R.string.settings_screen_android_system_webview_manages_cookies_localstorage_and))
                            CardParagraph(
                                resources.getString(R.string.settings_screen_native_http_basic_digest_password_authentication_is) +
                                    resources.getString(R.string.settings_screen_the_clipboard_is_read_only_when_you),
                            )
                            SSwitchRow(
                                title = resources.getString(R.string.settings_screen_hide_recent_apps_preview),
                                checked = settings.blockScreenshots,
                                onCheckedChange = { scope.launch { UiPreferences.setBlockScreenshots(context, it) } },
                                modifier = Modifier.testTag("settings_block_screenshots"),
                                subtitle = resources.getString(R.string.settings_screen_hide_dsh_page_content_in_the_system),
                            )
                            SSwitchRow(
                                title = resources.getString(R.string.settings_screen_hide_connection_addresses),
                                checked = settings.hideConnectionAddresses,
                                onCheckedChange = { scope.launch { UiPreferences.setHideConnectionAddresses(context, it) } },
                                modifier = Modifier.testTag("settings_hide_connection_addresses"),
                                subtitle = resources.getString(R.string.settings_screen_hide_connection_addresses_description),
                                showDivider = false,
                            )
                            CardParagraph(resources.getString(R.string.settings_screen_this_clears_cookies_and_site_storage_shared))
                            CardActions {
                                SSecondaryButton(
                                    resources.getString(R.string.settings_screen_clear_all_web_data),
                                    danger = true,
                                    height = SDimen.InCardButton,
                                    modifier = Modifier.testTag("settings_clear_web_data"),
                                    onClick = { confirmClear = true },
                                )
                            }
                        }

                        // ---------------------------------------------------------------- 诊断
                        SSectionTitle(resources.getString(R.string.settings_screen_diagnostics), Modifier.semantics { heading() })
                        SCard {
                            migrationIssue?.let { issue ->
                                ValueRow(
                                    label = resources.getString(R.string.settings_screen_legacy_data_migration),
                                    value = issue.message ?: resources.getString(R.string.settings_screen_migration_incomplete),
                                    valueColor = SColor.Danger,
                                )
                                CardActions {
                                    STextButton(resources.getString(R.string.settings_screen_reload)) {
                                        repo.reload()
                                        migrationIssue = repo.lastMigrationIssue
                                    }
                                }
                            }
                            ValueRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                            ValueRow("System WebView", webViewPackage?.versionName ?: resources.getString(R.string.settings_screen_unknown))
                            ValueRow(resources.getString(R.string.settings_screen_app_version), appVersion)
                            ValueRow(resources.getString(R.string.settings_screen_network), network)
                            ValueRow(resources.getString(R.string.settings_screen_session_isolation), capability.label)
                            ValueRow(resources.getString(R.string.saved_connections_title), "${vault.profiles.size}", showDivider = false)
                            CardParagraph(resources.getString(R.string.settings_screen_copied_diagnostics_contain_only_system_webview_network))
                            CardActions {
                                SPrimaryButton(
                                    resources.getString(R.string.settings_screen_copy_diagnostics),
                                    height = SDimen.InCardButton,
                                    modifier = Modifier.testTag("settings_copy_diagnostics"),
                                    onClick = {
                                        val report = buildDiagnosticsReport(
                                            context = context,
                                            appVersion = appVersion,
                                            webViewVersion = webViewPackage?.versionName ?: resources.getString(R.string.settings_screen_unknown),
                                            network = network,
                                            isolation = capability.label,
                                            profileCount = vault.profiles.size,
                                        )
                                        copyText(context, report)
                                        scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_screen_diagnostics_copied_addresses_and_credentials_excluded)) }
                                    },
                                )
                            }
                        }

                        // ---------------------------------------------------------------- 关于
                        SSectionTitle(resources.getString(R.string.settings_screen_about), Modifier.semantics { heading() })
                        SCard {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(resources.getString(R.string.settings_screen_dsh_remote_android_webview_app), style = SType.RowTitle)
                                Text(
                                    resources.getString(R.string.settings_screen_manage_connections_on_phones_foldables_tablets_and),
                                    style = SType.Hint.copy(color = SColor.TextSubtitle, lineHeight = 18.sp),
                                )
                            }
                            SListRow(title = resources.getString(R.string.settings_screen_current_version), detail = appVersion)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_update_section")
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(resources.getString(R.string.settings_screen_version_update), style = SType.RowTitle)
                                Text(
                                    updateStatusText(updateState, UpdateChannels.current),
                                    style = if (updateState is UpdateUiState.Failed) {
                                        SType.Hint.copy(color = SColor.Danger)
                                    } else {
                                        SType.Hint.copy(color = SColor.TextSubtitle)
                                    },
                                    modifier = Modifier.testTag("settings_update_status"),
                                )
                                // 按钮竖排：大字号/窄屏下不会互相挤压或被截断。
                                val available = updateState as? UpdateUiState.Available
                                val channel = UpdateChannels.current
                                val action = available?.let {
                                    UpdatePolicy.actionFor(channel, it.download, it.releaseUrl)
                                }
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
                                        Text(resources.getString(R.string.settings_screen_please_wait), style = SType.Hint)
                                    }
                                    is UpdateUiState.Available -> when (val plan = action) {
                                        null -> Unit
                                        is UpdateAction.InAppApk -> {
                                            if (installState.canStartDownloadFor(state.latestVersion)) {
                                                SPrimaryButton(
                                                    resources.getString(R.string.settings_screen_download_and_install),
                                                    height = SDimen.InCardButton,
                                                    modifier = Modifier.testTag("settings_download_and_install"),
                                                    onClick = { AppUpdateManager.startDownload(context.applicationContext, state) },
                                                )
                                            }
                                            SSecondaryButton(
                                                resources.getString(R.string.settings_screen_open_download_page),
                                                height = SDimen.InCardButton,
                                                modifier = Modifier.testTag("settings_open_download"),
                                                onClick = { openDownloadPage(state.releaseUrl.ifBlank { state.download.url }) },
                                            )
                                        }
                                        UpdateAction.StoreUpdate -> {
                                            Text(
                                                resources.getString(R.string.settings_screen_update_managed_by_store),
                                                style = SType.Hint.copy(color = SColor.TextSubtitle),
                                            )
                                            SPrimaryButton(
                                                resources.getString(R.string.settings_screen_open_store),
                                                height = SDimen.InCardButton,
                                                modifier = Modifier.testTag("settings_open_store"),
                                                onClick = {
                                                    if (!AppUpdateManager.openStore(context)) {
                                                        scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_screen_no_app_store_available)) }
                                                    }
                                                },
                                            )
                                        }
                                        is UpdateAction.ManualRelease -> SPrimaryButton(
                                            resources.getString(R.string.settings_screen_open_download_page),
                                            height = SDimen.InCardButton,
                                            modifier = Modifier.testTag("settings_open_download"),
                                            onClick = { openDownloadPage(plan.url.ifBlank { state.download.url }) },
                                        )
                                        UpdateAction.Unavailable -> {
                                            Text(
                                                resources.getString(R.string.settings_screen_update_unavailable_for_build),
                                                style = SType.Hint.copy(color = SColor.TextSubtitle),
                                            )
                                        }
                                    }
                                    is UpdateUiState.Failed -> SPrimaryButton(
                                        resources.getString(R.string.settings_screen_retry),
                                        height = SDimen.InCardButton,
                                        modifier = Modifier.testTag("settings_retry_update"),
                                        onClick = { UpdateCenter.check(versionName) },
                                    )
                                    else -> SPrimaryButton(
                                        resources.getString(R.string.settings_screen_check_for_updates),
                                        height = SDimen.InCardButton,
                                        modifier = Modifier.testTag("settings_check_update"),
                                        onClick = { UpdateCenter.check(versionName) },
                                    )
                                }
                                // 下载、校验与安装交接独立显示；状态在应用级管理器里，脱离本页仍继续。
                                if (installState !is InstallUiState.Idle) {
                                    Text(
                                        installStateText(installState),
                                        style = if (installState is InstallUiState.Failed) {
                                            SType.Hint.copy(color = SColor.Danger)
                                        } else {
                                            SType.Hint.copy(color = SColor.TextSubtitle)
                                        },
                                        modifier = Modifier.testTag("settings_update_install_status"),
                                    )
                                    when (val ins = installState) {
                                        is InstallUiState.Downloading, is InstallUiState.Verifying -> SSecondaryButton(
                                            resources.getString(R.string.settings_screen_cancel_download),
                                            height = SDimen.InCardButton,
                                            modifier = Modifier.testTag("settings_cancel_update_download"),
                                            onClick = { AppUpdateManager.cancelDownload() },
                                        )
                                        is InstallUiState.ReadyToInstall -> SPrimaryButton(
                                            resources.getString(R.string.settings_screen_install_update),
                                            height = SDimen.InCardButton,
                                            modifier = Modifier.testTag("settings_install_update"),
                                            onClick = {
                                                val target = activity
                                                if (target != null) AppUpdateManager.startInstall(target)
                                            },
                                        )
                                        is InstallUiState.NeedPermission -> SPrimaryButton(
                                            resources.getString(R.string.settings_screen_grant_install_permission),
                                            height = SDimen.InCardButton,
                                            modifier = Modifier.testTag("settings_grant_install_permission"),
                                            onClick = {
                                                val target = activity
                                                if (target != null) AppUpdateManager.requestPermission(target)
                                            },
                                        )
                                        is InstallUiState.Cancelled -> {
                                            if (ins.canRetryInstall) {
                                                SPrimaryButton(
                                                    resources.getString(R.string.settings_screen_retry_install),
                                                    height = SDimen.InCardButton,
                                                    modifier = Modifier.testTag("settings_retry_update_install"),
                                                    onClick = {
                                                        val target = activity
                                                        if (target != null) AppUpdateManager.retryInstall(target)
                                                    },
                                                )
                                            }
                                        }
                                        is InstallUiState.Failed -> {
                                            if (ins.retry == RetryKind.INSTALL || ins.retry == RetryKind.PERMISSION) {
                                                SPrimaryButton(
                                                    resources.getString(R.string.settings_screen_retry_install),
                                                    height = SDimen.InCardButton,
                                                    modifier = Modifier.testTag("settings_retry_update_install"),
                                                    onClick = {
                                                        val target = activity
                                                        if (target != null) AppUpdateManager.retryInstall(target)
                                                    },
                                                )
                                            } else if (ins.retry == RetryKind.DOWNLOAD && available != null && action is UpdateAction.InAppApk) {
                                                SPrimaryButton(
                                                    resources.getString(R.string.settings_screen_retry_download),
                                                    height = SDimen.InCardButton,
                                                    modifier = Modifier.testTag("settings_retry_update"),
                                                    onClick = { AppUpdateManager.startDownload(context.applicationContext, available) },
                                                )
                                            }
                                            val releaseUrl = available?.releaseUrl?.takeIf { it.isNotBlank() }
                                            if (releaseUrl != null && action is UpdateAction.InAppApk) {
                                                SSecondaryButton(
                                                    resources.getString(R.string.settings_screen_open_download_page),
                                                    height = SDimen.InCardButton,
                                                    modifier = Modifier.testTag("settings_update_open_release"),
                                                    onClick = { openDownloadPage(releaseUrl) },
                                                )
                                            }
                                        }
                                        else -> Unit
                                    }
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
            title = resources.getString(R.string.settings_screen_clear_all_web_data_199),
            body = resources.getString(R.string.settings_screen_this_clears_system_webview_cookies_site_storage) +
                resources.getString(R.string.settings_screen_but_you_may_need_to_sign_in),
            confirmText = resources.getString(R.string.settings_screen_clear_all),
            dismissText = resources.getString(R.string.bind_screen_cancel),
            destructive = true,
            onConfirm = {
                WebViewSessions.clearAllWebData(context)
                onAllWebDataCleared()
                confirmClear = false
                scope.launch { snackbar.showSnackbar(resources.getString(R.string.settings_screen_cleared_all_web_data_connection_settings_were)) }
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
    val resources = LocalResources.current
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
                        contentDescription = resources.getString(R.string.settings_screen_allowed),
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
                    resources.getString(R.string.settings_screen_allowed_system_settings),
                    height = SDimen.InCardButton,
                    onClick = onOpenSettings,
                )
            } else {
                // 卡片内两个操作同尺寸（48dp），不抢页面主按钮的视觉重量。
                SPrimaryButton(
                    resources.getString(R.string.settings_screen_allow),
                    height = SDimen.InCardButton,
                    modifier = Modifier.testTag("${tag}_grant"),
                    onClick = onGrant,
                )
                SSecondaryButton(resources.getString(R.string.settings_screen_system_settings), height = SDimen.InCardButton, onClick = onOpenSettings)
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
        appendLine(AppStrings.get(R.string.settings_screen_dsh_remote_diagnostics))
        appendLine(AppStrings.get(R.string.settings_screen_time_s, time))
        appendLine(AppStrings.get(R.string.settings_screen_app_s, appVersion))
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("System WebView: $webViewVersion")
        appendLine(AppStrings.get(R.string.settings_screen_device_s_s, Build.MANUFACTURER, Build.MODEL))
        appendLine(AppStrings.get(R.string.settings_screen_network_s, network))
        appendLine(AppStrings.get(R.string.settings_screen_session_isolation_s, isolation))
        appendLine(AppStrings.get(R.string.settings_screen_plain_http_loopback_or_any_host_explicitly))
        appendLine(AppStrings.get(R.string.settings_screen_saved_connections_s, profileCount))
        append(AppStrings.get(R.string.settings_screen_this_report_excludes_connection_names_urls_tokens))
    }
}

private fun copyText(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText(AppStrings.get(R.string.settings_screen_dsh_diagnostics), text))
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatUpdateBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}

private fun installStateText(state: InstallUiState): String = when (state) {
    InstallUiState.Idle -> ""
    is InstallUiState.Downloading -> {
        val total = state.totalBytes
        if (total != null && total > 0L) {
            AppStrings.get(
                R.string.install_state_downloading_progress,
                state.latestVersion,
                formatUpdateBytes(state.downloadedBytes),
                formatUpdateBytes(total),
            )
        } else {
            AppStrings.get(R.string.install_state_downloading, state.latestVersion, formatUpdateBytes(state.downloadedBytes))
        }
    }
    is InstallUiState.Verifying -> AppStrings.get(R.string.install_state_verifying, state.latestVersion)
    is InstallUiState.ReadyToInstall -> AppStrings.get(R.string.install_state_ready, state.latestVersion)
    is InstallUiState.NeedPermission -> AppStrings.get(R.string.install_state_need_permission, state.latestVersion)
    is InstallUiState.Installing -> AppStrings.get(R.string.install_state_installing, state.latestVersion)
    is InstallUiState.Installed -> AppStrings.get(R.string.install_state_installed, state.version)
    is InstallUiState.Cancelled -> AppStrings.get(R.string.install_state_cancelled)
    is InstallUiState.Failed -> state.message
}
