package com.bbbond.dshapp.update

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/// 失败到文案的映射：403 限流、404 无 release、超时、断网、解析失败都有可读中文原因。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class UpdateFailuresTest {
    @Test
    fun httpStatusClassification() {
        assertEquals(UpdateFailureKind.RATE_LIMITED, UpdateFailures.fromHttpStatus(403))
        assertEquals(UpdateFailureKind.RATE_LIMITED, UpdateFailures.fromHttpStatus(429))
        assertEquals(UpdateFailureKind.NOT_FOUND, UpdateFailures.fromHttpStatus(404))
        assertEquals(UpdateFailureKind.NOT_FOUND, UpdateFailures.fromHttpStatus(410))
        assertEquals(UpdateFailureKind.SERVER, UpdateFailures.fromHttpStatus(500))
        assertEquals(UpdateFailureKind.SERVER, UpdateFailures.fromHttpStatus(503))
        assertEquals(UpdateFailureKind.HTTP_ERROR, UpdateFailures.fromHttpStatus(418))
    }

    @Test
    fun exceptionClassification() {
        assertEquals(UpdateFailureKind.TIMEOUT, UpdateFailures.fromException(SocketTimeoutException("read timed out")))
        assertEquals(UpdateFailureKind.NETWORK, UpdateFailures.fromException(UnknownHostException("api.github.com")))
        assertEquals(UpdateFailureKind.NETWORK, UpdateFailures.fromException(ConnectException("refused")))
        assertEquals(UpdateFailureKind.NETWORK, UpdateFailures.fromException(IOException("broken pipe")))
        assertEquals(UpdateFailureKind.UNKNOWN, UpdateFailures.fromException(IllegalStateException("boom")))
    }

    @Test
    fun messagesExplainRateLimitNotFoundAndTimeout() {
        assertTrue(UpdateFailures.message(UpdateFailureKind.RATE_LIMITED, 403).contains("403"))
        assertTrue(UpdateFailures.message(UpdateFailureKind.RATE_LIMITED, 429).contains("429"))
        assertTrue(UpdateFailures.message(UpdateFailureKind.NOT_FOUND, 404).contains("404"))
        assertTrue(UpdateFailures.message(UpdateFailureKind.TIMEOUT).contains("超时"))
        assertTrue(UpdateFailures.message(UpdateFailureKind.NETWORK).contains("网络"))
        assertTrue(UpdateFailures.message(UpdateFailureKind.SERVER, 503).contains("503"))
    }

    @Test
    fun everyFailureKindHasNonEmptyChineseMessageEndingWithPeriod() {
        UpdateFailureKind.entries.forEach { kind ->
            val message = UpdateFailures.message(kind)
            assertTrue("$kind 缺少文案", message.isNotBlank())
            assertTrue("$kind 文案应以句号结尾: $message", message.endsWith("。"))
            assertFalse("$kind 文案不应残留占位符", message.contains("null"))
        }
    }

    @Test
    fun parseFailureKeepsShortReason() {
        val message = UpdateFailures.message(UpdateFailureKind.PARSE, detail = "缺少版本号 tag_name")
        assertTrue(message.contains("无法解析更新信息"))
        assertTrue(message.contains("缺少版本号 tag_name"))
    }

    @Test
    fun checkResultMapsToUiState() {
        val failed = UpdateCheckResult.Failed(UpdateFailureKind.NOT_FOUND, status = 404).toUiState()
        assertTrue(failed is UpdateUiState.Failed)
        assertTrue((failed as UpdateUiState.Failed).message.contains("404"))

        val upToDate = UpdateCheckResult.UpToDate("0.6.13").toUiState()
        assertEquals(UpdateUiState.UpToDate("0.6.13"), upToDate)
    }

    @Test
    fun statusTextCoversAllStates() {
        assertTrue(updateStatusText(UpdateUiState.Idle).contains("GitHub Release"))
        assertTrue(updateStatusText(UpdateUiState.Checking).contains("正在"))
        assertTrue(updateStatusText(UpdateUiState.UpToDate("0.6.13")).contains("已是最新版本"))

        val direct = UpdateUiState.Available(
            currentVersion = "0.6.13",
            latestVersion = "0.6.14",
            download = DownloadTarget("https://example.com/a.apk", directApk = true, sha256Url = "https://example.com/a.apk.sha256"),
        )
        assertTrue(updateStatusText(direct, UpdateChannel.GitHub).contains("发现新版本 0.6.14"))
        assertTrue(updateStatusText(direct, UpdateChannel.GitHub).contains("当前 0.6.13"))
        assertTrue(updateStatusText(direct, UpdateChannel.GitHub).contains("安装包"))
        assertFalse(updateStatusText(direct, UpdateChannel.GitHub).contains("没有 .sha256"))

        val page = UpdateUiState.Available(
            currentVersion = "0.6.13",
            latestVersion = "0.6.14",
            download = DownloadTarget("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14", directApk = false),
        )
        assertTrue(updateStatusText(page, UpdateChannel.GitHub).contains("GitHub 发布页"))
        assertTrue(updateStatusText(direct, UpdateChannel.Store).contains("应用商店"))
        assertTrue(updateStatusText(direct, UpdateChannel.Unavailable).contains("不支持应用内安装"))

        val failed = UpdateUiState.Failed(UpdateFailureKind.RATE_LIMITED, 403)
        assertTrue(updateStatusText(failed).startsWith("检查失败："))
        assertTrue(updateStatusText(failed).contains("403"))
    }
}
