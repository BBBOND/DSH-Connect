package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 安装状态机/并发恢复策略的纯 JVM 测试。
class UpdateStatePolicyTest {
    private fun pending(
        phase: String = PendingUpdatePhase.DOWNLOADED,
        version: String = "0.6.19",
        expectedCode: Long = 26,
        createdAt: Long = 1_000,
        sessionId: Int? = null,
        sessionStartedAt: Long? = null,
        failureKind: String? = null,
        failureDetail: String? = null,
        retryAllowed: Boolean = true,
    ) = PendingUpdate(
        channel = "github",
        targetVersion = version,
        expectedVersionCode = expectedCode,
        assetName = "DSH-Connect-$version-android-release.apk",
        apkPath = "/data/app/update-apk/DSH-Connect-$version-android-release.apk",
        sha256 = "0".repeat(64),
        releaseUrl = "https://github.com/BBBOND/DSH-Connect/releases/tag/v$version",
        phase = phase,
        installSessionId = sessionId,
        installStartedAt = sessionStartedAt,
        lastFailureKind = failureKind,
        lastFailureDetail = failureDetail,
        retryAllowed = retryAllowed,
        createdAt = createdAt,
    )

    private fun plan(
        p: PendingUpdate = pending(),
        installedVersion: String? = "0.6.18",
        installedCode: Long = 25,
        now: Long = 2_000,
        fileValid: Boolean = true,
        preflightFailureKind: InstallFailureKind? = null,
        preflightDetail: String? = null,
        permissionGranted: Boolean = false,
        sessionAlive: Boolean = false,
    ) = InstallStatePolicy.planReconcile(
        pending = p,
        installedVersionName = installedVersion,
        installedVersionCode = installedCode,
        nowMillis = now,
        fileValid = fileValid,
        preflightFailureKind = preflightFailureKind,
        preflightDetail = preflightDetail,
        permissionGranted = permissionGranted,
        sessionAlive = sessionAlive,
    )

    @Test
    fun installedVersionWinsAndClearsCandidate() {
        for (result in listOf(
            plan(installedVersion = "0.6.19", installedCode = 25),
            plan(installedVersion = "0.6.18", installedCode = 26),
            plan(installedVersion = "0.7.0", installedCode = 30),
        )) {
            assertEquals(InstallUiState.Installed("0.6.19"), result.state)
            assertTrue(result.clearPending)
            assertTrue(result.deleteApk)
        }
    }

    @Test
    fun expiredOrInvalidFileClearsPendingWithRetryDownload() {
        val expired = plan(now = 1_000 + PendingUpdateStore.CANDIDATE_TTL_MS + 1)
        assertEquals(InstallUiState.Idle, expired.state)
        assertTrue(expired.clearPending)

        val corrupt = plan(fileValid = false)
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.CHECKSUM, retry = RetryKind.DOWNLOAD),
            corrupt.state,
        )
        assertTrue(corrupt.clearPending)
        assertTrue(corrupt.deleteApk)

        val preflight = plan(
            preflightFailureKind = InstallFailureKind.PREFLIGHT,
            preflightDetail = "wrong package",
        )
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.PREFLIGHT, "wrong package", retry = null),
            preflight.state,
        )
        assertTrue(preflight.clearPending)
    }

    @Test
    fun failedAndCancelledOutcomesSurviveReconcile() {
        val failed = plan(
            pending(
                phase = PendingUpdatePhase.FAILED,
                failureKind = InstallFailureKind.INSTALLER.name,
                failureDetail = "system installer failed",
            )
        )
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.INSTALLER, "system installer failed", retry = RetryKind.INSTALL),
            failed.state,
        )
        assertFalse(failed.clearPending)

        val blocked = plan(
            pending(
                phase = PendingUpdatePhase.FAILED,
                failureKind = InstallFailureKind.BLOCKED.name,
                retryAllowed = false,
            )
        )
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.BLOCKED, null, retry = null),
            blocked.state,
        )

        val cancelled = plan(
            pending(
                phase = PendingUpdatePhase.CANCELLED,
                failureDetail = "user cancelled",
            )
        )
        assertEquals(
            InstallUiState.Cancelled("0.6.19", canRetryInstall = true),
            cancelled.state,
        )
        assertFalse(cancelled.clearPending)
    }

    @Test
    fun permissionFlowAndInstallingSessionStates() {
        val needsPermission = plan(pending(phase = PendingUpdatePhase.AWAITING_PERMISSION), permissionGranted = false)
        assertEquals(InstallUiState.NeedPermission("0.6.19"), needsPermission.state)

        val granted = plan(pending(phase = PendingUpdatePhase.AWAITING_PERMISSION), permissionGranted = true)
        assertEquals(InstallUiState.ReadyToInstall("0.6.19", pending().apkPath), granted.state)
        assertEquals(PendingUpdatePhase.DOWNLOADED, granted.persistPending?.phase)

        val alive = plan(
            pending(phase = PendingUpdatePhase.INSTALLING, sessionId = 7, sessionStartedAt = 1_000),
            now = 2_000,
            sessionAlive = true,
        )
        assertEquals(InstallUiState.Installing("0.6.19"), alive.state)
        assertNull(alive.abandonSessionId)

        val stale = plan(
            pending(phase = PendingUpdatePhase.INSTALLING, sessionId = 7, sessionStartedAt = 1_000),
            now = 1_000 + PendingUpdateStore.INSTALL_SESSION_TTL_MS + 1,
            sessionAlive = true,
        )
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.TIMEOUT, retry = RetryKind.INSTALL),
            stale.state,
        )
        assertEquals(7, stale.abandonSessionId)
        assertEquals(PendingUpdatePhase.FAILED, stale.persistPending?.phase)
        assertNull(stale.persistPending?.installSessionId)

        val gone = plan(
            pending(phase = PendingUpdatePhase.INSTALLING, sessionId = 7, sessionStartedAt = 1_000),
            sessionAlive = false,
        )
        assertEquals(InstallUiState.ReadyToInstall("0.6.19", pending().apkPath), gone.state)
        assertEquals(PendingUpdatePhase.DOWNLOADED, gone.persistPending?.phase)
    }

    @Test
    fun outcomeTransitionsPersistFailureAndCancelReasons() {
        val active = pending(phase = PendingUpdatePhase.INSTALLING, sessionId = 9, sessionStartedAt = 1000)
        val pendingAction = InstallStatePolicy.transitionForOutcome(
            active,
            InstallResultPolicy.Outcome.PendingUserAction,
            null,
        )
        assertEquals(InstallUiState.Installing("0.6.19"), pendingAction.state)

        val success = InstallStatePolicy.transitionForOutcome(active, InstallResultPolicy.Outcome.Success, null)
        assertEquals(InstallUiState.Installing("0.6.19"), success.state)

        val cancelled = InstallStatePolicy.transitionForOutcome(
            active,
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.CANCELLED, cancelled = true),
            "aborted by user",
        )
        assertEquals(InstallUiState.Cancelled("0.6.19", canRetryInstall = true), cancelled.state)
        assertEquals(PendingUpdatePhase.CANCELLED, cancelled.pending.phase)
        assertNull(cancelled.pending.installSessionId)
        assertTrue(cancelled.abandonSession)

        val failed = InstallStatePolicy.transitionForOutcome(
            active,
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.INSTALLER),
            "status 5",
        )
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.INSTALLER, "status 5", retry = RetryKind.INSTALL),
            failed.state,
        )
        assertEquals(PendingUpdatePhase.FAILED, failed.pending.phase)
        assertEquals(InstallFailureKind.INSTALLER.name, failed.pending.lastFailureKind)
        assertEquals("status 5", failed.pending.lastFailureDetail)

        val blocked = InstallStatePolicy.transitionForOutcome(
            active,
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.BLOCKED),
            "policy",
        )
        assertFalse(blocked.pending.retryAllowed)
        assertEquals(
            InstallUiState.Failed("0.6.19", InstallFailureKind.BLOCKED, "policy", retry = null),
            blocked.state,
        )
    }

    @Test
    fun terminalStatesDoNotLockNewVersionDownloads() {
        assertTrue(InstallUiState.Idle.canStartDownloadFor("0.6.19"))
        assertFalse(InstallUiState.Downloading("0.6.19", 0, null).canStartDownloadFor("0.6.20"))
        assertFalse(InstallUiState.Verifying("0.6.19").canStartDownloadFor("0.6.20"))
        assertFalse(InstallUiState.ReadyToInstall("0.6.19", "/x").canStartDownloadFor("0.6.20"))
        assertFalse(InstallUiState.NeedPermission("0.6.19").canStartDownloadFor("0.6.20"))
        assertFalse(InstallUiState.Installing("0.6.19").canStartDownloadFor("0.6.20"))

        assertTrue(InstallUiState.Installed("0.6.19").canStartDownloadFor("0.6.20"))
        assertFalse(InstallUiState.Installed("0.6.19").canStartDownloadFor("0.6.19"))

        val permanent = InstallUiState.Failed("0.6.19", InstallFailureKind.PREFLIGHT, retry = null)
        assertTrue(permanent.canStartDownloadFor("0.6.20"))
        assertFalse(permanent.canStartDownloadFor("0.6.19"))
        val retryable = InstallUiState.Failed("0.6.19", InstallFailureKind.NETWORK, retry = RetryKind.DOWNLOAD)
        assertFalse(retryable.canStartDownloadFor("0.6.19"))

        assertTrue(InstallUiState.Cancelled("0.6.19", canRetryInstall = false).canStartDownloadFor("0.6.19"))
        assertFalse(InstallUiState.Cancelled("0.6.19", canRetryInstall = true).canStartDownloadFor("0.6.20"))
    }

    @Test
    fun installResultSessionAndConfirmationBinding() {
        assertFalse(InstallResultPolicy.matchesSession(null, 5, -1))
        assertFalse(InstallResultPolicy.matchesSession(5, -1, -1))
        assertTrue(InstallResultPolicy.matchesSession(5, 5, -1))
        assertTrue(InstallResultPolicy.matchesSession(5, -1, 5))
        assertTrue(InstallResultPolicy.matchesSession(5, 5, 5))
        assertFalse(InstallResultPolicy.matchesSession(5, 4, 5))
        assertFalse(InstallResultPolicy.matchesSession(5, 5, 4))
        assertFalse(InstallResultPolicy.matchesSession(5, 4, 4))

        assertTrue(InstallResultPolicy.isTrustedConfirmationPackage("com.android.packageinstaller"))
        assertTrue(InstallResultPolicy.isTrustedConfirmationPackage("com.google.android.packageinstaller"))
        assertTrue(InstallResultPolicy.isTrustedConfirmationPackage("com.android.permissioncontroller"))
        assertFalse(InstallResultPolicy.isTrustedConfirmationPackage("com.evil.app"))
        assertFalse(InstallResultPolicy.isTrustedConfirmationPackage(null))
    }
}