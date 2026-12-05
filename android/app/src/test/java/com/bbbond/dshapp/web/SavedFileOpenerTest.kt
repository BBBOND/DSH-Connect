package com.bbbond.dshapp.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.io.IOException

class SavedFileOpenerTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun sameNamesHaveIndependentContentsAndPaths() {
        val first = requireNotNull(SavedFileOpener.copyToCache(temporary.root, "report.pdf") { "first".byteInputStream() })
        val second = requireNotNull(SavedFileOpener.copyToCache(temporary.root, "report.pdf") { "second".byteInputStream() })
        assertEquals("report.pdf", first.name)
        assertEquals("report.pdf", second.name)
        assertFalse(first == second)
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test fun failedCopyLeavesNoPartialExport() {
        val copied = SavedFileOpener.copyToCache(temporary.root, "report.pdf") {
            object : InputStream() { override fun read(): Int = throw IOException("broken source") }
        }
        org.junit.Assert.assertNull(copied)
        assertTrue(temporary.root.resolve("downloads").listFiles().orEmpty().isEmpty())
    }

    @Test fun expiredLegacyFilesAndUniqueDirectoriesAreCleaned() {
        val root = temporary.root.resolve("downloads").apply { mkdirs() }
        val legacy = root.resolve("legacy.pdf").apply { writeText("old"); setLastModified(1) }
        val directory = root.resolve("open-old").apply { mkdirs() }
        directory.resolve("old.pdf").writeText("old")
        directory.setLastModified(1)
        SavedFileOpener.copyToCache(temporary.root, "new.pdf") { "new".byteInputStream() }
        assertFalse(legacy.exists())
        assertFalse(directory.exists())
    }

    @Test
    fun apkExtensionWinsOverDeclaredType() {
        assertEquals(
            "application/vnd.android.package-archive",
            SavedFileOpener.resolveMimeType("DSH-Connect.apk", "application/octet-stream"),
        )
        assertEquals(
            "application/vnd.android.package-archive",
            SavedFileOpener.resolveMimeType("APP.APK", null),
        )
    }

    @Test
    fun declaredTypeIsKeptWhenUseful() {
        assertEquals("application/pdf", SavedFileOpener.resolveMimeType("report.bin", "application/pdf"))
        assertEquals("text/plain", SavedFileOpener.resolveMimeType("notes", "text/plain; charset=utf-8"))
    }

    @Test
    fun fallsBackToExtensionWhenDeclarationIsGeneric() {
        assertEquals("application/pdf", SavedFileOpener.resolveMimeType("report.pdf", "application/octet-stream"))
        assertEquals("image/png", SavedFileOpener.resolveMimeType("shot.png", null))
        assertEquals("application/zip", SavedFileOpener.resolveMimeType("bundle.zip", ""))
    }

    @Test
    fun unknownFileFallsBackToOctetStream() {
        assertEquals("application/octet-stream", SavedFileOpener.resolveMimeType("data", null))
        assertEquals("application/octet-stream", SavedFileOpener.resolveMimeType(null, null))
    }

    @Test
    fun fileNameIsSanitized() {
        assertEquals("passwd", SavedFileOpener.sanitizeFileName("../../etc/passwd", "download"))
        assertEquals("b.txt", SavedFileOpener.sanitizeFileName("a\\b.txt", "download"))
        assertEquals("report.txt", SavedFileOpener.sanitizeFileName("report.txt", "download"))
        assertEquals("download", SavedFileOpener.sanitizeFileName("   ", "download"))
    }

    @Test
    fun controlCharactersAndDotPrefixAreStripped() {
        val name = SavedFileOpener.sanitizeFileName(".hidden\u0000.txt", "download")
        assertFalse(name.contains('\u0000'))
        assertFalse(name.startsWith("."))
        assertTrue(name.endsWith(".txt"))
    }

    @Test
    fun longNamesKeepExtension() {
        val long = "a".repeat(200) + ".pdf"
        val safe = SavedFileOpener.sanitizeFileName(long, "download")
        assertTrue(safe.length <= 96)
        assertTrue(safe.endsWith(".pdf"))
    }
}
