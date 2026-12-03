package com.bbbond.dshapp.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.store.VaultException
import com.bbbond.dshapp.token.BindDraft
import com.bbbond.dshapp.token.CredentialDecision
import com.bbbond.dshapp.token.CredentialEditPolicy
import com.bbbond.dshapp.token.CredentialEditResult
import com.bbbond.dshapp.token.NavigationPolicy
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import com.bbbond.dshapp.token.UrlNormalizer
import com.bbbond.dshapp.token.CleartextPolicy
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.net.URI
import java.time.Instant

/**
 * 绑定/编辑页。
 *
 * 安全边界（设计 §4.3、§6、§11）：
 * - 启动令牌加密保存在本机（DataStore 只存密文信封），Profile/日志不出现明文；
 *   后续打开连接会解密并复用，服务端撤销后仍需要更新新令牌；
 * - 不自动读取剪贴板，只有用户点“从剪贴板粘贴”才读取；
 * - 明文 HTTP 必须由用户显式勾选同意，且只接受私有网络地址/本机名称，不自动放行；
 * - 保存前检查 token 是否混入 path/query，`#` 片段不写入 baseUrl；
 * - 编辑导致 Origin/路径变化时提示可能需要重新认证；
 * - 与其他连接同主机时提示 Cookie 不按端口隔离。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BindScreen(
    profileId: String?,
    sharedUrl: String?,
    incomingShare: String?,
    onAcceptShare: (String) -> Unit,
    onDismissShare: (String) -> Unit,
    onSaved: (id: String, openWorkspace: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository.get(context) }
    val vault by repo.state.collectAsState()
    val editing = remember(profileId, vault) { vault.profiles.firstOrNull { it.id == profileId } }
    val rebind = editing?.status == ProfileStatus.invalid
    val colors = MaterialTheme.colorScheme

    var url by remember(profileId) { mutableStateOf(editing?.baseUrl.orEmpty()) }
    var token by remember(profileId) { mutableStateOf("") }
    var tokenOrigin by remember(profileId) { mutableStateOf<String?>(null) }
    var name by remember(profileId) { mutableStateOf(editing?.name.orEmpty()) }
    var mode by remember(profileId) { mutableStateOf(editing?.connectionMode ?: ConnectionMode.direct) }
    var favorite by remember(profileId) { mutableStateOf(editing?.favorite ?: false) }
    var setDefault by remember(profileId) {
        mutableStateOf(
            editing?.let { vault.defaultProfileId == it.id }
                ?: (vault.profiles.isEmpty() && vault.defaultProfileId == null),
        )
    }
    var openExternal by remember(profileId) { mutableStateOf(editing?.openExternalLinksInBrowser ?: true) }
    var desktopSite by remember(profileId) { mutableStateOf(editing?.desktopSite ?: false) }
    var allowPrivateHttp by remember(profileId) { mutableStateOf(editing?.allowPrivateHttp ?: false) }
    var error by remember { mutableStateOf<String?>(null) }
    var fragmentCarriedCredential by remember { mutableStateOf(false) }
    var strippedSensitiveParams by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var confirmUrlChange by remember { mutableStateOf(false) }
    var tokenEdited by remember(profileId) { mutableStateOf(false) }
    var tokenCleared by remember(profileId) { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    // 预填（分享链接）也必须算作初始值，否则一进页面就提示有未保存修改。
    var draftBaseline by remember(profileId) {
        mutableStateOf(initialBindDraft(editing, sharedUrl, setDefault))
    }
    val hasSavedToken = editing?.id?.let { repo.hasSavedToken(it) } ?: false
    val fold = rememberFoldInfo()

    fun snapshot(): BindDraft = BindDraft(
        url = url, token = token, name = name, mode = mode, favorite = favorite,
        setDefault = setDefault, openExternal = openExternal, desktopSite = desktopSite,
        allowPrivateHttp = allowPrivateHttp, tokenCleared = tokenCleared,
    )
    val draftDirty = !snapshot().hasSameContent(draftBaseline)

    fun requestLeave() {
        if (draftDirty) confirmDiscard = true else onCancel()
    }

    // 系统返回：草稿有改动时拦截并确认；保存中一律拦住。
    // 无改动时不再拦截，交给 Navigation 处理，Android 14+ 的预测性返回手势
    // 才能正常预览并播放退出转场。
    BackHandler(enabled = draftDirty || busy) { if (!busy) requestLeave() }

    fun inputUrl(raw: String) {
        val parsed = TokenUrl.parse(raw)
        if (parsed != null) {
            url = parsed.baseUrl
            if (parsed.credentialParamName != null) {
                token = parsed.token.orEmpty()
                tokenOrigin = if (token.isNotBlank()) NavigationPolicy.origin(parsed.baseUrl) else null
                tokenEdited = true
                if (!parsed.token.isNullOrEmpty()) tokenCleared = false
            }
            val fragment = raw.substringAfter('#', "")
            fragmentCarriedCredential = fragment.contains("token=", ignoreCase = true) ||
                fragment.contains("access_token", ignoreCase = true)
            strippedSensitiveParams = parsed.strippedSensitiveParams
        } else {
            url = raw
            fragmentCarriedCredential = false
            strippedSensitiveParams = emptyList()
        }
        error = null
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents
        if (raw != null) {
            val parsed = TokenUrl.parse(raw)
            if (parsed?.token.isNullOrEmpty()) {
                error = "二维码不包含有效的 DSH Web 启动链接"
            } else {
                inputUrl(raw)
            }
        }
    }

    LaunchedEffect(sharedUrl) {
        if (sharedUrl != null) {
            inputUrl(sharedUrl)
            draftBaseline = snapshot()
        }
    }

    val canHandleShare = !busy && !confirmUrlChange && !confirmDiscard
    LaunchedEffect(incomingShare, draftDirty, canHandleShare) {
        if (incomingShare != null && canHandleShare && !draftDirty) onAcceptShare(incomingShare)
    }

    val parsedPreview = remember(url) { TokenUrl.parse(url) }
    val previewBaseUrl = remember(parsedPreview) { parsedPreview?.let { EntryUrl.sanitize(it.baseUrl) } }
    val isHttp = UrlNormalizer.scheme(url) == "http"
    val multiProfile = remember { WebViewSessions.supportsMultiProfile(context) }
    val sameOriginProfile = remember(previewBaseUrl, vault.profiles, profileId) {
        previewBaseUrl?.let { candidate ->
            vault.profiles.firstOrNull { it.id != profileId && NavigationPolicy.sameOrigin(it.baseUrl, candidate) }
        }
    }
    val addressChanged = remember(previewBaseUrl, editing?.baseUrl) {
        editing != null && previewBaseUrl != null && EntryUrl.identityChanged(editing.baseUrl, previewBaseUrl)
    }

    fun save(confirmedChange: Boolean = false) {
        val parsed = TokenUrl.parse(url) ?: run {
            error = "地址无效：仅支持完整 http(s) 地址，请检查用户信息、端口或重复 token 参数"
            return
        }
        val baseUrl = EntryUrl.sanitize(parsed.baseUrl)
        val typedToken = (parsed.token ?: token).trim().ifBlank { null }
        val destinationOrigin = NavigationPolicy.origin(baseUrl)
        if (typedToken != null && parsed.token == null) {
            if (tokenOrigin != null && tokenOrigin != destinationOrigin) {
                error = "服务器地址已更改，请清空当前令牌，或输入新服务器的启动令牌。"
                return
            }
            // 未填写地址时输入的令牌，在第一次保存尝试时绑定当前地址。
            tokenOrigin = destinationOrigin
        }
        // 保存前决策：换 Origin 且未显式替换/清除时不写库，避免旧令牌被用于新服务器。
        val decision = when (val resolution = CredentialEditPolicy.resolve(
            originalBaseUrl = editing?.baseUrl,
            hasSavedToken = hasSavedToken,
            destinationBaseUrl = baseUrl,
            tokenText = typedToken.orEmpty(),
            tokenEdited = tokenEdited || parsed.token != null,
            explicitlyCleared = tokenCleared,
        )) {
            is CredentialEditResult.Decided -> resolution.decision
            CredentialEditResult.ReplacementRequiredForNewOrigin -> {
                error = CredentialEditPolicy.ORIGIN_CHANGED_MESSAGE
                return
            }
        }
        val uri = runCatching { URI(baseUrl) }.getOrNull() ?: run {
            error = "地址无效：无法解析入口地址"
            return
        }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            error = "地址无效：只支持 http(s)"
            return
        }
        when (UrlNormalizer.cleartextPolicy(baseUrl, allowPrivateHttp)) {
            CleartextPolicy.blockedPublic -> {
                error = "明文 HTTP 只允许私有网络地址或本机名称（如 192.168.x.x、10.x.x.x、nas.local）。公网地址请使用 HTTPS。"
                return
            }
            CleartextPolicy.blockedNotConfirmed -> {
                error = "HTTP 不加密，只应在受信任的私有网络使用。请先勾选“允许使用明文 HTTP 连接此私有地址”。"
                return
            }
            CleartextPolicy.secure, CleartextPolicy.allowedPrivate -> Unit
        }
        // 重新绑定本身就是“重新认证”流程，不再叠加二次确认；普通编辑改地址才提示。
        if (!confirmedChange && addressChanged && !rebind) {
            confirmUrlChange = true
            return
        }
        busy = true
        try {
            val now = Instant.now().toString()
            val id = editing?.id ?: repo.newProfileId()
            val effectiveName = when {
                editing != null && rebind -> editing.name
                name.isNotBlank() -> name.trim()
                host.isNotBlank() -> host
                else -> "DSH Web"
            }
            val base = editing ?: ConnectionProfile(
                id = id, name = effectiveName, baseUrl = baseUrl, createdAt = now, updatedAt = now,
            )
            val profile = base.copy(
                name = effectiveName,
                baseUrl = baseUrl,
                connectionMode = mode,
                favorite = favorite,
                customUserAgent = editing?.customUserAgent ?: false,
                openExternalLinksInBrowser = openExternal,
                desktopSite = desktopSite,
                allowPrivateHttp = scheme == "http" && allowPrivateHttp,
                status = if (rebind) ProfileStatus.ok else (editing?.status ?: ProfileStatus.ok),
                updatedAt = now,
                // 明文不进入 Profile/StateFlow；令牌由仓库加密保存。
                token = null,
                credentialParamName = parsed.credentialParamName ?: editing?.credentialParamName ?: "token",
            )
            val saved = repo.saveProfile(profile, setDefault, credential = decision)
            if (saved == null) {
                error = when (repo.lastWriteError) {
                    is VaultException.DecryptFailed -> "无法读取已保存的启动令牌。连接未更改，请重试、输入新令牌或选择清除。"
                    is VaultException.CredentialInAddress -> "启动令牌出现在地址路径或其他参数中。请从地址中移除令牌，使用下方“启动令牌”输入框。"
                    else -> "保存失败，原有数据未更改。请重试。"
                }
                return
            }
            if (decision is CredentialDecision.Replace) {
                // 以仓库规范化后的地址组装，保证 TransientEntries 的 Origin 绑定一致。
                TransientEntries.put(saved.id, TokenUrl.assemble(saved.baseUrl, TokenUrl.CREDENTIAL_PARAM, decision.token))
            }
            token = ""
            tokenOrigin = null
            tokenEdited = false
            tokenCleared = false
            // 保存成功后快照同步前移，返回键不再提示放弃修改。
            draftBaseline = snapshot()
            onSaved(saved.id, editing == null || rebind || confirmedChange)
        } catch (_: Exception) {
            error = "保存失败，原有数据未更改。请重试。"
        } finally {
            busy = false
        }
    }

    Scaffold(
        modifier = Modifier.avoidOccludingHinge(fold).imePadding(),
        containerColor = colors.background,
        contentColor = colors.onBackground,
        topBar = {
            TopAppBar(
                title = { Text(if (rebind) "重新绑定「${editing?.name}」" else if (editing != null) "编辑连接" else "添加连接") },
                navigationIcon = {
                    IconButton(onClick = { requestLeave() }, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        bottomBar = {
            Surface(color = colors.surfaceContainerLow, contentColor = colors.onSurface) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { requestLeave() }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
                    Button(
                        onClick = { save() },
                        enabled = !busy && url.isNotBlank(),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("bind_save"),
                    ) { Text(if (busy) "保存中…" else if (editing != null) "保存修改" else "保存并打开") }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                if (rebind) "更新连接信息后继续使用原工作区；新令牌会覆盖旧值，留空则保留已保存令牌。" else "保存远程 DSH Web 地址；启动令牌会加密保存在本机，后续自动复用，不需要反复填写。",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
            )

            Card(
                Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("连接信息", style = MaterialTheme.typography.titleMedium, color = colors.primary, modifier = Modifier.semantics { heading() })
                    OutlinedTextField(
                        url, { inputUrl(it) }, label = { Text("DSH Web 地址") },
                        supportingText = { Text("支持粘贴完整启动 URL；保存时移除 token 与 # 片段") },
                        singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().testTag("bind_url"),
                    )
                    if (fragmentCarriedCredential) {
                        Text(
                            "地址的 # 片段含启动凭据，已丢弃且不会保存；请把令牌粘贴到下方输入框。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                    if (strippedSensitiveParams.isNotEmpty()) {
                        Text(
                            "已从地址中移除敏感参数：${strippedSensitiveParams.joinToString()}（不会保存）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Row {
                        TextButton(
                            onClick = {
                                val clip = readClipboard(context)
                                if (clip.isNullOrBlank()) error = "剪贴板中没有可粘贴的文本" else inputUrl(clip)
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("bind_paste"),
                        ) { Text("从剪贴板粘贴启动链接") }
                        TextButton(
                            onClick = {
                                scanner.launch(ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("对准 DSH Web 启动二维码")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false))
                            },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("bind_scan"),
                        ) { Text("扫码") }
                    }
                    OutlinedTextField(
                        token, {
                            if (it != token) {
                                tokenOrigin = if (it.isNotBlank()) NavigationPolicy.origin(url) else null
                            }
                            token = it
                            if (it.isNotEmpty()) {
                                tokenEdited = true
                                tokenCleared = false
                            }
                            error = null
                        },
                        label = { Text("启动令牌（加密保存）") },
                        supportingText = {
                            Text(
                                when {
                                    tokenCleared -> "保存后将清除本机已保存的令牌。"
                                    hasSavedToken -> "本机已加密保存；留空保留，输入新值会替换。密码框内容不会写入日志。"
                                    else -> "加密保存在本机，后续打开自动复用；服务端撤销或重启后仍需更新。"
                                },
                            )
                        },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().testTag("bind_token").semantics { password() },
                    )
                    if (hasSavedToken) {
                        ToggleRow(
                            "清除已保存令牌（保存后生效）", tokenCleared,
                            onChange = { cleared ->
                                tokenCleared = cleared
                                if (cleared) {
                                    token = ""
                                    tokenOrigin = null
                                }
                                error = null
                            },
                            tag = "bind_clear_token",
                        )
                    }
                    OutlinedTextField(
                        name, { name = it }, label = { Text("名称（可选）") }, enabled = !busy,
                        singleLine = true, shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().testTag("bind_name"),
                    )
                    Text("网络连接方式", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ConnectionMode.entries.forEach { candidate ->
                            FilterChip(
                                selected = mode == candidate,
                                onClick = { mode = candidate },
                                label = {
                                    Text(
                                        when (candidate) {
                                            ConnectionMode.direct -> "直连"
                                            ConnectionMode.tailscale -> "Tailscale"
                                            ConnectionMode.systemVpn -> "VPN"
                                        },
                                    )
                                },
                                enabled = !busy,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            setDefault, { setDefault = it },
                            enabled = !busy && !rebind,
                            modifier = Modifier.testTag("bind_default"),
                        )
                        Text("设为默认启动连接（下次冷启动直接打开）", modifier = Modifier.weight(1f).padding(start = 8.dp))
                    }
                }
            }

            Card(
                Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("安全与显示", style = MaterialTheme.typography.titleMedium, color = colors.primary, modifier = Modifier.semantics { heading() })
                    ToggleRow("收藏此连接", favorite, onChange = { favorite = it })
                    ToggleRow("外部链接用系统浏览器打开", openExternal, onChange = { openExternal = it })
                    ToggleRow("桌面版网页（桌面 User-Agent + 整页缩放，仅此连接）", desktopSite, onChange = { desktopSite = it })
                    if (isHttp) {
                        ToggleRow("我了解风险，允许使用明文 HTTP 连接此私有地址", allowPrivateHttp, { allowPrivateHttp = it }, tag = "bind_http_consent")
                        Text(
                            "HTTP 会暴露 Cookie 和页面内容，只应在受信任的局域网使用。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            }

            if (sameOriginProfile != null) {
                WarningCard(
                    title = "已有连接使用相同主机和端口",
                    body = if (multiProfile) {
                        "「${sameOriginProfile.name}」与当前地址同源。本设备支持独立 WebView 配置，登录状态相互隔离；仍建议为不同实例使用不同子域名，避免 Cookie 路径冲突。"
                    } else {
                        "「${sameOriginProfile.name}」与当前地址同源。本设备的 WebView 共享 Cookie 存储且不按端口隔离，两个连接可能共享或串扰登录状态。建议为不同实例使用不同子域名。"
                    },
                )
            }
            if (addressChanged) {
                WarningCard(
                    title = "地址已变更",
                    body = "现有登录状态可能不适用于新地址；保存后可能需要按网页提示重新认证。应用不会复制或迁移 Cookie。",
                )
            }

            error?.let {
                Card(
                    Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer),
                    shape = MaterialTheme.shapes.large,
                ) { Text(it, Modifier.padding(16.dp)) }
            }
        }
    }

    if (confirmUrlChange) {
        AlertDialog(
            onDismissRequest = { confirmUrlChange = false },
            title = { Text("地址已变更") },
            text = { Text("新地址的 Origin 或路径与已保存的不同。现有 Cookie 可能不适用于新地址，保存后需要按网页提示重新认证。") },
            confirmButton = {
                TextButton(onClick = { confirmUrlChange = false; save(confirmedChange = true) }) {
                    Text("保存并重新认证")
                }
            },
            dismissButton = { TextButton(onClick = { confirmUrlChange = false }) { Text("取消") } },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃未保存的修改？") },
            text = { Text("返回后，这次输入的地址、令牌和名称不会保存。") },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onCancel() }) { Text("放弃修改") }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
        )
    }

    if (incomingShare != null && canHandleShare && draftDirty) {
        AlertDialog(
            onDismissRequest = { onDismissShare(incomingShare) },
            title = { Text("打开新分享的连接？") },
            text = { Text("当前表单有未保存的修改。打开新链接会放弃这次修改。") },
            confirmButton = {
                TextButton(onClick = { onAcceptShare(incomingShare) }) { Text("放弃修改并打开链接") }
            },
            dismissButton = {
                TextButton(onClick = { onDismissShare(incomingShare) }) { Text("继续编辑") }
            },
        )
    }
}

/** 进入页面时的初始值：分享链接预填也算初始状态，不能先当作用户修改。 */
private fun initialBindDraft(
    editing: ConnectionProfile?,
    sharedUrl: String?,
    setDefault: Boolean,
): BindDraft {
    var draft = BindDraft(
        url = editing?.baseUrl.orEmpty(),
        token = "",
        name = editing?.name.orEmpty(),
        mode = editing?.connectionMode ?: ConnectionMode.direct,
        favorite = editing?.favorite ?: false,
        setDefault = setDefault,
        openExternal = editing?.openExternalLinksInBrowser ?: true,
        desktopSite = editing?.desktopSite ?: false,
        allowPrivateHttp = editing?.allowPrivateHttp ?: false,
    )
    if (sharedUrl != null) {
        val parsed = TokenUrl.parse(sharedUrl)
        draft = if (parsed != null) {
            draft.copy(
                url = parsed.baseUrl,
                token = if (parsed.credentialParamName != null) parsed.token.orEmpty() else draft.token,
            )
        } else {
            draft.copy(url = sharedUrl)
        }
    }
    return draft
}

@Composable
private fun WarningCard(title: String, body: String) {
    Card(
        Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        // 整行可切换（48dp 触控目标）；Switch 本身不重复注册点击语义。
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** 用户显式点击后才读取剪贴板；不支持后台/启动时自动探测。 */
private fun readClipboard(context: Context): String? {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val clip = manager?.primaryClip?.takeIf { it.itemCount > 0 } ?: return null
    return clip.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
}

/** 入口 URL 去除片段，编辑时比较服务器与挂载路径。 */
private object EntryUrl {
    fun sanitize(baseUrl: String): String = baseUrl.substringBefore('#')

    fun identityChanged(oldUrl: String, newUrl: String): Boolean {
        val oldPath = runCatching { URI(oldUrl).rawPath.ifEmpty { "/" } }.getOrNull() ?: return true
        val newPath = runCatching { URI(newUrl).rawPath.ifEmpty { "/" } }.getOrNull() ?: return true
        return !NavigationPolicy.sameOrigin(oldUrl, newUrl) || oldPath != newPath
    }
}

/** 仅用于测试/诊断的 origin 计算，不进入 Profile 持久化。 */
internal fun originOf(url: String): String? = runCatching { NavigationPolicy.origin(url) }.getOrNull()
