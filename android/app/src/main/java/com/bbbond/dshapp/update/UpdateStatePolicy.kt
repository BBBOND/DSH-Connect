package com.bbbond.dshapp.update

/**
 * 待安装记录与 UI 状态的纯决策逻辑，便于 JVM 单测覆盖：
 * - 失败/取消原因在回到前台 reconcile 时保留，不会回写为 ReadyToInstall；
 * - 过期候选、文件损坏、会话悬挂与权限返回都按快照字段决定；
 * - 安装结果转换持久化 phase 与最近失败信息。
 */
data class ReconcilePlan(
    val state: InstallUiState,
    val persistPending: PendingUpdate? = null,
    val clearPending: Boolean = false,
    val deleteApk: Boolean = false,
    val abandonSessionId: Int? = null,
)

data class OutcomeTransition(
    val pending: PendingUpdate,
    val state: InstallUiState,
    val abandonSession: Boolean = false,
)

object InstallStatePolicy {
    private fun failureKind(name: String?): InstallFailureKind =
        runCatching { InstallFailureKind.valueOf(name.orEmpty()) }.getOrDefault(InstallFailureKind.INSTALLER)

    fun planReconcile(
        pending: PendingUpdate,
        installedVersionName: String?,
        installedVersionCode: Long,
        nowMillis: Long,
        fileValid: Boolean,
        preflightFailure: ApkPreflight.Failure? = null,
        preflightFailureKind: InstallFailureKind? = null,
        preflightDetail: String? = null,
        permissionGranted: Boolean = false,
        sessionAlive: Boolean = false,
    ): ReconcilePlan {
        val target = Semver.parse(pending.targetVersion)
        val installed = Semver.parse(installedVersionName)
        val updated = (target != null && installed != null && installed >= target) ||
            installedVersionCode >= pending.expectedVersionCode
        if (updated) {
            return ReconcilePlan(
                state = InstallUiState.Installed(pending.targetVersion),
                clearPending = true,
                deleteApk = true,
            )
        }
        if (nowMillis - pending.createdAt > PendingUpdateStore.CANDIDATE_TTL_MS) {
            return ReconcilePlan(
                state = InstallUiState.Idle,
                clearPending = true,
                deleteApk = true,
            )
        }
        if (!fileValid) {
            return ReconcilePlan(
                state = InstallUiState.Failed(pending.targetVersion, InstallFailureKind.CHECKSUM, retry = RetryKind.DOWNLOAD),
                clearPending = true,
                deleteApk = true,
            )
        }
        if (preflightFailureKind != null || preflightFailure != null) {
            val kind = preflightFailureKind ?: InstallFailureKind.PREFLIGHT
            return ReconcilePlan(
                state = InstallUiState.Failed(pending.targetVersion, kind, preflightDetail, retry = null),
                clearPending = true,
                deleteApk = true,
            )
        }
        return when (pending.phase) {
            PendingUpdatePhase.FAILED -> {
                val kind = failureKind(pending.lastFailureKind)
                val retry = if (pending.retryAllowed && kind != InstallFailureKind.BLOCKED) RetryKind.INSTALL else null
                ReconcilePlan(
                    state = InstallUiState.Failed(pending.targetVersion, kind, pending.lastFailureDetail, retry),
                )
            }
            PendingUpdatePhase.CANCELLED -> ReconcilePlan(
                state = InstallUiState.Cancelled(
                    pending.targetVersion,
                    canRetryInstall = pending.retryAllowed,
                ),
            )
            PendingUpdatePhase.INSTALLING -> {
                val sessionId = pending.installSessionId
                val startedAt = pending.installStartedAt ?: pending.createdAt
                val stale = sessionId != null && sessionAlive &&
                    nowMillis - startedAt > PendingUpdateStore.INSTALL_SESSION_TTL_MS
                when {
                    sessionId != null && sessionAlive && !stale -> ReconcilePlan(
                        state = InstallUiState.Installing(pending.targetVersion),
                    )
                    stale -> {
                        val failed = pending.copy(
                            phase = PendingUpdatePhase.FAILED,
                            installSessionId = null,
                            installStartedAt = null,
                            lastFailureKind = InstallFailureKind.TIMEOUT.name,
                            lastFailureDetail = null,
                            retryAllowed = true,
                        )
                        ReconcilePlan(
                            state = InstallUiState.Failed(
                                pending.targetVersion,
                                InstallFailureKind.TIMEOUT,
                                retry = RetryKind.INSTALL,
                            ),
                            persistPending = failed,
                            abandonSessionId = sessionId,
                        )
                    }
                    else -> {
                        val ready = pending.copy(
                            phase = PendingUpdatePhase.DOWNLOADED,
                            installSessionId = null,
                            installStartedAt = null,
                            lastFailureKind = null,
                            lastFailureDetail = null,
                            retryAllowed = true,
                        )
                        ReconcilePlan(
                            state = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath),
                            persistPending = ready,
                        )
                    }
                }
            }
            PendingUpdatePhase.AWAITING_PERMISSION -> if (permissionGranted) {
                ReconcilePlan(
                    state = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath),
                    persistPending = pending.copy(phase = PendingUpdatePhase.DOWNLOADED),
                )
            } else {
                ReconcilePlan(state = InstallUiState.NeedPermission(pending.targetVersion))
            }
            else -> ReconcilePlan(
                state = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath),
            )
        }
    }

    fun transitionForOutcome(
        pending: PendingUpdate,
        outcome: InstallResultPolicy.Outcome,
        statusMessage: String?,
    ): OutcomeTransition = when (outcome) {
        InstallResultPolicy.Outcome.PendingUserAction -> OutcomeTransition(
            pending = pending,
            state = InstallUiState.Installing(pending.targetVersion),
        )
        InstallResultPolicy.Outcome.Success -> OutcomeTransition(
            pending = pending,
            state = InstallUiState.Installing(pending.targetVersion),
        )
        is InstallResultPolicy.Outcome.Failure -> {
            val detail = statusMessage?.trim()?.take(160)
            if (outcome.cancelled) {
                val updated = pending.copy(
                    phase = PendingUpdatePhase.CANCELLED,
                    installSessionId = null,
                    installStartedAt = null,
                    lastFailureKind = null,
                    lastFailureDetail = detail,
                    retryAllowed = true,
                )
                OutcomeTransition(
                    pending = updated,
                    state = InstallUiState.Cancelled(pending.targetVersion, canRetryInstall = true),
                    abandonSession = true,
                )
            } else {
                val retryAllowed = outcome.kind != InstallFailureKind.BLOCKED
                val updated = pending.copy(
                    phase = PendingUpdatePhase.FAILED,
                    installSessionId = null,
                    installStartedAt = null,
                    lastFailureKind = outcome.kind.name,
                    lastFailureDetail = detail,
                    retryAllowed = retryAllowed,
                )
                OutcomeTransition(
                    pending = updated,
                    state = InstallUiState.Failed(
                        pending.targetVersion,
                        outcome.kind,
                        detail,
                        retry = if (retryAllowed) RetryKind.INSTALL else null,
                    ),
                    abandonSession = true,
                )
            }
        }
    }
}