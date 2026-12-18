package com.bbbond.dshapp.ui

import androidx.compose.ui.platform.LocalResources
import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.LocalizedCaptureActivity
import com.bbbond.dshapp.localization.AppStrings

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
 * - 明文 HTTP 必须由用户显式勾选同意，授权后允许任意合法主机，不自动放行；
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
    onCredentialChanged: (String) -> Unit = {},
    onCancel: () -> Unit,
) {
    val resources = LocalResources.current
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
                error = resources.getString(R.string.bind_screen_the_qr_code_does_not_contain_a)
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
            error = resources.getString(R.string.bind_screen_invalid_address_use_a_complete_http_s)
            return
        }
        val baseUrl = EntryUrl.sanitize(parsed.baseUrl)
        val typedToken = (parsed.token ?: token).trim().ifBlank { null }
        val destinationOrigin = NavigationPolicy.origin(baseUrl)
        if (typedToken != null && parsed.token == null) {
            if (tokenOrigin != null && tokenOrigin != destinationOrigin) {
                error = resources.getString(R.string.bind_screen_the_server_address_changed_clear_the_current)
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
            error = resources.getString(R.string.bind_screen_invalid_address_could_not_parse_the_entry)
            return
        }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            error = resources.getString(R.string.bind_screen_invalid_address_only_http_s_is_supported)
            return
        }
        when (UrlNormalizer.cleartextPolicy(baseUrl, allowPrivateHttp)) {
            CleartextPolicy.blockedInvalid -> {
                error = resources.getString(R.string.bind_screen_invalid_address_enter_a_complete_http_or)
                return
            }
            CleartextPolicy.blockedNotConfirmed -> {
                error = resources.getString(R.string.bind_screen_first_enable_i_understand_the_risks_and)
                return
            }
            CleartextPolicy.secure, CleartextPolicy.allowedHttp -> Unit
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
                    is VaultException.DecryptFailed -> resources.getString(R.string.bind_screen_could_not_read_the_saved_launch_token)
                    is VaultException.CredentialInAddress -> resources.getString(R.string.bind_screen_the_launch_token_appears_in_the_address)
                    else -> resources.getString(R.string.bind_screen_could_not_save_existing_data_is_unchanged)
                }
                return
            }
            if (decision is CredentialDecision.Replace) {
                // 以仓库规范化后的地址组装，保证 TransientEntries 的 Origin 绑定一致。
                TransientEntries.put(saved.id, TokenUrl.assemble(saved.baseUrl, TokenUrl.CREDENTIAL_PARAM, decision.token))
            }
            if (decision is CredentialDecision.Replace || decision == CredentialDecision.ClearSaved) {
                onCredentialChanged(saved.id)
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
            error = resources.getString(R.string.bind_screen_could_not_save_existing_data_is_unchanged)
        } finally {
            busy = false
        }
    }

    val title = when {
        rebind -> resources.getString(R.string.bind_screen_update_s, editing?.name)
        editing != null -> resources.getString(R.string.bind_screen_edit_connection)
        else -> resources.getString(R.string.add_connection)
    }
    val canCommit = !busy && url.isNotBlank()
    val saveLabel = when {
        busy -> resources.getString(R.string.bind_screen_saving)
        editing != null -> resources.getString(R.string.bind_screen_save_changes)
        else -> resources.getString(R.string.bind_screen_save_and_open)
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
                    SSectionTitle(resources.getString(R.string.bind_screen_connection_details), modifier = Modifier.semantics { heading() })
                    SCard {
                        BindField {
                            STextField(
                                value = url,
                                onValueChange = { inputUrl(it) },
                                label = resources.getString(R.string.bind_screen_dsh_web_address),
                                placeholder = resources.getString(R.string.bind_screen_https_your_server_ui),
                                singleLine = true,
                                enabled = !busy,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                inputModifier = Modifier.testTag("bind_url"),
                            )
                        }
                        if (fragmentCarriedCredential) {
                            SDivider()
                            SCardParagraph(resources.getString(R.string.bind_screen_launch_credentials_in_the_url_fragment_were), danger = true)
                        }
                        if (strippedSensitiveParams.isNotEmpty()) {
                            SDivider()
                            SCardParagraph(resources.getString(R.string.bind_screen_removed_sensitive_parameters_s_they_will_not, strippedSensitiveParams.joinToString()))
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
                                    if (clip.isNullOrBlank()) error = resources.getString(R.string.bind_screen_no_text_to_paste_from_the_clipboard) else inputUrl(clip)
                                },
                            )
                            STextButton(
                                resources.getString(R.string.bind_screen_scan_qr_code),
                                modifier = Modifier.weight(1f).testTag("bind_scan"),
                                enabled = !busy,
                                onClick = {
                                    scanner.launch(ScanOptions().setCaptureActivity(LocalizedCaptureActivity::class.java)
                                        .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        .setPrompt(resources.getString(R.string.scan_prompt))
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
                                label = resources.getString(R.string.bind_screen_launch_token_encrypted),
                                placeholder = resources.getString(R.string.bind_screen_paste_a_launch_token_or_leave_blank),
                                supportingText = when {
                                    tokenCleared -> resources.getString(R.string.bind_screen_the_saved_token_will_be_cleared_when)
                                    hasSavedToken -> resources.getString(R.string.bind_screen_encrypted_on_this_device_leave_blank_to)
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
                                title = resources.getString(R.string.bind_screen_clear_saved_token_when_saving),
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
                                label = resources.getString(R.string.bind_screen_name_optional),
                                placeholder = resources.getString(R.string.bind_screen_leave_blank_to_use_the_hostname),
                                singleLine = true,
                                enabled = !busy,
                                inputModifier = Modifier.testTag("bind_name"),
                            )
                        }
                    }

                    // ------------------------------------------------ 网络连接方式
                    SSectionTitle(resources.getString(R.string.bind_screen_connection_method), modifier = Modifier.semantics { heading() })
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
                            title = resources.getString(R.string.bind_screen_open_this_connection_by_default),
                            subtitle = resources.getString(R.string.bind_screen_open_automatically_on_the_next_cold_start),
                            checked = setDefault,
                            onCheckedChange = { setDefault = it },
                            tag = "bind_default",
                            enabled = !busy && !rebind,
                            showDivider = false,
                        )
                    }

                    // ------------------------------------------------ 安全与显示
                    SSectionTitle(resources.getString(R.string.bind_screen_security_and_display), modifier = Modifier.semantics { heading() })
                    SCard {
                        BindCheckRow(
                            title = resources.getString(R.string.bind_screen_favorite_this_connection),
                            checked = favorite,
                            onCheckedChange = { favorite = it },
                        )
                        BindCheckRow(
                            title = resources.getString(R.string.bind_screen_open_external_links_in_the_system_browser),
                            checked = openExternal,
                            onCheckedChange = { openExternal = it },
                        )
                        BindCheckRow(
                            title = resources.getString(R.string.bind_screen_desktop_website),
                            subtitle = resources.getString(R.string.bind_screen_desktop_user_agent_and_page_scaling_for),
                            checked = desktopSite,
                            onCheckedChange = { desktopSite = it },
                            // 没有明文 HTTP 时这一行就是卡片末行，末行不加线。
                            showDivider = !isHttp,
                        )
                        if (isHttp) {
                            BindCheckRow(
                                title = resources.getString(R.string.bind_screen_i_understand_the_risks_and_allow_plain),
                                checked = allowPrivateHttp,
                                onCheckedChange = { allowPrivateHttp = it },
                                tag = "bind_http_consent",
                            )
                            SCardParagraph(resources.getString(R.string.bind_screen_http_does_not_encrypt_cookies_or_page), danger = true)
                        }
                    }

                    // ------------------------------------------------ 提示与错误
                    if (sameOriginProfile != null) {
                        SNotice(
                            message = resources.getString(R.string.bind_screen_another_connection_uses_the_same_host_and) + if (multiProfile) {
                                resources.getString(R.string.bind_screen_s_uses_the_same_origin_this_device, sameOriginProfile.name)
                            } else {
                                resources.getString(R.string.bind_screen_s_uses_the_same_origin_this_device_65, sameOriginProfile.name)
                            },
                            tone = NoticeTone.Warning,
                            modifier = Modifier.padding(top = SDimen.CardMargin),
                        )
                    }
                    if (addressChanged) {
                        SNotice(
                            message = resources.getString(R.string.bind_screen_address_changed_the_existing_session_may_not),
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
            title = resources.getString(R.string.bind_screen_address_changed),
            body = resources.getString(R.string.bind_screen_the_new_address_has_a_different_origin),
            confirmText = resources.getString(R.string.bind_screen_save_and_sign_in_again),
            dismissText = resources.getString(R.string.bind_screen_cancel),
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
            title = resources.getString(R.string.bind_screen_unsaved_changes),
            body = resources.getString(R.string.bind_screen_save_before_returning_or_discard_these_changes),
            dismissText = resources.getString(R.string.bind_screen_cancel),
            neutralText = resources.getString(R.string.bind_screen_back),
            neutralDanger = true,
            confirmText = resources.getString(R.string.bind_screen_save),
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
            title = resources.getString(R.string.bind_screen_open_the_shared_connection),
            body = resources.getString(R.string.bind_screen_this_form_has_unsaved_changes_opening_the),
            confirmText = resources.getString(R.string.bind_screen_discard_changes_and_open_link),
            dismissText = resources.getString(R.string.bind_screen_keep_editing),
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
    ConnectionMode.direct -> AppStrings.get(R.string.bind_screen_direct)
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
