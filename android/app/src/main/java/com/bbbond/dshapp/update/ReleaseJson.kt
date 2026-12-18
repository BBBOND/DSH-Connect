package com.bbbond.dshapp.update

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** GitHub Release 的最小模型：只保留更新提示与下载需要的字段。 */
data class ReleaseAsset(val name: String, val downloadUrl: String)

data class ReleaseInfo(
    val tagName: String,
    val htmlUrl: String,
    val assets: List<ReleaseAsset> = emptyList(),
)

/** Releases API 列表中的单条 Release 元数据（保留原始 tag 与 draft/prerelease 标志）。 */
data class ApiRelease(
    val tagName: String,
    val htmlUrl: String,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset> = emptyList(),
)

sealed interface ReleaseParseResult {
    data class Success(val release: ReleaseInfo) : ReleaseParseResult
    data class Malformed(val reason: String) : ReleaseParseResult
}

sealed interface ReleasePageParseResult {
    data class Success(val releases: List<ApiRelease>, val rawCount: Int) : ReleasePageParseResult
    data class Malformed(val reason: String) : ReleasePageParseResult
}

/**
 * 解析 GitHub Releases API 元数据：分页数组（[parsePage]，分组件发布主路径）与
 * 历史单对象响应（[parse]，兼容旧 fixture/回退）。纯函数、可在 JVM 单测里跑：
 * 容忍未知字段；资源列表里缺名字或缺下载地址的条目会被跳过，不影响整个响应。
 */
object ReleaseJson {
    private const val MAX_PAYLOAD_CHARS = 1_000_000
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(payload: String): ReleaseParseResult {
        val root = parseJson(payload)
        if (root is ParseRoot.Failure) return ReleaseParseResult.Malformed(root.reason)
        val objectRoot = (root as ParseRoot.Parsed).value as? JsonObject
            ?: return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_the_response_is_not_a_json_object))
        val tagName = objectRoot.string("tag_name").orEmpty().trim()
        val htmlUrl = objectRoot.string("html_url").orEmpty().trim()
        // GitHub 在 404/403 等情况下返回 {"message": ...}，正常情况下 message 不会和 tag 同时出现。
        if (tagName.isEmpty()) {
            objectRoot.string("message")?.takeIf { it.isNotBlank() }?.let {
                return ReleaseParseResult.Malformed(it.trim().take(80))
            }
            return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_missing_version_tag_name))
        }
        if (!isHttpUrl(htmlUrl)) return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_missing_release_page_html_url))
        val assets = parseAssets(objectRoot)
        return ReleaseParseResult.Success(ReleaseInfo(tagName, htmlUrl, assets))
    }

    /**
     * 解析 GitHub Releases API 分页数组。原始数组长度用于分页终止判断；缺少 tag 或
     * html_url 的条目会被跳过，但不会改变 rawCount。
     */
    fun parsePage(payload: String): ReleasePageParseResult {
        val root = parseJson(payload)
        if (root is ParseRoot.Failure) return ReleasePageParseResult.Malformed(root.reason)
        val array = (root as ParseRoot.Parsed).value as? JsonArray
            ?: return ReleasePageParseResult.Malformed(AppStrings.get(R.string.release_json_the_response_is_not_a_json_object))
        val releases = array.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val tagName = item.string("tag_name").orEmpty().trim()
            val htmlUrl = item.string("html_url").orEmpty().trim()
            if (tagName.isEmpty() || !isHttpUrl(htmlUrl)) return@mapNotNull null
            val draft = (item["draft"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val prerelease = (item["prerelease"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            ApiRelease(tagName, htmlUrl, draft, prerelease, parseAssets(item))
        }
        return ReleasePageParseResult.Success(releases, array.size)
    }

    private sealed interface ParseRoot {
        data class Parsed(val value: kotlinx.serialization.json.JsonElement) : ParseRoot
        data class Failure(val reason: String) : ParseRoot
    }

    private fun parseJson(payload: String): ParseRoot {
        if (payload.isBlank()) return ParseRoot.Failure(AppStrings.get(R.string.release_json_empty_response))
        if (payload.length > MAX_PAYLOAD_CHARS) return ParseRoot.Failure(AppStrings.get(R.string.release_json_response_too_large))
        return try {
            ParseRoot.Parsed(json.parseToJsonElement(payload))
        } catch (error: Exception) {
            ParseRoot.Failure(AppStrings.get(R.string.release_json_invalid_json))
        }
    }

    private fun parseAssets(release: JsonObject): List<ReleaseAsset> =
        (release["assets"] as? JsonArray).orEmpty().mapNotNull { element ->
            val asset = element as? JsonObject ?: return@mapNotNull null
            val name = asset.string("name").orEmpty().trim()
            val url = asset.string("browser_download_url").orEmpty().trim()
            if (name.isEmpty() || !isHttpUrl(url)) null else ReleaseAsset(name, url)
        }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

internal fun isHttpUrl(url: String): Boolean {
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return false
    return url.substringAfter("://", "").isNotBlank()
}
