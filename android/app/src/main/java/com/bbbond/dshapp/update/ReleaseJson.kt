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

sealed interface ReleaseParseResult {
    data class Success(val release: ReleaseInfo) : ReleaseParseResult
    data class Malformed(val reason: String) : ReleaseParseResult
}

/**
 * 兜底路径：解析 GitHub REST API `releases/latest` 响应（主路径是 [ReleaseRedirect] 的 302）。
 * 纯函数、可在 JVM 单测里跑：
 * 容忍未知字段，但对缺失/非法 `tag_name`、`html_url` 给出可读原因；
 * 资源列表里缺名字或缺下载地址的条目会被跳过，不影响整个响应。
 */
object ReleaseJson {
    private const val MAX_PAYLOAD_CHARS = 1_000_000
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(payload: String): ReleaseParseResult {
        if (payload.isBlank()) return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_empty_response))
        if (payload.length > MAX_PAYLOAD_CHARS) return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_response_too_large))
        val root = try {
            json.parseToJsonElement(payload)
        } catch (error: Exception) {
            return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_invalid_json))
        }
        val objectRoot = root as? JsonObject ?: return ReleaseParseResult.Malformed(AppStrings.get(R.string.release_json_the_response_is_not_a_json_object))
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
        val assets = (objectRoot["assets"] as? JsonArray).orEmpty().mapNotNull { element ->
            val asset = element as? JsonObject ?: return@mapNotNull null
            val name = asset.string("name").orEmpty().trim()
            val url = asset.string("browser_download_url").orEmpty().trim()
            if (name.isEmpty() || !isHttpUrl(url)) null else ReleaseAsset(name, url)
        }
        return ReleaseParseResult.Success(ReleaseInfo(tagName, htmlUrl, assets))
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

internal fun isHttpUrl(url: String): Boolean {
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return false
    return url.substringAfter("://", "").isNotBlank()
}
