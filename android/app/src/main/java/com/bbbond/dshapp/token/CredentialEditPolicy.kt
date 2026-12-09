package com.bbbond.dshapp.token

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import com.bbbond.dshapp.model.ConnectionMode

/** 令牌决策：只描述意图，不包含任何明文持久化行为。 */
sealed interface CredentialDecision {
    /** 用户输入/粘贴了新令牌：替换旧凭据。 */
    data class Replace(val token: String) : CredentialDecision

    /** 同源且留空：保留本机已保存令牌，地址变化时由仓库重新加密。 */
    data object KeepSaved : CredentialDecision

    /** 用户显式清除：与连接变更一起保存。 */
    data object ClearSaved : CredentialDecision

    /** 本机没有已保存令牌，也未输入新值。 */
    data object None : CredentialDecision
}

/** 策略结果；错误必须阻止保存，不能静默丢弃或沿用旧令牌。 */
sealed interface CredentialEditResult {
    data class Decided(val decision: CredentialDecision) : CredentialEditResult

    /** 换了 Origin 却没有替换/清除旧令牌。 */
    data object ReplacementRequiredForNewOrigin : CredentialEditResult
}

/**
 * 编辑连接时的令牌决策（对应 iOS `CredentialEditPolicy` 的纯函数版本）。
 *
 * 凭据绑定原服务器：换 Origin（scheme + host + 有效端口）时，留空既不是替换也不是清除，
 * 必须让用户显式选择“输入新令牌”或“清除已保存令牌”，避免旧令牌被带到新服务器、也避免
 * 静默丢掉本机凭据。输入框留空重新输入同一地址则保留；显式清除优先于保留。
 */
object CredentialEditPolicy {
    val ORIGIN_CHANGED_MESSAGE: String get() = AppStrings.get(R.string.credential_edit_policy_the_server_address_changed_clear_the_old)

    /**
     * [tokenEdited] 表示用户动过令牌输入框（含粘贴完整启动 URL）；
     * [explicitlyCleared] 表示用户主动勾选了“清除已保存令牌”。两者独立：删除输入内容不等于清除。
     */
    fun resolve(
        originalBaseUrl: String?,
        hasSavedToken: Boolean,
        destinationBaseUrl: String,
        tokenText: String,
        tokenEdited: Boolean,
        explicitlyCleared: Boolean,
    ): CredentialEditResult {
        val typed = tokenText.trim()
        // 新输入（或粘贴完整启动 URL 解析出的令牌）是显式替换；重新输入也撤销清除意图。
        if (typed.isNotEmpty()) {
            return CredentialEditResult.Decided(CredentialDecision.Replace(typed))
        }
        if (explicitlyCleared) {
            return CredentialEditResult.Decided(CredentialDecision.ClearSaved)
        }
        val sameOrigin = originalBaseUrl != null && NavigationPolicy.sameOrigin(originalBaseUrl, destinationBaseUrl)
        // 留空（即使字段被编辑过）不构成清除/替换信号；换 Origin 时必须拦截。
        if (hasSavedToken && !sameOrigin && (!tokenEdited || typed.isEmpty())) {
            return CredentialEditResult.ReplacementRequiredForNewOrigin
        }
        return CredentialEditResult.Decided(
            if (hasSavedToken) CredentialDecision.KeepSaved else CredentialDecision.None,
        )
    }
}

/**
 * 绑定页草稿快照，与 iOS `BindDraft` 对齐；放在纯 JVM 文件里便于单测。
 * 只比较用户可编辑内容（tokenEdited 等纯 UI 瞬时状态不参与脏判定），清除意图则参与。
 */
data class BindDraft(
    val url: String,
    val token: String,
    val name: String,
    val mode: ConnectionMode = ConnectionMode.direct,
    val favorite: Boolean = false,
    val setDefault: Boolean = false,
    val openExternal: Boolean = true,
    val desktopSite: Boolean = false,
    val allowPrivateHttp: Boolean = false,
    val tokenCleared: Boolean = false,
) {
    fun hasSameContent(other: BindDraft): Boolean =
        url == other.url &&
            token == other.token &&
            name == other.name &&
            mode == other.mode &&
            favorite == other.favorite &&
            setDefault == other.setDefault &&
            openExternal == other.openExternal &&
            desktopSite == other.desktopSite &&
            allowPrivateHttp == other.allowPrivateHttp &&
            tokenCleared == other.tokenCleared
}
