package com.bbbond.dshapp.update

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/// InstallResultReceiver 的 session 绑定、Intent 来源校验与失败/取消持久化。
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallResultReceiverTest {
    private lateinit var context: Context
    private val sessionId = 42

    private fun pending(phase: String = PendingUpdatePhase.INSTALLING) = PendingUpdate(
        channel = "github",
        targetVersion = "0.6.19",
        expectedVersionCode = 26,
        assetName = "DSH-Connect-0.6.19-android-release.apk",
        apkPath = "/tmp/does-not-matter.apk",
        sha256 = "0".repeat(64),
        releaseUrl = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
        phase = phase,
        installSessionId = sessionId,
        installStartedAt = 1000,
        createdAt = 1000,
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppUpdateManager.initialize(context)
        PendingUpdateStore.clear(context)
        PendingUpdateStore.save(context, pending())
    }

    @After
    fun tearDown() {
        PendingUpdateStore.clear(context)
    }

    private fun broadcast(
        action: String = InstallResultReceiver.ACTION_INSTALL_RESULT,
        status: Int,
        systemSessionId: Int = sessionId,
        appSessionId: Int = sessionId,
        confirm: Intent? = null,
        message: String? = null,
    ) {
        val intent = Intent(action)
            .putExtra(PackageInstaller.EXTRA_STATUS, status)
            .putExtra(PackageInstaller.EXTRA_SESSION_ID, systemSessionId)
            .putExtra(InstallResultReceiver.EXTRA_APP_SESSION_ID, appSessionId)
            .putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message)
        if (confirm != null) intent.putExtra(Intent.EXTRA_INTENT, confirm)
        InstallResultReceiver().onReceive(context, intent)
    }

    @Test
    fun wrongActionOrSessionIsIgnored() {
        broadcast(action = "com.evil.ACTION", status = InstallResultPolicy.STATUS_FAILURE_ABORTED)
        assertEquals(PendingUpdatePhase.INSTALLING, PendingUpdateStore.load(context)!!.phase)

        broadcast(status = InstallResultPolicy.STATUS_FAILURE_ABORTED, systemSessionId = 99, appSessionId = 99)
        assertEquals(PendingUpdatePhase.INSTALLING, PendingUpdateStore.load(context)!!.phase)
    }

    @Test
    fun abortedInstallPersistsCancelledAndKeepsCandidateForRetry() {
        broadcast(
            status = InstallResultPolicy.STATUS_FAILURE_ABORTED,
            message = "aborted by user",
        )
        val saved = PendingUpdateStore.load(context)!!
        assertEquals(PendingUpdatePhase.CANCELLED, saved.phase)
        assertNull(saved.installSessionId)
        assertEquals(true, saved.retryAllowed)
        assertEquals("aborted by user", saved.lastFailureDetail)
    }

    @Test
    fun blockedInstallPersistsFailedWithoutRetry() {
        broadcast(
            status = InstallResultPolicy.STATUS_FAILURE_BLOCKED,
            message = "policy blocked",
        )
        val saved = PendingUpdateStore.load(context)!!
        assertEquals(PendingUpdatePhase.FAILED, saved.phase)
        assertEquals(InstallFailureKind.BLOCKED.name, saved.lastFailureKind)
        assertEquals(false, saved.retryAllowed)
    }

    @Test
    fun untrustedConfirmationIntentIsNotLaunchedAndFailsSafely() {
        val untrusted = Intent(Intent.ACTION_VIEW)
            .setComponent(ComponentName("com.evil.app", "com.evil.app.Confirm"))
        broadcast(
            status = InstallResultPolicy.STATUS_PENDING_USER_ACTION,
            confirm = untrusted,
        )
        val saved = PendingUpdateStore.load(context)!!
        assertEquals(PendingUpdatePhase.FAILED, saved.phase)
        assertEquals(InstallFailureKind.INSTALLER.name, saved.lastFailureKind)
    }

    @Test
    fun successDoesNotClaimCompletionBeforeVersionReconcile() {
        broadcast(status = InstallResultPolicy.STATUS_SUCCESS)
        val saved = PendingUpdateStore.load(context)!!
        assertEquals(PendingUpdatePhase.INSTALLING, saved.phase)
        assertEquals(sessionId, saved.installSessionId)
    }
}