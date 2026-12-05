package com.bbbond.dshapp

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.web.SavedFileOpener
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedFileCacheInstrumentedTest {
    @Test fun sameDisplayNameGetsDifferentFileProviderUrisWithoutOverwritingOldContents() {
        val context = TestSupport.target
        val first = requireNotNull(SavedFileOpener.copyToCache(context.cacheDir, "report.pdf") { "first".byteInputStream() })
        val second = requireNotNull(SavedFileOpener.copyToCache(context.cacheDir, "report.pdf") { "second".byteInputStream() })
        try {
            val firstUri = FileProvider.getUriForFile(context, "${context.packageName}.files", first)
            val secondUri = FileProvider.getUriForFile(context, "${context.packageName}.files", second)
            assertNotEquals(firstUri, secondUri)
            assertEquals("first", context.contentResolver.openInputStream(firstUri)!!.bufferedReader().use { it.readText() })
            assertEquals("second", context.contentResolver.openInputStream(secondUri)!!.bufferedReader().use { it.readText() })
        } finally {
            first.parentFile?.deleteRecursively()
            second.parentFile?.deleteRecursively()
        }
    }
}
