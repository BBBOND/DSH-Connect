package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

enum class DownloadOutcome { SAVED, CANCELLED, REFUSED, FAILED }

/** 落盘目标抽象：生产实现写 SAF 返回的 content://，测试可注入内存/临时文件实现。 */
fun interface DownloadSink {
    fun write(input: InputStream, target: Uri): Long
}

data class DownloadResult(val outcome: DownloadOutcome, val message: String)

/**
 * 认证 http(s) 下载（设计 §7.3）：
 * - 目标由 SAF CreateDocument 选择，应用不申请全盘写入权限；
 * - 请求逐跳检查精确 Origin（同站点任意路径，含 /ui 之外的附件端点），跨源立即中止；Cookie 只发给同源 URL；
 * - 不使用 DownloadManager，避免系统下载器在 3xx 时把 Cookie 带到其他域；
 * - 失败时删除已创建的空文件，避免留下半截内容。
 *
 * 纯 Android 实现，但网络与写入均可注入，便于仪器测试与单测替身。
 */
class DownloadCoordinator(
    private val resolver: ContentResolver,
    private val scope: TrustScope?,
    private val cookieProvider: (String) -> String?,
    private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val sink: DownloadSink = DownloadSink { input, target ->
        val output = resolver.openOutputStream(target, "w") ?: error(AppStrings.get(R.string.web_view_screen_could_not_open_the_destination_file))
        output.use { out -> input.copyTo(out) }
    },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun save(spec: DownloadSpec, target: Uri, userAgent: String?): DownloadResult = withContext(io) {
        if (spec.action != DownloadAction.SAVE) {
            return@withContext DownloadResult(DownloadOutcome.REFUSED, AppStrings.get(R.string.download_coordinator_this_download_cannot_be_saved_inside_the))
        }
        val first = spec.url
            ?: return@withContext DownloadResult(DownloadOutcome.REFUSED, AppStrings.get(R.string.download_coordinator_invalid_download_address))
        try {
            transfer(target, userAgent, first)
        } catch (error: CancellationException) {
            runCatching { resolver.delete(target, null, null) }
            throw error
        }
    }

    private suspend fun transfer(target: Uri, userAgent: String?, first: String): DownloadResult {
        var current = first
        var hops = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            // 每一跳（包括第一跳）在发出请求前重新校验，Cookie 绝不会发往可信范围外。
            if (!DownloadPolicy.canSendCookie(current, scope)) {
                return refuse(target, AppStrings.get(R.string.download_coordinator_blocked_a_download_address_outside_the_trusted))
            }
            val connection = runCatching { connectionFactory(URL(current)) }.getOrNull()
                ?: return fail(target, AppStrings.get(R.string.download_coordinator_invalid_download_address))
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept", "*/*")
                userAgent?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("User-Agent", it) }
                cookieProvider(current)?.takeIf { it.isNotBlank() }?.let { cookie ->
                    connection.setRequestProperty("Cookie", cookie)
                }
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED) {
                    val unsupportedChallenge = HttpAuthentication.hasUnsupportedChallenge(connection.headerFields.entries
                        .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
                        .flatMap { it.value.orEmpty() })
                    return fail(target, if (unsupportedChallenge) HttpAuthentication.UNSUPPORTED_MESSAGE
                        else AppStrings.get(R.string.download_coordinator_download_failed_http_return_to_the_workspace))
                }
                if (code in REDIRECT_CODES) {
                    val check = DownloadPolicy.redirect(current, connection.getHeaderField("Location"), scope)
                    val next = check.target
                    if (!check.allowed || next == null) {
                        return refuse(target, AppStrings.get(R.string.download_coordinator_blocked_a_download_redirected_outside_the_trusted))
                    }
                    hops++
                    if (hops > MAX_REDIRECTS) return fail(target, AppStrings.get(R.string.download_coordinator_too_many_download_redirects))
                    current = next
                    continue
                }
                if (code !in 200..299) {
                    return fail(target, AppStrings.get(R.string.download_coordinator_download_failed_http_s, code))
                }
                connection.inputStream.use { input -> sink.write(input, target) }
                return DownloadResult(DownloadOutcome.SAVED, AppStrings.get(R.string.web_view_screen_saved_to_the_selected_location))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // 只暴露异常类型，不回显 URL / Cookie / 服务器内容。
                return fail(target, AppStrings.get(R.string.download_coordinator_download_failed_s, error.javaClass.simpleName))
            } finally {
                runCatching { connection.disconnect() }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        return DownloadResult(DownloadOutcome.FAILED, AppStrings.get(R.string.download_coordinator_download_incomplete))
    }

    private fun refuse(target: Uri, message: String): DownloadResult {
        runCatching { resolver.delete(target, null, null) }
        return DownloadResult(DownloadOutcome.REFUSED, message)
    }

    private fun fail(target: Uri, message: String): DownloadResult {
        runCatching { resolver.delete(target, null, null) }
        return DownloadResult(DownloadOutcome.FAILED, message)
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
