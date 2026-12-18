package com.bbbond.dshapp.update

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import java.net.URI

/** `releases/latest` 的 302 重定向解析结果；成功时直接给出可复用的 [ReleaseInfo]。 */
sealed interface RedirectResult {
    data class Success(val release: ReleaseInfo) : RedirectResult
    data class Failure(val kind: UpdateFailureKind, val status: Int?, val reason: String) : RedirectResult
}

/**
 * 兜底更新路径：不占 GitHub REST API 配额的 HTML 302。
 *
 * `GET https://github.com/BBBOND/DSH-Connect/releases/latest` 会返回 302，Location 形如
 * `https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14`。这里只信任 GitHub 主机上
 * 本仓库的 tag 页面，并只从 URL 中提取 tag 与发布页地址；不根据 tag 猜测或伪造
 * APK / `.sha256` 资产（assets 为空），因此只能显示新版本并打开发布页手工安装。
 * 真实资产是否存在、是否唯一由 REST API 元数据确认（见 [GitHubReleaseClient]）。
 */
object ReleaseRedirect {
    const val REPO_URL = "https://github.com/BBBOND/DSH-Connect"
    private const val OWNER = "BBBOND"
    private const val REPO = "DSH-Connect"
    private const val REDIRECT_STATUS = 302
    private val tagPattern = Regex("[0-9A-Za-z][0-9A-Za-z._+-]*")

    /** 302 + Location → ReleaseInfo；其余状态/缺失/畸形 Location 都转成可读失败。 */
    fun resolve(status: Int, location: String?): RedirectResult {
        if (status != REDIRECT_STATUS) {
            return RedirectResult.Failure(
                UpdateFailureKind.HTTP_ERROR,
                status,
                AppStrings.get(R.string.release_redirect_release_latest_returned_s_instead_of_s, status, REDIRECT_STATUS),
            )
        }
        return parseLocation(location)
    }

    fun parseLocation(location: String?): RedirectResult {
        val raw = location?.trim().orEmpty()
        if (raw.isEmpty()) {
            return RedirectResult.Failure(UpdateFailureKind.PARSE, REDIRECT_STATUS, AppStrings.get(R.string.release_redirect_missing_location_header))
        }
        val uri = try {
            URI(raw)
        } catch (error: Exception) {
            return RedirectResult.Failure(UpdateFailureKind.PARSE, REDIRECT_STATUS, AppStrings.get(R.string.release_redirect_invalid_location_format))
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) {
            return RedirectResult.Failure(UpdateFailureKind.PARSE, REDIRECT_STATUS, AppStrings.get(R.string.release_redirect_location_does_not_use_https))
        }
        val host = uri.host?.lowercase()
        if (host != "github.com" && host != "www.github.com") {
            return RedirectResult.Failure(UpdateFailureKind.PARSE, REDIRECT_STATUS, AppStrings.get(R.string.release_redirect_location_is_not_on_github))
        }
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
        if (segments.size != 5 ||
            segments[0] != OWNER ||
            segments[1] != REPO ||
            segments[2] != "releases" ||
            segments[3] != "tag"
        ) {
            return RedirectResult.Failure(
                UpdateFailureKind.PARSE,
                REDIRECT_STATUS,
                AppStrings.get(R.string.release_redirect_location_is_not_a_release_tag_page),
            )
        }
        val tag = segments[4]
        if (tag == "." || tag == ".." || !tagPattern.matches(tag)) {
            return RedirectResult.Failure(UpdateFailureKind.PARSE, REDIRECT_STATUS, AppStrings.get(R.string.release_redirect_invalid_tag_in_location))
        }
        return RedirectResult.Success(releaseForTag(tag))
    }

    /**
     * 由 tag 推导发布信息：只给出发布页地址，资产列表保持为空。
     * 不从 tag 伪造 `DSH-Connect-<版本>-android-release.apk` 或 `.sha256`。
     */
    fun releaseForTag(tag: String): ReleaseInfo {
        return ReleaseInfo(
            tagName = tag,
            htmlUrl = "$REPO_URL/releases/tag/$tag",
            assets = emptyList(),
        )
    }
}
