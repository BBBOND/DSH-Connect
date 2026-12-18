package com.bbbond.dshapp.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** 独立于设置页 Composable 的下载/校验任务结果。 */
sealed interface DownloadOutcome {
    data class Success(val apkFile: File, val sha256: String) : DownloadOutcome
    data class Failed(val kind: InstallFailureKind, val detail: String? = null) : DownloadOutcome
    data object Cancelled : DownloadOutcome
}

/**
 * 受限 APK 下载器：
 * - 只走 HTTPS 与固定仓库资产路径，逐跳校验重定向与白名单 CDN 主机；
 * - 不发送 Cookie、Authorization 或任何工作区凭据；
 * - 限制校验文件与 APK 大小、总时限与跳转次数；写应用私有临时文件，校验 SHA-256
 *   通过后才改名为候选 APK；失败/取消删除临时文件。
 */
object UpdateDownloader {
    internal const val CONNECT_TIMEOUT_MS = 15_000
    internal const val READ_TIMEOUT_MS = 30_000
    internal const val TOTAL_TIMEOUT_MS = 10 * 60 * 1000L
    private const val BUFFER_SIZE = 64 * 1024

    private class DownloadAbort(val kind: InstallFailureKind, val detail: String? = null) : Exception()

    private fun fileFailure(error: java.io.IOException): InstallFailureKind {
        val message = error.message?.lowercase().orEmpty()
        return if (message.contains("enospc") || message.contains("no space")) {
            InstallFailureKind.DISK_FULL
        } else {
            InstallFailureKind.IO
        }
    }

    fun download(
        checksumUrl: String,
        apkUrl: String,
        tag: String,
        assetName: String,
        updatesDir: File,
        tempDir: File,
        cancel: AtomicBoolean,
        onProgress: (downloaded: Long, total: Long?) -> Unit,
        connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
        maxApkBytes: Long = AssetDownloadPolicy.MAX_APK_BYTES,
        maxChecksumBytes: Long = AssetDownloadPolicy.MAX_CHECKSUM_BYTES,
        totalTimeoutMs: Long = TOTAL_TIMEOUT_MS,
    ): DownloadOutcome {
        val started = System.nanoTime()
        fun checkCancelAndDeadline() {
            if (cancel.get()) throw DownloadAbort(InstallFailureKind.CANCELLED)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            if (elapsedMs > totalTimeoutMs) throw DownloadAbort(InstallFailureKind.TIMEOUT)
        }
        var temp: File? = null
        try {
            if (!updatesDir.isDirectory && !updatesDir.mkdirs()) {
                return DownloadOutcome.Failed(InstallFailureKind.IO)
            }
            if (!tempDir.isDirectory && !tempDir.mkdirs()) {
                return DownloadOutcome.Failed(InstallFailureKind.IO)
            }
            if (!AssetDownloadPolicy.validateInitial(checksumUrl, tag, assetName, checksum = true) ||
                !AssetDownloadPolicy.validateInitial(apkUrl, tag, assetName, checksum = false)
            ) {
                return DownloadOutcome.Failed(InstallFailureKind.REDIRECT)
            }
            val expected = fetchChecksum(
                checksumUrl, tag, assetName, connectionFactory, cancel, ::checkCancelAndDeadline, maxChecksumBytes,
            ) ?: return DownloadOutcome.Failed(InstallFailureKind.CHECKSUM)

            val connection = openStream(
                apkUrl, tag, assetName, checksum = false, "application/octet-stream",
                connectionFactory, cancel, ::checkCancelAndDeadline,
            )
            try {
                val contentLength = connection.contentLengthLong.takeIf { it >= 0 }
                if (contentLength != null && contentLength > maxApkBytes) {
                    return DownloadOutcome.Failed(InstallFailureKind.TOO_LARGE)
                }
                val partial = try {
                    File.createTempFile(".part-", "-$assetName", tempDir)
                } catch (error: java.io.IOException) {
                    return DownloadOutcome.Failed(fileFailure(error))
                }
                temp = partial
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastReport = 0L
                onProgress(0L, contentLength)
                val stream = try {
                    FileOutputStream(partial)
                } catch (error: java.io.IOException) {
                    return DownloadOutcome.Failed(fileFailure(error))
                }
                stream.use { output ->
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            checkCancelAndDeadline()
                            val read = try {
                                input.read(buffer)
                            } catch (error: SocketTimeoutException) {
                                throw DownloadAbort(InstallFailureKind.TIMEOUT)
                            }
                            if (read < 0) break
                            if (read == 0) continue
                            downloaded += read
                            if (downloaded > maxApkBytes) {
                                throw DownloadAbort(InstallFailureKind.TOO_LARGE)
                            }
                            try {
                                output.write(buffer, 0, read)
                            } catch (error: java.io.IOException) {
                                val message = error.message?.lowercase().orEmpty()
                                throw DownloadAbort(
                                    if (message.contains("enospc") || message.contains("no space")) {
                                        InstallFailureKind.DISK_FULL
                                    } else {
                                        InstallFailureKind.IO
                                    },
                                )
                            }
                            digest.update(buffer, 0, read)
                            val now = System.nanoTime()
                            if (now - lastReport >= 200_000_000L) {
                                lastReport = now
                                onProgress(downloaded, contentLength)
                            }
                        }
                    }
                    try {
                        output.fd.sync()
                    } catch (error: java.io.IOException) {
                        throw DownloadAbort(fileFailure(error))
                    }
                }
                onProgress(downloaded, contentLength)
                checkCancelAndDeadline()
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (actual != expected) {
                    throw DownloadAbort(InstallFailureKind.CHECKSUM)
                }
                val destination = File(updatesDir, assetName)
                if (destination.exists()) destination.delete()
                if (!partial.renameTo(destination)) {
                    throw DownloadAbort(InstallFailureKind.IO)
                }
                temp = null
                return DownloadOutcome.Success(destination, expected)
            } catch (error: SocketTimeoutException) {
                return DownloadOutcome.Failed(InstallFailureKind.TIMEOUT)
            } catch (error: java.io.IOException) {
                return DownloadOutcome.Failed(InstallFailureKind.NETWORK)
            } finally {
                runCatching { connection.disconnect() }
            }
        } catch (abort: DownloadAbort) {
            return if (abort.kind == InstallFailureKind.CANCELLED) {
                DownloadOutcome.Cancelled
            } else {
                DownloadOutcome.Failed(abort.kind, abort.detail)
            }
        } finally {
            temp?.let { runCatching { it.delete() } }
        }
    }

    private fun fetchChecksum(
        url: String,
        tag: String,
        assetName: String,
        connectionFactory: (URL) -> HttpURLConnection,
        cancel: AtomicBoolean,
        check: () -> Unit,
        maxChecksumBytes: Long,
    ): String? {
        val connection = openStream(
            url, tag, assetName, checksum = true, "text/plain",
            connectionFactory, cancel, check,
        )
        try {
            val contentLength = connection.contentLengthLong.takeIf { it >= 0 }
            if (contentLength != null && contentLength > maxChecksumBytes) return null
            val bytes = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(1024)
                while (true) {
                    check()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (bytes.size().toLong() + read > maxChecksumBytes) return null
                    bytes.write(buffer, 0, read)
                }
            }
            return AssetDownloadPolicy.parseChecksum(bytes.toString(Charsets.UTF_8.name()), assetName)
        } catch (abort: DownloadAbort) {
            throw abort
        } catch (error: SocketTimeoutException) {
            throw DownloadAbort(InstallFailureKind.TIMEOUT)
        } catch (error: java.io.IOException) {
            throw DownloadAbort(InstallFailureKind.NETWORK)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun openStream(
        initialUrl: String,
        tag: String,
        assetName: String,
        checksum: Boolean,
        accept: String,
        connectionFactory: (URL) -> HttpURLConnection,
        cancel: AtomicBoolean,
        check: () -> Unit,
    ): HttpURLConnection {
        var current = initialUrl
        for (hop in 0..AssetDownloadPolicy.MAX_REDIRECTS) {
            check()
            val connection = try {
                connectionFactory(URL(current)).apply {
                    instanceFollowRedirects = false
                    useCaches = false
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("User-Agent", "DSH-Connect-Android")
                    setRequestProperty("Accept", accept)
                }
            } catch (error: Exception) {
                throw DownloadAbort(InstallFailureKind.REDIRECT)
            }
            val status = try {
                connection.responseCode
            } catch (error: SocketTimeoutException) {
                connection.disconnect()
                throw DownloadAbort(InstallFailureKind.TIMEOUT)
            } catch (error: java.io.IOException) {
                connection.disconnect()
                throw DownloadAbort(InstallFailureKind.NETWORK)
            }
            if (status in 301..308) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location == null || hop == AssetDownloadPolicy.MAX_REDIRECTS) {
                    throw DownloadAbort(InstallFailureKind.REDIRECT)
                }
                val next = try {
                    URL(URL(current), location).toString()
                } catch (error: Exception) {
                    throw DownloadAbort(InstallFailureKind.REDIRECT)
                }
                if (!AssetDownloadPolicy.validateRedirect(current, next, tag, assetName, checksum)) {
                    throw DownloadAbort(InstallFailureKind.REDIRECT)
                }
                current = next
                continue
            }
            if (status == 404) {
                connection.disconnect()
                throw DownloadAbort(InstallFailureKind.HTTP, "404")
            }
            if (status != 200) {
                connection.disconnect()
                throw DownloadAbort(InstallFailureKind.HTTP, status.toString())
            }
            return connection
        }
        throw DownloadAbort(InstallFailureKind.REDIRECT)
    }
}