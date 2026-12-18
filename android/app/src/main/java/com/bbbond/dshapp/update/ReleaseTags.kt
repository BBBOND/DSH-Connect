package com.bbbond.dshapp.update

/**
 * 组件化发布 tag 规则：Android 使用 `android-v<版本>`，保留原始 tag 用于发布页与
 * 资产下载 URL；去掉前缀的版本用于比较、显示与资产文件名。旧版历史 tag `v<版本>`
 * 仍可由手工兼容路径解析。
 */
object ReleaseTags {
    const val ANDROID_PREFIX = "android-v"
    const val IOS_PREFIX = "ios-v"

    /** 去掉组件/旧版前缀后的版本文本；拒绝错误组件前缀，保留预发行文本供版本比较判断。 */
    private fun stripped(tagName: String): String? {
        val tag = tagName.trim()
        if (tag.startsWith(IOS_PREFIX)) return null
        val raw = when {
            tag.startsWith(ANDROID_PREFIX) -> tag.removePrefix(ANDROID_PREFIX)
            tag.startsWith("v") || tag.startsWith("V") -> tag.substring(1)
            tag.firstOrNull()?.isDigit() == true -> tag
            else -> return null
        }
        return raw.takeIf { it.isNotEmpty() }
    }

    /** 用于 UpdateCheck 版本比较/显示的版本文本（包含历史预发行判断兼容）。 */
    fun version(tagName: String): String? =
        stripped(tagName)?.let { Semver.parse(it)?.display() }

    /**
     * 稳定版本（拒绝预发行、构建元数据与畸形写法）；[requireAndroidPrefix] 为 true 时
     * 只接受 `android-v` 前缀（Releases API 选择使用）。
     */
    fun stableVersion(tagName: String, requireAndroidPrefix: Boolean = false): String? {
        val tag = tagName.trim()
        if (requireAndroidPrefix && !tag.startsWith(ANDROID_PREFIX)) return null
        val raw = stripped(tag) ?: return null
        if (raw != raw.trim()) return null
        val version = Semver.parse(raw) ?: return null
        if (version.prerelease.isNotEmpty()) return null
        if (raw != version.display()) return null
        return version.display()
    }

    /** 只接受 `android-v` 前缀的稳定 SemVer（拒绝预发行、错误前缀与构建元数据）。 */
    fun androidVersion(tagName: String): String? =
        stableVersion(tagName, requireAndroidPrefix = true)

    /** 旧版 tag：`v0.6.18` 或 `0.6.18`（不含组件前缀），仅接受稳定 SemVer。 */
    fun legacyVersion(tagName: String): String? {
        val tag = tagName.trim()
        if (tag.startsWith(ANDROID_PREFIX) || tag.startsWith(IOS_PREFIX)) return null
        return stableVersion(tag)
    }
}