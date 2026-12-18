package com.bbbond.dshapp.update

/** 从 GitHub Releases API 分页结果中选择最新的稳定 Android 组件 Release。 */
object AndroidReleaseSelector {
    data class Selected(val version: Semver, val release: ReleaseInfo)

    fun select(releases: List<ApiRelease>): Selected? {
        var best: Selected? = null
        for (item in releases) {
            if (item.draft || item.prerelease) continue
            val rawTag = item.tagName.trim()
            if (!rawTag.startsWith(ReleaseTags.ANDROID_PREFIX)) continue
            val versionName = ReleaseTags.androidVersion(rawTag) ?: continue
            val version = Semver.parse(versionName) ?: continue
            // 错误/不匹配的发布页链接不参与选择。
            if (!ReleaseAssets.isTrustedReleasePage(item.htmlUrl, rawTag)) continue
            val release = ReleaseInfo(
                tagName = rawTag,
                htmlUrl = item.htmlUrl,
                assets = item.assets,
            )
            if (best == null || version > best.version) {
                best = Selected(version, release)
            }
        }
        return best
    }
}