package com.bbbond.dshapp.web

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * DSH Web 的下载是 `URL.createObjectURL(blob)` 加 anchor 点击，Android 的
 * DownloadListener 不会为 `blob:` 触发，因此内容由 JS 桥以 base64 交回。
 * 这里只测纯逻辑：解码、上限、文件名与 MIME 清洗。
 */
class BlobDownloadTest {
    private fun encode(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    @Test
    fun decodesPayloadAndKeepsCleanName() {
        val pending = requireNotNull(BlobDownload.decode(encode("hello"), "报告.md", "text/markdown"))
        assertArrayEquals("hello".toByteArray(), pending.bytes)
        assertEquals("报告.md", pending.fileName)
        assertEquals("text/markdown", pending.mimeType)
    }

    @Test
    fun addsExtensionFromMimeWhenMissing() {
        val pending = requireNotNull(BlobDownload.decode(encode("x"), "session", "application/zip"))
        assertEquals("session.zip", pending.fileName)
    }

    @Test
    fun stripsPathTraversalAndControlCharacters() {
        val pending = requireNotNull(BlobDownload.decode(encode("x"), "../../etc/passwd\n", "text/plain"))
        // 路径段被丢弃、尾部控制字符被清理，再按 MIME 补上扩展名。
        assertEquals("passwd.txt", pending.fileName)
    }

    @Test
    fun rejectsBrokenBase64() {
        assertNull(BlobDownload.decode("not base64 %%%", "a.txt", "text/plain"))
        assertNull(BlobDownload.decode("", "a.txt", "text/plain"))
        assertNull(BlobDownload.decode(null, "a.txt", "text/plain"))
    }

    @Test
    fun rejectsOversizedPayloadBeforeDecoding() {
        // 长度超过 64 MiB 对应的 base64 长度，直接拒绝，避免先解码再发现超限。
        val huge = "A".repeat(BlobDownload.MAX_BYTES / 3 * 4 + 16)
        assertNull(BlobDownload.decode(huge, "big.bin", "application/octet-stream"))
    }

    @Test
    fun fallsBackToGenericNameAndMime() {
        val pending = requireNotNull(BlobDownload.decode(encode("x"), null, null))
        assertEquals("download", pending.fileName)
        assertEquals("application/octet-stream", pending.mimeType)
    }

    @Test
    fun scriptHooksAnchorsAndExposesBridgeName() {
        assertTrue(BlobDownload.SCRIPT.contains("blob|data"))
        assertTrue(BlobDownload.SCRIPT.contains("HTMLAnchorElement.prototype.click"))
        assertTrue(BlobDownload.SCRIPT.contains("window.${BlobDownload.BRIDGE_NAME}"))
        assertTrue(BlobDownload.SCRIPT.contains("saveBase64"))
    }
}