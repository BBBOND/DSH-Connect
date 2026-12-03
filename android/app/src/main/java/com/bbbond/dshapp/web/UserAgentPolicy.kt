package com.bbbond.dshapp.web

/**
 * User-Agent 策略（设计 §7.1、§7.3「桌面站点切换」）：
 * - 默认：完全沿用系统 WebView 的 UA，不做任何改写；
 * - 用户显式开启桌面站点时：才从默认 UA 中去掉移动端标记，得到桌面 UA；
 * - 没有“随便填一段 UA”的入口，避免伪造 UA 破坏 DSH 的兼容性判断。
 */
object UserAgentPolicy {
    fun forProfile(defaultUserAgent: String?, desktopRequested: Boolean): String? {
        if (!desktopRequested) return null
        return desktopFrom(defaultUserAgent)
    }

    fun desktopFrom(defaultUserAgent: String?): String? {
        val ua = defaultUserAgent?.trim().orEmpty()
        if (ua.isEmpty()) return null
        return ua
            .replace(" Mobile ", " ")
            .replace("Mobile ", "")
            .replace("; wv", "")
            .replace(" wv)", ")")
            .replace("\\s{2,}".toRegex(), " ")
            .trim()
    }

    /** 桌面模式是否真的改变了 UA（用于诊断展示，不暴露默认 UA 之外的隐私）。 */
    fun isDesktopOverride(defaultUserAgent: String?, applied: String?): Boolean =
        applied != null && applied != defaultUserAgent
}