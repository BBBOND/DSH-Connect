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
 * 主更新路径：不占 GitHub REST API 配额的 HTML 302。
 *
 * `GET https://github.com/BBBOND/DSH-Connect/releases/latest` 会返回 302，Location 形如
 * `https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14`。这里只信任 GitHub 主机上
 * 本仓库的 tag 页面，并只从 URL 中提取 tag；APK / 校验文件 / 发布页地址都由 tag 推导，
 * 因此不需要额外请求，也不接受 Location 里夹带的其他主机或路径。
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
     * 由 tag 推导发布信息：
     * - 发布页 `.../releases/tag/<tag>`；
     * - APK `.../releases/download/<tag>/DSH-Connect-<version>-android-release.apk`
     *   （<version> 为去掉前导 v 的 tag）；
     * - 校验文件为 APK 地址 + `.sha256`。
     */
    fun releaseForTag(tag: String): ReleaseInfo {
        val version = tag.removePrefix("v").removePrefix("V")
        val apkName = "DSH-Connect-$version-android-release.apk"
        val apkUrl = "$REPO_URL/releases/download/$tag/$apkName"
        return ReleaseInfo(
            tagName = tag,
            htmlUrl = "$REPO_URL/releases/tag/$tag",
            assets = listOf(
                ReleaseAsset(apkName, apkUrl),
                ReleaseAsset("$apkName.sha256", "$apkUrl.sha256"),
            ),
        )
    }
}
