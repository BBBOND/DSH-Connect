package com.bbbond.dshapp.ui


import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.web.IsolationStrategy
import com.bbbond.dshapp.web.SessionCapability
import com.bbbond.dshapp.web.SessionPlan
import com.bbbond.dshapp.web.WebViewSessionPolicy

/**
 * WebView 会话能力与清理边界。
 *
 * 核心约束（设计 §6.4 / §4.4 / §11.1）：
 * - 支持 MULTI_PROFILE 时，在每个 WebView 创建后、做任何其他操作之前调用 `setProfile`，
 *   让 Cookie / WebStorage / IndexedDB 持久化在该连接独占的 Profile 内；
 * - 不支持时退回共享存储，**不通过全局清 Cookie 模拟切换用户**；同 Origin 多连接的限制由 UI 明示；
 * - 删除单个连接只释放该连接自己的独立 Profile；共享存储下不做按 Origin 清理，避免登出同主机其他连接；
 * - 启动令牌不进入本类，也不写入任何 Profile 元数据。
 */
object WebViewSessions {
    private const val DEFAULT_PROFILE_NAME = "Default"

    /** 仅测试/诊断可置：模拟不支持 MULTI_PROFILE 的设备。 */
    @Volatile
    private var multiProfileOverride: Boolean? = null

    fun capability(context: Context): SessionCapability =
        WebViewSessionPolicy.capability(supportsMultiProfile(context), webViewVersion())

    fun supportsMultiProfile(context: Context): Boolean {
        multiProfileOverride?.let { return it }
        return featureSupported()
    }

    fun profileNameFor(profileId: String): String = WebViewSessionPolicy.profileNameFor(profileId)

    /** 进入承载前的策略选择；Profile 本体由 [applyProfile] 的 setProfile 隐式创建。 */
    fun prepare(context: Context, profile: ConnectionProfile): SessionPlan {
        val plan = WebViewSessionPolicy.plan(capability(context), profile.id)
        if (plan.strategy == IsolationStrategy.MULTI_PROFILE && plan.profileName.isNullOrEmpty()) {
            return plan.copy(strategy = IsolationStrategy.SHARED, profileName = null)
        }
        return plan
    }

    /**
     * 必须在该 WebView 上做任何其他操作（设置 WebSettings、设置 Client、加载内容）之前调用。
     * 返回 false 表示平台拒绝绑定（例如在自有 Profile 上再次设置），调用方按共享存储继续。
     */
    fun applyProfile(webView: WebView, plan: SessionPlan): Boolean {
        val name = plan.profileName ?: return false
        if (!featureSupported()) return false
        return runCatching {
            WebViewCompat.setProfile(webView, name)
            true
        }.getOrDefault(false)
    }

    /** 与该 WebView 实际使用的存储一致的 CookieManager（MULTI_PROFILE 时为该 Profile 的实例）。 */
    fun cookieManager(webView: WebView?): CookieManager {
        if (webView != null) {
            runCatching { WebViewCompat.getProfile(webView)?.cookieManager }
                .getOrNull()
                ?.let { return it }
        }
        return CookieManager.getInstance()
    }

    /**
     * 下载等原生请求使用的 CookieManager。启用 MULTI_PROFILE 但无法取得该连接 Profile 时返回 null：
     * 宁可这次请求不带 Cookie，也不能回落到默认 Profile，把另一个连接的会话发给同主机站点。
     */
    fun cookieManagerOrNull(webView: WebView?): CookieManager? {
        if (webView == null) return if (featureSupported()) null else CookieManager.getInstance()
        runCatching { WebViewCompat.getProfile(webView)?.cookieManager }.getOrNull()?.let { return it }
        return if (featureSupported()) null else CookieManager.getInstance()
    }

    fun flush(webView: WebView?) {
        runCatching { cookieManager(webView).flush() }
    }

    fun isIsolated(plan: SessionPlan): Boolean =
        plan.strategy == IsolationStrategy.MULTI_PROFILE && plan.profileName != null

    /** 删除配置时只释放其独占的 Profile；共享存储下不能按 Origin 清，否则会登出同主机其他连接。 */
    fun deleteProfileData(context: Context, profileId: String, baseUrl: String): Boolean =
        if (supportsMultiProfile(context)) clearProfile(context, profileId, baseUrl) else true

    /**
     * 经用户明确确认后清理“此连接”的登录状态：
     * - 独立 Profile：删除整个 Profile；若仍被本进程持有（`deleteProfile` 抛 IllegalStateException），
     *   退化为清空该 Profile 的 Cookie / 站点存储 / 地理位置；
     * - 共享存储：Cookie 按 host 而非端口隔离，按 Origin 清理会登出同主机的其他连接，
     *   因此**不清理**并返回 false，由 UI 明确告知“无法单独清理”。
     *
     * 全量清理请用 [clearAllWebData]。
     */
    fun clearProfile(context: Context, profileId: String, baseUrl: String): Boolean {
        if (!supportsMultiProfile(context)) return false
        val store = runCatching { ProfileStore.getInstance() }.getOrNull() ?: return false
        val name = profileNameFor(profileId)
        val deleted = runCatching { store.deleteProfile(name) }.getOrDefault(false)
        if (deleted) return true
        val profile = runCatching { store.getProfile(name) }.getOrNull()
        if (profile != null) {
            clearProfileData(profile)
            return true
        }
        // Profile 从未创建过：没有需要清理的数据。
        return true
    }

    /**
     * 设置页的“清除所有网页数据”：显式全局操作。
     * 逐 Profile 清理（删除失败时清空其 Cookie / 站点存储），最后清默认 Profile。
     */
    fun clearAllWebData(context: Context) {
        if (supportsMultiProfile(context)) {
            runCatching {
                val store = ProfileStore.getInstance()
                store.allProfileNames
                    .filter { it != DEFAULT_PROFILE_NAME }
                    .forEach { name ->
                        val deleted = runCatching { store.deleteProfile(name) }.getOrDefault(false)
                        if (!deleted) {
                            runCatching { store.getProfile(name) }.getOrNull()?.let { clearProfileData(it) }
                        }
                    }
            }
        }
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
        WebStorage.getInstance().deleteAllData()
    }

    /** 共享存储且存在同 Origin 的第二个连接时才提示；独立 Profile 下无需提示。 */
    fun limitationNotice(
        profiles: List<ConnectionProfile>,
        profile: ConnectionProfile,
        multiProfileSupported: Boolean = featureSupported(),
    ): String? {
        if (multiProfileSupported) return null
        return WebViewSessionPolicy.sharedLimitationNotice(profiles, profile)
    }

    /**
     * 旧接口：曾用于“切换连接即全局清 Cookie”。该行为会误伤其他连接，已停用。
     * 删除连接请改用 [deleteProfileData]；显式清登录状态用 [clearProfile]。
     */
    @Deprecated("Use clearProfile(context, profileId, baseUrl) to clear an individual connection")
    @Suppress("UNUSED_PARAMETER")
    fun invalidate(context: Context) {
        // 故意保留空实现：调用方迁移完成前不得再触发全局清理。
    }

    // ---- 测试/诊断入口 ----------------------------------------------------

    fun setMultiProfileOverrideForTesting(value: Boolean?) {
        multiProfileOverride = value
    }

    fun resetForTesting() {
        multiProfileOverride = null
    }

    private fun featureSupported(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    private fun webViewVersion(): String? =
        runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()

    private fun clearProfileData(profile: Profile) {
        runCatching {
            val cookies = profile.cookieManager
            cookies.removeAllCookies { cookies.flush() }
            cookies.flush()
        }
        runCatching { profile.webStorage.deleteAllData() }
        runCatching { profile.geolocationPermissions.clearAll() }
    }
}
