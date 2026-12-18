package com.bbbond.dshapp.remoteupdate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 已关闭远程更新提醒的本地持久化：重启（新建 helper/进程）后仍能读回已确认的 job key；
 * 只保存不透明 ack key，不保存 token/URL。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteUpdateNoticeAcknowledgementsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun prefs() = context.getSharedPreferences(
        RemoteUpdateNoticeAcknowledgements.PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    @Before
    fun setUp() {
        prefs().edit().clear().commit()
    }

    @After
    fun tearDown() {
        prefs().edit().clear().commit()
    }

    @Test
    fun acknowledgedKeysRoundTripAcrossInstances() {
        val first = RemoteUpdateNoticeAcknowledgements(context)
        assertTrue(first.load().isEmpty())

        val keys = setOf("profile-a:job:job-1", "profile-a:completed:0.3.0-rc.4")
        first.save(keys)
        assertEquals(keys, RemoteUpdateNoticeAcknowledgements(context).load())

        val next = keys + "profile-b:job:job-2"
        RemoteUpdateNoticeAcknowledgements(context).save(next)
        val reopened = RemoteUpdateNoticeAcknowledgements(context)
        assertEquals(next, reopened.load())
        assertFalse(reopened.load().isEmpty())
        assertTrue(
            "持久值只能是 ack key，不能含 URL/token 形态",
            reopened.load().none { it.contains("://") || it.contains("token=") || it.contains("Bearer") },
        )
    }
}
