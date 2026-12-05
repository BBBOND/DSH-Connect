package com.bbbond.dshapp.ui

import com.bbbond.dshapp.web.BlobDownload
import com.bbbond.dshapp.web.PendingBlobDownload
import org.junit.Assert.*
import org.junit.Test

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
