package com.bbbond.dshapp.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 下载边界（设计 §7.3）：只允许与连接精确同源的 http(s) 下载（DSH API/附件可在挂载前缀外）；
/// 原始 blob:/data:/javascript: 拒绝；Blob 内容只能通过同源消息桥保存。
class DownloadPolicyTest {
    private val scope = TrustScope.from("https://dsh.example.com/ui/")!!

    @Test
    fun sameScopeHttps_isSaveable() {
        val spec = DownloadPolicy.plan("https://dsh.example.com/ui/files/a.pdf", "attachment; filename=\"a.pdf\"", "application/pdf", scope)
        assertEquals(DownloadAction.SAVE, spec.action)
        assertEquals(DownloadReason.SAME_SCOPE, spec.reason)
        assertEquals("a.pdf", spec.suggestedName)
        assertEquals("application/pdf", spec.mimeType)
        assertTrue(DownloadPolicy.canSendCookie("https://dsh.example.com/ui/files/a.pdf", scope))
    }

    @Test
    fun crossOriginIsRefused_butSameOriginApiPathIsAllowed() {
        val other = DownloadPolicy.plan("https://evil.example/file", null, null, scope)
        assertEquals(DownloadAction.REFUSE, other.action)
        assertEquals(DownloadReason.OUTSIDE_SCOPE, other.reason)
        assertNull(other.url)
        assertFalse(DownloadPolicy.canSendCookie("https://evil.example/file", scope))

        // DSH 的下载端点可能在 /ui/ 之外，但同源不会把 Cookie 交给第三方。
        val api = DownloadPolicy.plan("https://dsh.example.com/api/files/a", null, "application/pdf", scope)
        assertEquals(DownloadAction.SAVE, api.action)
        assertTrue(DownloadPolicy.canSendCookie("https://dsh.example.com/api/files/a", scope))
    }

    @Test
    fun dangerousSchemes_areNeverSaved() {
        val blob = DownloadPolicy.plan("blob:https://dsh.example.com/uuid", null, null, scope)
        assertEquals(DownloadAction.REFUSE, blob.action)
        assertEquals(DownloadReason.BLOB, blob.reason)
        assertNull(blob.url)

        val data = DownloadPolicy.plan("data:text/html;base64,AAAA", null, null, scope)
        assertEquals(DownloadAction.REFUSE, data.action)
        assertEquals(DownloadReason.DATA_URL, data.reason)

        val js = DownloadPolicy.plan("javascript:alert(1)", null, null, scope)
        assertEquals(DownloadAction.REFUSE, js.action)
        assertEquals(DownloadReason.UNSAFE_SCHEME, js.reason)
    }

    @Test
    fun redirectsAreValidatedEveryHop() {
        assertTrue(
            DownloadPolicy.redirect("https://dsh.example.com/ui/file", "/ui/file2", scope).allowed,
        )
        assertTrue(
            "同源但挂载路径外的附件重定向允许",
            DownloadPolicy.redirect("https://dsh.example.com/ui/file", "/api/attachment", scope).allowed,
        )
        val cross = DownloadPolicy.redirect("https://dsh.example.com/ui/file", "https://evil.example/out", scope)
        assertFalse(cross.allowed)
        assertEquals(DownloadReason.OUTSIDE_SCOPE, cross.reason)
        assertEquals("https://evil.example/out", cross.target)

        val data = DownloadPolicy.redirect("https://dsh.example.com/ui/file", "data:text/plain,x", scope)
        assertFalse(data.allowed)
        assertEquals(DownloadReason.UNSAFE_SCHEME, data.reason)
    }

    @Test
    fun fileNamesAreSanitizedAgainstTraversalAndControls() {
        assertEquals(
            "passwd",
            DownloadPolicy.sanitizeFileName("../../etc/passwd"),
        )
        assertEquals(
            "a.pdf",
            DownloadPolicy.sanitizeFileName("C:\\temp\\a.pdf"),
        )
        assertFalse(DownloadPolicy.suggestFileName("https://e.com/..%2F..%2Fetc%2Fpasswd", null, "text/plain").contains("/"))
        assertFalse(DownloadPolicy.suggestFileName(null, "attachment; filename=\"bad\u0000name.txt\"", "text/plain").contains("\u0000"))
        assertEquals("download.txt", DownloadPolicy.suggestFileName("https://e.com/", null, "text/plain"))
    }

    @Test
    fun mimeIsNormalizedAndUnknownFallsBack() {
        assertEquals("image/png", DownloadPolicy.normalizeMime("IMAGE/PNG; charset=binary"))
        assertEquals("application/octet-stream", DownloadPolicy.normalizeMime("not a mime"))
        assertEquals("application/octet-stream", DownloadPolicy.normalizeMime(null))
    }

    @Test
    fun oversizedExtensionNeverProducesANegativeSubstringIndex() {
        for (length in listOf(30, 119, 130, 500)) {
            val name = requireNotNull(DownloadPolicy.sanitizeFileName("a." + "x".repeat(length)))
            assertEquals("a." + "x".repeat(15), name)
            assertTrue(name.length <= 120)
            assertTrue(name.substringAfterLast('.').length <= 16)
        }
        assertTrue(DownloadPolicy.suggestFileName(null, "attachment; filename=${"a".repeat(140)}", "application/pdf").length <= 120)
    }

    @Test
    fun longNamesKeepOrdinaryExtensionsWithoutBreakingUnicode() {
        for (raw in listOf("a".repeat(200), "报告".repeat(100), "😀".repeat(100))) {
            val name = requireNotNull(DownloadPolicy.sanitizeFileName("$raw.pdf"))
            assertTrue(name.length <= 120)
            assertTrue(name.endsWith(".pdf"))
            assertFalse(name.dropLast(4).last().isHighSurrogate())
        }
        assertEquals("报告.pdf", DownloadPolicy.sanitizeFileName("报告.pdf"))
    }
}
