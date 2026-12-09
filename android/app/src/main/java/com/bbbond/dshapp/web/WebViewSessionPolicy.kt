package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import com.bbbond.dshapp.model.ConnectionProfile
import java.net.URI
import java.security.MessageDigest

enum class IsolationStrategy { MULTI_PROFILE, SHARED }

data class SessionCapability(
    val multiProfileSupported: Boolean,
    val strategy: IsolationStrategy,
    val webViewVersion: String?,
) {
    val label: String
        get() = if (strategy == IsolationStrategy.MULTI_PROFILE) AppStrings.get(R.string.web_view_session_policy_independent_webview_profiles_multi_profile) else AppStrings.get(R.string.web_view_session_policy_shared_webview_storage)
}

data class SessionPlan(
    val profileId: String,
    val strategy: IsolationStrategy,
    val profileName: String?,
)

/**
 * 多连接隔离的策略与文案（设计 §6.4）。
 *
 * 策略 A：WebView 支持 MULTI_PROFILE 时，每个连接固定映射到一个持久 WebView Profile，
 * Cookie / WebStorage / IndexedDB 由 Chromium 在该 Profile 内自行持久化。
 * 策略 B：不支持时退回共享存储，**不做全局清 Cookie 来模拟隔离**，而是明确提示限制。
 *
 * 纯 JVM 逻辑：不访问 Android，便于单测；平台调用在 ui/WebViewSessions.kt。
 */
object WebViewSessionPolicy {
    private const val PROFILE_PREFIX = "dshp_"

    /** Profile 名只由连接 id 派生，稳定且不含 URL / 凭据 / 明文主机名。 */
    fun profileNameFor(profileId: String): String = PROFILE_PREFIX + sha256(profileId).take(24)

    fun capability(multiProfileSupported: Boolean, webViewVersion: String?): SessionCapability =
        SessionCapability(
            multiProfileSupported = multiProfileSupported,
            strategy = if (multiProfileSupported) IsolationStrategy.MULTI_PROFILE else IsolationStrategy.SHARED,
            webViewVersion = webViewVersion,
        )

    fun plan(capability: SessionCapability, profileId: String): SessionPlan =
        SessionPlan(
            profileId = profileId,
            strategy = capability.strategy,
            profileName = if (capability.strategy == IsolationStrategy.MULTI_PROFILE) profileNameFor(profileId) else null,
        )

    /**
     * 同站点（同 scheme + host，忽略端口）的连接数量。
     * Cookie 不按端口隔离，所以 `host:3080` 与 `host:4080` 在共享存储下也会串会话，必须计入提示范围。
     */
    fun sameOriginProfileCount(profiles: List<ConnectionProfile>, profile: ConnectionProfile): Int {
        val site = cookieSiteOf(profile.baseUrl) ?: return 1
        return profiles.count { cookieSiteOf(it.baseUrl) == site }.coerceAtLeast(1)
    }

    /**
     * 仅在“共享存储 + 存在同 Origin 的第二个连接”时返回提示；不同域名之间由浏览器同源策略自然隔离，
     * 不需要吓唬用户。同主机不同端口也计为同 Origin（端口参与 Origin，但 Cookie 不按端口隔离）。
     */
    fun sharedLimitationNotice(profiles: List<ConnectionProfile>, profile: ConnectionProfile): String? {
        val sameOrigin = sameOriginProfileCount(profiles, profile)
        if (sameOrigin < 2) return null
        return AppStrings.get(R.string.web_view_session_policy_this_device_s_webview_does_not_support) +
            AppStrings.get(R.string.web_view_session_policy_use_different_subdomains_for_full_isolation_between)
    }

    /** Cookie 的作用域是 scheme + host（+ path），端口不参与，因此提示按 site 统计。 */
    private fun cookieSiteOf(url: String): String? = runCatching {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase() ?: return null
        "$scheme://$host"
    }.getOrNull()

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
