package com.bbbond.dshapp.web

import com.bbbond.dshapp.token.NavigationPolicy

/**
 * 一个连接的可信范围：精确 Origin（scheme + host + 有效端口）加挂载路径前缀。
 *
 * 规则来自设计 §6.4 / §7.4，具体规范化复用 [NavigationPolicy]，避免与 URL 校验出现两套口径：
 * - 不用 `contains(host)` 之类字符串判断，也不把“同域名”当可信；
 * - 挂载路径按目录语义推导（`/ui/` → `/ui`），`/ui` 与 `/ui/` 等价，但 `/uix` 不属于 `/ui`；
 * - 路径先做百分号解码、反斜杠归一与 `.`/`..` 消解，避免绕过路径前缀；
 * - 拒绝带 userInfo（`user:pass@host`）与非法端口的地址。
 *
 * 纯 JVM 对象，便于单元测试；不依赖 Android。
 */
class TrustScope private constructor(
    val origin: String,
    val mountPath: String,
) {
    fun sameOrigin(url: String?): Boolean = url != null && NavigationPolicy.origin(url) == origin

    /** 是否位于挂载路径之下（同源由调用方另行判断）。 */
    fun inMount(url: String?): Boolean {
        if (url == null) return false
        if (mountPath == "/") return sameOrigin(url)
        return NavigationPolicy.isWithinMount(url, "$origin$mountPath")
    }

    /** 严格可信：同源且位于挂载路径内。下载与 Cookie 只对这类 URL 放行。 */
    fun isTrusted(url: String?): Boolean = sameOrigin(url) && inMount(url)

    /** 把相对 Location / href 解析为绝对 URL；无法解析时返回 null。 */
    fun resolve(reference: String?, base: String = mountBase()): String? {
        if (reference.isNullOrBlank()) return null
        return runCatching { java.net.URI(base).resolve(reference).toString() }.getOrNull()
    }

    override fun toString(): String = "$origin${if (mountPath == "/") "/" else mountPath}"

    private fun mountBase(): String = if (mountPath == "/") "$origin/" else "$origin$mountPath/"

    companion object {
        /** 由 Profile 的 baseUrl 推导可信范围；非法 URL 返回 null（调用方须拒绝加载）。 */
        fun from(baseUrl: String?): TrustScope? {
            if (baseUrl.isNullOrBlank()) return null
            val origin = NavigationPolicy.origin(baseUrl) ?: return null
            val mount = NavigationPolicy.mountPath(baseUrl) ?: return null
            return TrustScope(origin, mount)
        }
    }
}

enum class NavAction { LOAD, EXTERNAL, BLOCK }

enum class NavReason { TRUSTED, OUTSIDE_MOUNT, EXTERNAL_ORIGIN, UNSAFE_SCHEME, INVALID }

data class NavDecision(val action: NavAction, val reason: NavReason)

/**
 * 顶层导航策略（设计 §7.4）：
 * - 可信 Origin + 挂载路径 → WebView；
 * - 同源但跳出挂载路径 → 仅用户手势放行，自动跳转阻断；
 * - 外部 Origin → 用户手势且允许外链时交给系统浏览器，自动跳转阻断；
 * - tel/mailto/sms/geo → 仅用户手势交给系统 Intent；
 * - javascript/file/data/intent 等 → 一律拒绝；
 * - 非主框架 http(s) 请求交给 WebView/Chromium 自己处理（不涉及我们的 Cookie 转发）。
 */
object NavigationRules {
    private val externalSchemes = setOf("mailto", "tel", "sms", "geo")

    fun decide(
        rawUrl: String?,
        scope: TrustScope?,
        isMainFrame: Boolean,
        hasGesture: Boolean,
        allowExternal: Boolean,
    ): NavDecision {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return NavDecision(NavAction.BLOCK, NavReason.INVALID)
        val scheme = runCatching { java.net.URI(url).scheme?.lowercase() }.getOrNull()
            ?: return NavDecision(NavAction.BLOCK, NavReason.INVALID)

        if (scheme != "http" && scheme != "https") {
            if (scheme in externalSchemes && isMainFrame && hasGesture) {
                return NavDecision(NavAction.EXTERNAL, NavReason.UNSAFE_SCHEME)
            }
            return NavDecision(NavAction.BLOCK, NavReason.UNSAFE_SCHEME)
        }
        // 子框架不是“离开工作台”的导航；交给 WebView，浏览器的同源策略自己会限制凭据。
        if (!isMainFrame) return NavDecision(NavAction.LOAD, NavReason.TRUSTED)
        if (scope == null) return NavDecision(NavAction.BLOCK, NavReason.INVALID)
        if (scope.isTrusted(url)) return NavDecision(NavAction.LOAD, NavReason.TRUSTED)
        if (scope.sameOrigin(url)) {
            return if (hasGesture) {
                NavDecision(NavAction.LOAD, NavReason.TRUSTED)
            } else {
                NavDecision(NavAction.BLOCK, NavReason.OUTSIDE_MOUNT)
            }
        }
        return if (allowExternal && hasGesture) {
            NavDecision(NavAction.EXTERNAL, NavReason.EXTERNAL_ORIGIN)
        } else {
            NavDecision(NavAction.BLOCK, NavReason.EXTERNAL_ORIGIN)
        }
    }
}