package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/// UpdateDownloader 的 JVM 单测：使用注入的假 HttpURLConnection 覆盖 302/CDN、
/// 非法跳转、大小上限、超时、取消、摘要错误、临时文件清理与无凭据请求。
class UpdateDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val tag = "v0.6.19"
    private val assetName = "DSH-Connect-0.6.19-android-release.apk"
    private val apkUrl = "https://github.com/BBBOND/DSH-Connect/releases/download/$tag/$assetName"
    private val shaUrl = "$apkUrl.sha256"
    private val apkBody = "verified-apk-bytes".toByteArray()

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeResponse(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        val contentLength: Long? = null,
        val readDelayMs: Long = 0,
        val responseError: IOException? = null,
        val readError: IOException? = null,
        val onRead: (() -> Unit)? = null,
    ) {
        private var readErrorPending = readError
        var reads = 0
        fun nextReadError(): IOException? {
            val error = readErrorPending
            readErrorPending = null
            return error
        }
    }

    private class FakeConnection(
        url: URL,
        private val response: FakeResponse,
    ) : HttpURLConnection(url) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int {
            response.responseError?.let { throw it }
            return response.status
        }

        override fun getHeaderField(name: String?): String? =
            name?.lowercase()?.let { response.headers[it] }

        override fun getContentLengthLong(): Long =
            response.contentLength ?: response.body.size.toLong()

        override fun getInputStream(): InputStream {
            val base = ByteArrayInputStream(response.body)
            return object : InputStream() {
                override fun read(): Int = read(ByteArray(1), 0, 1).let { if (it < 0) -1 else 0 }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    response.reads++
                    response.onRead?.invoke()
                    if (response.readDelayMs > 0) Thread.sleep(response.readDelayMs)
                    response.nextReadError()?.let { throw it }
                    return base.read(b, off, len)
                }
            }
        }
    }

    private data class Harness(
        val connections: MutableList<FakeConnection>,
        val factory: (URL) -> HttpURLConnection,
    )

    private fun harness(responses: Map<String, FakeResponse>): Harness {
        val connections = mutableListOf<FakeConnection>()
        return Harness(connections) { url ->
            val response = responses[url.toString()]
                ?: FakeResponse(404, responseError = null).also { }
            FakeConnection(url, response).also { connections.add(it) }
        }
    }

    private fun checksumFor(bytes: ByteArray = apkBody, name: String = assetName): ByteArray =
        "${digest(bytes)}  $name\n".toByteArray()

    private fun run(
        harness: Harness,
        updatesDir: java.io.File,
        tempDir: java.io.File? = null,
        cancel: AtomicBoolean = AtomicBoolean(false),
        maxApk: Long = AssetDownloadPolicy.MAX_APK_BYTES,
        maxChecksum: Long = AssetDownloadPolicy.MAX_CHECKSUM_BYTES,
        timeoutMs: Long = UpdateDownloader.TOTAL_TIMEOUT_MS,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): DownloadOutcome {
        val scratch = tempDir ?: temp.newFolder()
        return UpdateDownloader.download(
            checksumUrl = shaUrl,
            apkUrl = apkUrl,
            tag = tag,
            assetName = assetName,
            updatesDir = updatesDir,
            tempDir = scratch,
            cancel = cancel,
            onProgress = onProgress,
            connectionFactory = harness.factory,
            maxApkBytes = maxApk,
            maxChecksumBytes = maxChecksum,
            totalTimeoutMs = timeoutMs,
        )
    }

    @Test
    fun followsGithubToWhitelistedCdnAndVerifiesChecksumWithoutCredentials() {
        val cdn = "https://release-assets.githubusercontent.com/github-asset/1?sp=r&sig=secret"
        val h = harness(
            mapOf(
                shaUrl to FakeResponse(302, headers = mapOf("location" to "$cdn-sha")),
                "$cdn-sha" to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(302, headers = mapOf("location" to cdn)),
                cdn to FakeResponse(200, apkBody, contentLength = apkBody.size.toLong()),
            ),
        )
        val updates = temp.newFolder("updates")
        val tempDir = temp.newFolder("tmp")
        val outcome = run(h, updates, tempDir)
        assertTrue(outcome is DownloadOutcome.Success)
        val success = outcome as DownloadOutcome.Success
        assertEquals(digest(apkBody), success.sha256)
        assertEquals(apkBody.toList(), success.apkFile.readBytes().toList())
        assertEquals(assetName, success.apkFile.name)
        assertEquals(updates.canonicalFile, success.apkFile.parentFile?.canonicalFile)
        // 临时目录已清空，私有目录只保留校验后的 APK。
        assertEquals(0, tempDir.listFiles()!!.size)
        assertEquals(listOf(assetName), updates.listFiles()!!.map { it.name })
        // 所有请求都不携带工作区 Cookie/Authorization。
        assertTrue(h.connections.size >= 4)
        for (connection in h.connections) {
            assertNull(connection.getRequestProperty("Cookie"))
            assertNull(connection.getRequestProperty("Authorization"))
            assertEquals("DSH-Connect-Android", connection.getRequestProperty("User-Agent"))
        }
    }

    @Test
    fun rejectsCrossDomainAndProtocolDowngradeRedirects() {
        val updates = temp.newFolder("updates")
        for (location in listOf(
            "https://evil.example/$assetName",
            "http://release-assets.githubusercontent.com/$assetName",
            "https://release-assets.githubusercontent.com:8443/$assetName",
            "https://user@objects.githubusercontent.com/$assetName",
            "https://github.com/other/repo/releases/download/v0.6.19/other.apk",
        )) {
            val tempDir = temp.newFolder()
            val h = harness(
                mapOf(
                    shaUrl to FakeResponse(200, checksumFor()),
                    apkUrl to FakeResponse(302, headers = mapOf("location" to location)),
                ),
            )
            val outcome = run(h, updates, tempDir)
            assertEquals("$location", DownloadOutcome.Failed(InstallFailureKind.REDIRECT), outcome)
            assertEquals(0, tempDir.listFiles()!!.size)
            assertFalse(java.io.File(updates, assetName).exists())
        }
    }

    @Test
    fun enforcesSizeLimitsForContentLengthAndStreaming() {
        val updates = temp.newFolder("updates")
        val h1 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(200, apkBody, contentLength = 11),
            ),
        )
        assertEquals(DownloadOutcome.Failed(InstallFailureKind.TOO_LARGE), run(h1, updates, maxApk = 10))

        val tempDir = temp.newFolder()
        val h2 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(200, apkBody, contentLength = -1),
            ),
        )
        assertEquals(
            DownloadOutcome.Failed(InstallFailureKind.TOO_LARGE),
            run(h2, updates, tempDir = tempDir, maxApk = 10),
        )
        assertEquals(0, tempDir.listFiles()!!.size)
        assertFalse(java.io.File(updates, assetName).exists())

        val h3 = harness(
            mapOf(
                shaUrl to FakeResponse(200, ByteArray(20) { '0'.code.toByte() }),
                apkUrl to FakeResponse(200, apkBody),
            ),
        )
        assertEquals(
            DownloadOutcome.Failed(InstallFailureKind.CHECKSUM),
            run(h3, updates, maxChecksum = 8),
        )
    }

    @Test
    fun timeoutAndCancellationCleanUpTemporaryFiles() {
        val updates = temp.newFolder("updates")
        val temp1 = temp.newFolder()
        val h1 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(200, apkBody, readError = SocketTimeoutException("slow")),
            ),
        )
        assertEquals(
            DownloadOutcome.Failed(InstallFailureKind.TIMEOUT),
            run(h1, updates, tempDir = temp1),
        )
        assertEquals(0, temp1.listFiles()!!.size)
        assertFalse(java.io.File(updates, assetName).exists())

        // 总时限超时（读取慢于预算）。
        val temp2 = temp.newFolder()
        val h2 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(200, ByteArray(128 * 1024), readDelayMs = 15),
            ),
        )
        assertEquals(
            DownloadOutcome.Failed(InstallFailureKind.TIMEOUT),
            run(h2, updates, tempDir = temp2, timeoutMs = 5),
        )
        assertEquals(0, temp2.listFiles()!!.size)

        // 下载过程中取消。
        val temp3 = temp.newFolder()
        val cancel = AtomicBoolean(false)
        val h3 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(200, apkBody, onRead = { cancel.set(true) }),
            ),
        )
        assertEquals(DownloadOutcome.Cancelled, run(h3, updates, tempDir = temp3, cancel = cancel))
        assertEquals(0, temp3.listFiles()!!.size)
        assertFalse(java.io.File(updates, assetName).exists())
    }

    @Test
    fun digestMismatchAndBadChecksumLeaveNoCandidate() {
        val updates = temp.newFolder("updates")
        val temp1 = temp.newFolder()
        val wrong = checksumFor("other-apk".toByteArray())
        val h1 = harness(
            mapOf(
                shaUrl to FakeResponse(200, wrong),
                apkUrl to FakeResponse(200, apkBody),
            ),
        )
        assertEquals(DownloadOutcome.Failed(InstallFailureKind.CHECKSUM), run(h1, updates, tempDir = temp1))
        assertEquals(0, temp1.listFiles()!!.size)
        assertEquals(0, updates.listFiles()!!.size)

        val temp2 = temp.newFolder()
        val h2 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor(name = "other.apk")),
                apkUrl to FakeResponse(200, apkBody),
            ),
        )
        assertEquals(DownloadOutcome.Failed(InstallFailureKind.CHECKSUM), run(h2, updates, tempDir = temp2))
        assertEquals(0, temp2.listFiles()!!.size)
        assertEquals(0, updates.listFiles()!!.size)
    }

    @Test
    fun httpNotFoundAndNetworkErrorsAreClassified() {
        val updates = temp.newFolder("updates")
        val h1 = harness(
            mapOf(
                shaUrl to FakeResponse(200, checksumFor()),
                apkUrl to FakeResponse(404),
            ),
        )
        assertEquals(DownloadOutcome.Failed(InstallFailureKind.HTTP, "404"), run(h1, updates))
        val tempDir = temp.newFolder()
        val h2 = harness(
            mapOf(shaUrl to FakeResponse(200, checksumFor(), responseError = IOException("offline"))),
        )
        assertEquals(DownloadOutcome.Failed(InstallFailureKind.NETWORK), run(h2, updates, tempDir = tempDir))
        assertEquals(0, tempDir.listFiles()!!.size)
        assertEquals(0, updates.listFiles()!!.size)
    }
}