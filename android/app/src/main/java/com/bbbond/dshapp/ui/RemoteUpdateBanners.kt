package com.bbbond.dshapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bbbond.dshapp.R
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.token.displayName
import com.bbbond.dshapp.remoteupdate.RemoteUpdateNotice
import com.bbbond.dshapp.remoteupdate.RemoteUpdateRecord
import com.bbbond.dshapp.remoteupdate.RemoteUpdateState
import com.bbbond.dshapp.ui.smartisan.SColor
import com.bbbond.dshapp.ui.smartisan.SShape
import com.bbbond.dshapp.ui.smartisan.SType

/**
 * 首页固定区域的远程更新提示宿主（在滚动列表之外、顶栏/分屏状态条之下）。
 *
 * - 进行中：按连接显示“正在更新 <名称>”、目标版本、阶段（queued/staging/switching 或重连中）
 *   与不确定进度指示；只要 Store 里还有 Updating 就持续显示，菜单关闭/滚动/重组不影响。
 * - 完成/失败：来自 Store 的持久 [RemoteUpdateNotice]，一直显示到用户关闭、开始新一次更新或
 *   该连接状态被清理。完成项带“重新加载工作区”和关闭；失败项带错误摘要、重试和关闭。
 *
 * 放在 ProfileListScreen 的 Column 内而不是覆盖层，因此不会盖住列表按钮、更多菜单或顶部操作。
 */
@Composable
internal fun RemoteUpdateBannerHost(
    profiles: List<ConnectionProfile>,
    records: Map<String, RemoteUpdateRecord>,
    notices: Map<String, RemoteUpdateNotice>,
    onReloadWorkspace: ((String) -> Unit)?,
    onRetryUpdate: (String) -> Unit,
    onDismissNotice: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = profiles.mapNotNull { profile ->
        val state = records[profile.id]?.state
        if (state is RemoteUpdateState.Updating) profile to state else null
    }
    val results = profiles.mapNotNull { profile ->
        notices[profile.id]?.let { notice -> profile to notice }
    }
    if (active.isEmpty() && results.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 2.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        active.forEach { (profile, state) -> RemoteUpdateProgressBanner(profile, state) }
        results.forEach { (profile, notice) ->
            RemoteUpdateResultBanner(
                profile = profile,
                notice = notice,
                currentState = records[profile.id]?.state,
                onReloadWorkspace = onReloadWorkspace,
                onRetryUpdate = onRetryUpdate,
                onDismissNotice = onDismissNotice,
            )
        }
    }
}

@Composable
private fun RemoteUpdateProgressBanner(
    profile: ConnectionProfile,
    state: RemoteUpdateState.Updating,
) {
    val resources = LocalResources.current
    val shape = SShape.Control
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("remote_update_progress_banner_${profile.id}")
            .clip(shape)
            .background(SColor.NoticeBg)
            .border(0.6.dp, SColor.Border.copy(alpha = 0.7f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(18.dp)
                .testTag("remote_update_progress_indicator_${profile.id}"),
            color = SColor.BlueText,
            strokeWidth = 2.dp,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                resources.getString(R.string.remote_update_banner_updating_s, profile.name),
                style = SType.RowTitle.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("remote_update_progress_title_${profile.id}"),
            )
            val target = state.job.target?.takeIf { it.isNotBlank() }
                ?: state.latestVersion?.takeIf { it.isNotBlank() }
            val detail = buildList {
                if (target != null) add(resources.getString(R.string.remote_update_banner_target_s, target))
                add(updateStageLabel(state.job.state))
                if (state.reconnecting) add(resources.getString(R.string.remote_update_stage_reconnecting))
            }.joinToString(" · ")
            Text(
                detail,
                style = SType.Hint.copy(fontSize = 12.sp, color = SColor.TextSubtitle),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("remote_update_progress_detail_${profile.id}"),
            )
        }
    }
}

@Composable
private fun RemoteUpdateResultBanner(
    profile: ConnectionProfile,
    notice: RemoteUpdateNotice,
    currentState: RemoteUpdateState?,
    onReloadWorkspace: ((String) -> Unit)?,
    onRetryUpdate: (String) -> Unit,
    onDismissNotice: (String) -> Unit,
) {
    val resources = LocalResources.current
    val completed = notice as? RemoteUpdateNotice.Completed
    val failed = notice as? RemoteUpdateNotice.Failed
    val shape = SShape.Control
    // 成功与失败用不同底色/图标/标题/强调色明确区分：完成走常规提示底色 + 勾选，失败走暖黄警告底色 + 错误图标。
    val background = if (completed != null) SColor.NoticeBg else SColor.ToastBg
    val borderColor = if (completed != null) SColor.Border.copy(alpha = 0.7f) else SColor.ToastBorder
    val titleColor = if (completed != null) SColor.TextTitle else SColor.ToastText
    val detailColor = if (completed != null) SColor.TextSubtitle else SColor.ToastText.copy(alpha = 0.86f)
    val title = when {
        completed != null && !completed.version.isNullOrBlank() ->
            resources.getString(R.string.remote_update_completed_s, completed.version)
        completed != null -> resources.getString(R.string.remote_update_result_completed_title)
        else -> resources.getString(R.string.remote_update_failed_title)
    }
    val detail = if (completed != null) {
        resources.getString(R.string.remote_update_result_completed_hint)
    } else {
        failed?.message.orEmpty()
    }
    val canRetry = failed != null &&
        (currentState is RemoteUpdateState.Available || currentState is RemoteUpdateState.Failed)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("remote_update_result_banner_${profile.id}")
            .clip(shape)
            .background(background)
            .border(0.6.dp, borderColor, shape)
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(
                if (completed != null) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = if (completed != null) SColor.BlueText else SColor.Danger,
                modifier = Modifier.padding(top = 1.dp).size(20.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = SType.RowTitle.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("remote_update_result_title_${profile.id}"),
                )
                if (detail.isNotBlank()) {
                    Text(
                        detail,
                        style = SType.Hint.copy(fontSize = 12.sp, color = detailColor),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("remote_update_result_detail_${profile.id}"),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (canRetry) {
                BannerAction(
                    text = resources.getString(R.string.remote_update_menu_retry),
                    tag = "remote_update_result_retry_${profile.id}",
                    color = SColor.BlueText,
                ) { onRetryUpdate(profile.id) }
            }
            if (completed != null && onReloadWorkspace != null) {
                BannerAction(
                    text = resources.getString(R.string.remote_update_reload_workspace),
                    tag = "remote_update_result_reload_${profile.id}",
                    color = SColor.BlueText,
                ) { onReloadWorkspace(profile.id) }
            }
            BannerAction(
                text = resources.getString(R.string.remote_update_result_dismiss),
                tag = "remote_update_result_dismiss_${profile.id}",
                color = SColor.TextSubtitle,
            ) { onDismissNotice(profile.id) }
        }
    }
}

@Composable
private fun BannerAction(text: String, tag: String, color: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(SShape.Small)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .testTag(tag)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = SType.Button.copy(fontSize = 12.sp, color = color),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
