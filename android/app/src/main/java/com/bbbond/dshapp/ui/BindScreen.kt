package com.bbbond.dshapp.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bbbond.dshapp.R
import androidx.compose.ui.res.stringResource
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
import com.bbbond.dshapp.ui.smartisan.NoticeTone
import com.bbbond.dshapp.ui.smartisan.SAppBar
import com.bbbond.dshapp.ui.smartisan.SCard
import com.bbbond.dshapp.ui.smartisan.SCheckRow
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SDialog
import com.bbbond.dshapp.ui.smartisan.SDimen
import com.bbbond.dshapp.ui.smartisan.SNotice
import com.bbbond.dshapp.ui.smartisan.SPage
import com.bbbond.dshapp.ui.smartisan.SButtonBar
import com.bbbond.dshapp.ui.smartisan.SCardParagraph
import com.bbbond.dshapp.ui.smartisan.SDivider
import com.bbbond.dshapp.ui.smartisan.SPrimaryButton
import com.bbbond.dshapp.ui.smartisan.SSecondaryButton
import com.bbbond.dshapp.ui.smartisan.SSectionTitle
import com.bbbond.dshapp.ui.smartisan.SSegmented
import com.bbbond.dshapp.ui.smartisan.STextButton
import com.bbbond.dshapp.ui.smartisan.STextField
import com.bbbond.dshapp.ui.smartisan.SType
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
 *
 * 界面使用实色内容卡片、轻量顶栏与底部胶囊保存按钮
 * + 分组卡片（连接信息 / 网络连接方式 / 安全与显示）+ 底部固定主按钮。
 * 这里只换皮：草稿快照、返回拦截、令牌决策与保存流程与改造前完全一致。
 */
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
    // 「返回时保存」的意图要跨过「地址已变更」二次确认，否则确认后会退回默认导航。
    var pendingLeaveAfterSave by remember { mutableStateOf(false) }
    // 预填（分享链接）也必须算作初始值，否则一进页面就提示有未保存修改。
    var draftBaseline by remember(profileId) {
        mutableStateOf(initialBindDraft(editing, sharedUrl, setDefault))
    }
    val hasSavedToken = editing?.id?.let { repo.hasSavedToken(it) } ?: false
    val fold = rememberFoldInfo()
    val scroll = rememberScrollState()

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

    fun inputToken(raw: String) {
        if (raw != token) {
            tokenOrigin = if (raw.isNotBlank()) NavigationPolicy.origin(url) else null
        }
        token = raw
        if (raw.isNotEmpty()) {
            tokenEdited = true
            tokenCleared = false
        }
        error = null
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

    fun save(confirmedChange: Boolean = false, leaveAfterSave: Boolean = false) {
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
            pendingLeaveAfterSave = leaveAfterSave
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
            pendingLeaveAfterSave = false
            if (leaveAfterSave) {
                // 从「返回时保存」进入：保存成功后直接回连接列表，
                // 不再按新连接的默认行为自动进入工作台。
                onCancel()
            } else {
                onSaved(saved.id, editing == null || rebind || confirmedChange)
            }
        } catch (_: Exception) {
            error = "保存失败，原有数据未更改。请重试。"
        } finally {
            busy = false
        }
    }

    val title = when {
        rebind -> "重新绑定「${editing?.name}」"
        editing != null -> "编辑连接"
        else -> "添加连接"
    }
    val canCommit = !busy && url.isNotBlank()
    val saveLabel = when {
        busy -> "保存中…"
        editing != null -> "保存修改"
        else -> "保存并打开"
    }

    SPage(modifier = Modifier.avoidOccludingHinge(fold).imePadding()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            SAppBar(
                title = title,
                onBack = { if (!busy) requestLeave() },
            )

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(scroll)
                    .testTag("formScroll"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 600.dp).fillMaxWidth()) {
                    Text(
                        stringResource(if (rebind) R.string.bind_rebind_intro else R.string.bind_intro),
                        style = SType.RowSubtitle,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )

                    // ------------------------------------------------ 连接信息
                    SSectionTitle("连接信息", modifier = Modifier.semantics { heading() })
                    SCard {
                        BindField {
                            STextField(
                                value = url,
                                onValueChange = { inputUrl(it) },
                                label = "DSH Web 地址",
                                placeholder = "https://你的服务器/ui/",
                                singleLine = true,
                                enabled = !busy,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                inputModifier = Modifier.testTag("bind_url"),
                            )
                        }
                        if (fragmentCarriedCredential) {
                            SDivider()
                            SCardParagraph("地址的 # 片段含启动凭据，已丢弃且不会保存；请把令牌粘贴到下方输入框。", danger = true)
                        }
                        if (strippedSensitiveParams.isNotEmpty()) {
                            SDivider()
                            SCardParagraph("已从地址中移除敏感参数：${strippedSensitiveParams.joinToString()}（不会保存）。")
                        }
                        SDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            STextButton(
                                stringResource(R.string.bind_paste_label),
                                modifier = Modifier.weight(1f).testTag("bind_paste"),
                                enabled = !busy,
                                onClick = {
                                    val clip = readClipboard(context)
                                    if (clip.isNullOrBlank()) error = "剪贴板中没有可粘贴的文本" else inputUrl(clip)
                                },
                            )
                            STextButton(
                                "扫码",
                                modifier = Modifier.weight(1f).testTag("bind_scan"),
                                enabled = !busy,
                                onClick = {
                                    scanner.launch(ScanOptions()
                                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        .setPrompt("对准 DSH Web 启动二维码")
                                        .setBeepEnabled(false)
                                        .setOrientationLocked(false))
                                },
                            )
                        }
                        SDivider()
                        BindField {
                            STextField(
                                value = token,
                                onValueChange = { inputToken(it) },
                                label = "启动令牌（加密保存）",
                                placeholder = "粘贴启动令牌，或留空保留已保存的",
                                supportingText = when {
                                    tokenCleared -> "保存后将清除本机已保存的令牌。"
                                    hasSavedToken -> "本机已加密保存；留空保留，输入新值会替换。密码框内容不会写入日志。"
                                    else -> stringResource(R.string.bind_token_hint)
                                },
                                singleLine = true,
                                enabled = !busy,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                                inputModifier = Modifier.testTag("bind_token"),
                            )
                        }
                        if (hasSavedToken) {
                            SDivider()
                            BindCheckRow(
                                title = "清除已保存令牌（保存后生效）",
                                checked = tokenCleared,
                                onCheckedChange = { cleared ->
                                    tokenCleared = cleared
                                    if (cleared) {
                                        token = ""
                                        tokenOrigin = null
                                    }
                                    error = null
                                },
                                tag = "bind_clear_token",
                                enabled = !busy,
                                showDivider = false,
                            )
                        }
                        SDivider()
                        BindField {
                            STextField(
                                value = name,
                                onValueChange = { name = it },
                                label = "名称（可选）",
                                placeholder = "留空时使用主机名",
                                singleLine = true,
                                enabled = !busy,
                                inputModifier = Modifier.testTag("bind_name"),
                            )
                        }
                    }

                    // ------------------------------------------------ 网络连接方式
                    SSectionTitle("网络连接方式", modifier = Modifier.semantics { heading() })
                    SCard {
                        Column(Modifier.fillMaxWidth().padding(horizontal = SDimen.CardMargin, vertical = SDimen.CardMargin)) {
                            SSegmented(
                                options = ConnectionMode.entries.map { modeLabel(it) },
                                selectedIndex = ConnectionMode.entries.indexOf(mode),
                                enabled = !busy,
                                // 保存中禁用切换，沿用原有草稿和保存逻辑。
                                onSelect = { index -> if (!busy) mode = ConnectionMode.entries[index] },
                            )
                        }
                        SDivider()
                        BindCheckRow(
                            title = "设为默认启动连接",
                            subtitle = "下次冷启动直接打开",
                            checked = setDefault,
                            onCheckedChange = { setDefault = it },
                            tag = "bind_default",
                            enabled = !busy && !rebind,
                            showDivider = false,
                        )
                    }

                    // ------------------------------------------------ 安全与显示
                    SSectionTitle("安全与显示", modifier = Modifier.semantics { heading() })
                    SCard {
                        BindCheckRow(
                            title = "收藏此连接",
                            checked = favorite,
                            onCheckedChange = { favorite = it },
                        )
                        BindCheckRow(
                            title = "外部链接用系统浏览器打开",
                            checked = openExternal,
                            onCheckedChange = { openExternal = it },
                        )
                        BindCheckRow(
                            title = "桌面版网页",
                            subtitle = "桌面 User-Agent + 整页缩放，仅此连接",
                            checked = desktopSite,
                            onCheckedChange = { desktopSite = it },
                            // 没有明文 HTTP 时这一行就是卡片末行，末行不加线。
                            showDivider = !isHttp,
                        )
                        if (isHttp) {
                            BindCheckRow(
                                title = "我了解风险，允许使用明文 HTTP 连接此私有地址",
                                checked = allowPrivateHttp,
                                onCheckedChange = { allowPrivateHttp = it },
                                tag = "bind_http_consent",
                            )
                            SCardParagraph("HTTP 会暴露 Cookie 和页面内容，只应在受信任的局域网使用。", danger = true)
                        }
                    }

                    // ------------------------------------------------ 提示与错误
                    if (sameOriginProfile != null) {
                        SNotice(
                            message = "已有连接使用相同主机和端口\n" + if (multiProfile) {
                                "「${sameOriginProfile.name}」与当前地址同源。本设备支持独立 WebView 配置，登录状态相互隔离；仍建议为不同实例使用不同子域名，避免 Cookie 路径冲突。"
                            } else {
                                "「${sameOriginProfile.name}」与当前地址同源。本设备的 WebView 共享 Cookie 存储且不按端口隔离，两个连接可能共享或串扰登录状态。建议为不同实例使用不同子域名。"
                            },
                            tone = NoticeTone.Warning,
                            modifier = Modifier.padding(top = SDimen.CardMargin),
                        )
                    }
                    if (addressChanged) {
                        SNotice(
                            message = "地址已变更\n现有登录状态可能不适用于新地址；保存后可能需要按网页提示重新认证。应用不会复制或迁移 Cookie。",
                            tone = NoticeTone.Warning,
                            modifier = Modifier.padding(top = SDimen.CardMargin),
                        )
                    }
                    error?.let {
                        SCard(Modifier.padding(top = SDimen.CardMargin)) {
                            Text(
                                it,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = SDimen.CardMargin, vertical = SDimen.CardMargin)
                                    .testTag("bind_error"),
                                style = SType.DialogBody.copy(color = SColor.Danger),
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                }
            }

            Box(
                Modifier.fillMaxWidth().background(SColor.Page).navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                SPrimaryButton(
                    text = saveLabel,
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("bind_save"),
                    enabled = canCommit,
                    onClick = { save() },
                )
            }
        }
    }

    if (confirmUrlChange) {
        SDialog(
            title = "地址已变更",
            body = "新地址的 Origin 或路径与已保存的不同。现有 Cookie 可能不适用于新地址，保存后需要按网页提示重新认证。",
            confirmText = "保存并重新认证",
            dismissText = "取消",
            onConfirm = {
                val leave = pendingLeaveAfterSave
                pendingLeaveAfterSave = false
                confirmUrlChange = false
                save(confirmedChange = true, leaveAfterSave = leave)
            },
            onDismiss = {
                pendingLeaveAfterSave = false
                confirmUrlChange = false
            },
        )
    }

    if (confirmDiscard) {
        // 有未保存修改时，返回路径给三个明确出口：
        // 取消（留在页面）、返回（放弃修改回列表）、保存（保存后回列表）。
        // 右侧主操作固定为「保存」，沿用同一个保存流程。
        SDialog(
            title = "有未保存的修改",
            body = "可以直接保存后返回，也可以放弃这次修改。",
            dismissText = "取消",
            neutralText = "返回",
            neutralDanger = true,
            confirmText = "保存",
            onDismiss = { confirmDiscard = false },
            onNeutral = {
                confirmDiscard = false
                onCancel()
            },
            onConfirm = {
                confirmDiscard = false
                save(leaveAfterSave = true)
            },
            dismissTag = "discard_cancel",
            neutralTag = "discard_return",
            confirmTag = "discard_save",
        )
    }

    if (incomingShare != null && canHandleShare && draftDirty) {
        SDialog(
            title = "打开新分享的连接？",
            body = "当前表单有未保存的修改。打开新链接会放弃这次修改。",
            confirmText = "放弃修改并打开链接",
            dismissText = "继续编辑",
            destructive = true,
            onConfirm = { onAcceptShare(incomingShare) },
            onDismiss = { onDismissShare(incomingShare) },
        )
    }
}

/**
 * 卡片内的字段区块：横向 16dp、纵向 12dp 内边距。
 */
@Composable
private fun BindField(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { content() }
}

/**
 * 勾选行：[SCheckRow] 负责外观与整行点击；带 [tag] 时把 tag 直接挂在可点击的
 * 行节点上，`performClick()` 与 `assertIsOn()` 都能直接命中。
 */
@Composable
private fun BindCheckRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    showDivider: Boolean = true,
) {
    SCheckRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = if (tag == null) Modifier else Modifier.testTag(tag),
        subtitle = subtitle,
        enabled = enabled,
        showDivider = showDivider,
    )
}

/** 网络方式的分段文案：与连接列表、失败提示里的叫法保持一致。 */
private fun modeLabel(mode: ConnectionMode): String = when (mode) {
    ConnectionMode.direct -> "直连"
    ConnectionMode.tailscale -> "Tailscale"
    ConnectionMode.systemVpn -> "VPN"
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
