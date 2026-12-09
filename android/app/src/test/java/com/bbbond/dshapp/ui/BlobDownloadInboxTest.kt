package com.bbbond.dshapp.ui

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Config

import com.bbbond.dshapp.web.BlobDownload
import com.bbbond.dshapp.web.PendingBlobDownload
import org.junit.Assert.*
import org.junit.Test

@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class BlobDownloadInboxTest {
    @Test fun busySaveReportsAnErrorWithoutOverwritingTheFirstFile() {
        val inbox = BlobDownloadInbox()
        val first = PendingBlobDownload("first.txt", "text/plain", "first".toByteArray())
        val second = PendingBlobDownload("second.txt", "text/plain", "second".toByteArray())
        assertTrue(inbox.offer(first))
        assertFalse(inbox.offer(second))
        assertSame(first, inbox.pending.value)
        assertEquals(BlobDownload.BUSY_MESSAGE, inbox.message.value)
        inbox.pending.value = null
        assertTrue(inbox.offer(second))
        assertSame(second, inbox.pending.value)
    }
}
