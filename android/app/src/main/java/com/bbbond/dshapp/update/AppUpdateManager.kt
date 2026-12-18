package com.bbbond.dshapp.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 应用级更新下载/校验/安装管理器（进程内单例）。
 * 下载任务脱离设置页 Composable，记录渠道、目标版本、候选文件与安装会话身份；
 * 进程重启或回到前台时用实际安装版本与待安装记录对账。状态变更通过 generation
 * 与串行化 mutex 防止 ON_RESUME reconcile 覆盖正在进行的安装或失败/取消结果。
 */
object AppUpdateManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<InstallUiState>(InstallUiState.Idle)
    val state: StateFlow<InstallUiState> = _state

    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    private val generation = AtomicLong(0)
    @Volatile private var activeCancel: AtomicBoolean? = null
    private val installBusy = AtomicBoolean(false)
    private val reconcileMutex = Mutex()

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            initialized = true
        }
    }

    private sealed interface PreflightOutcome {
        data class Ok(val versionCode: Long) : PreflightOutcome
        data class Bad(val kind: InstallFailureKind, val detail: String?) : PreflightOutcome
    }

    fun startDownload(context: Context?, available: UpdateUiState.Available) {
        val ctx = context?.applicationContext ?: return
        initialize(ctx)
        val channel = UpdateChannels.current
        val action = UpdatePolicy.actionFor(channel, available.download, available.releaseUrl)
        if (action !is UpdateAction.InAppApk) {
            _state.value = InstallUiState.Failed(
                available.latestVersion,
                InstallFailureKind.UNSUPPORTED_CHANNEL,
                retry = null,
            )
            return
        }
        val current = _state.value
        if (current is InstallUiState.Downloading || current is InstallUiState.Verifying || current is InstallUiState.Installing) {
            return
        }
        val tag = AssetDownloadPolicy.tagFromReleaseUrl(available.releaseUrl)
        val assetName = AssetDownloadPolicy.assetNameFromUrl(action.download.url)
        val checksumUrl = action.download.sha256Url
        val expectedName = tag?.let { ReleaseAssets.expectedApkName(it) }
        if (tag == null || assetName == null || checksumUrl == null || expectedName == null || assetName != expectedName ||
            !AssetDownloadPolicy.validateInitial(action.download.url, tag, assetName, checksum = false) ||
            !AssetDownloadPolicy.validateInitial(checksumUrl, tag, assetName, checksum = true)
        ) {
            _state.value = InstallUiState.Failed(available.latestVersion, InstallFailureKind.REDIRECT, retry = null)
            return
        }
        // 同一版本已下载验证完成（或等待授权）时，不重复下载。
        if ((current is InstallUiState.ReadyToInstall || current is InstallUiState.NeedPermission) &&
            PendingUpdateStore.load(ctx)?.targetVersion == available.latestVersion
        ) {
            return
        }
        val myGeneration = generation.incrementAndGet()
        val cancelFlag = AtomicBoolean(false)
        activeCancel = cancelFlag
        _state.value = InstallUiState.Downloading(available.latestVersion, 0L, null)
        scope.launch {
            // 新下载开始时丢弃旧的待安装候选与失败/取消记录（新版本/重试都不会被旧终态阻塞）。
            reconcileMutex.withLock { discardPending(ctx) }
            if (generation.get() != myGeneration) return@launch
            val dir = PendingUpdateStore.ensureUpdatesDir(ctx)
            val tempDir = PendingUpdateStore.ensureTempDir(ctx)
            if (dir == null || tempDir == null) {
                if (generation.get() == myGeneration) {
                    _state.value = InstallUiState.Failed(available.latestVersion, InstallFailureKind.IO, retry = RetryKind.DOWNLOAD)
                }
                return@launch
            }
            var lastReported = 0L
            val outcome = UpdateDownloader.download(
                checksumUrl = checksumUrl,
                apkUrl = action.download.url,
                tag = tag,
                assetName = assetName,
                updatesDir = dir,
                tempDir = tempDir,
                cancel = cancelFlag,
                onProgress = { downloaded, total ->
                    val now = System.nanoTime()
                    if (generation.get() == myGeneration && _state.value is InstallUiState.Downloading &&
                        (now - lastReported >= 200_000_000L || downloaded == total)
                    ) {
                        lastReported = now
                        _state.value = InstallUiState.Downloading(available.latestVersion, downloaded, total)
                    }
                },
            )
            if (generation.get() != myGeneration) {
                if (outcome is DownloadOutcome.Success) {
                    runCatching { outcome.apkFile.delete() }
                }
                return@launch
            }
            when (outcome) {
                DownloadOutcome.Cancelled -> {
                    activeCancel = null
                    _state.value = InstallUiState.Cancelled(available.latestVersion)
                }
                is DownloadOutcome.Failed -> {
                    activeCancel = null
                    _state.value = InstallUiState.Failed(
                        available.latestVersion,
                        outcome.kind,
                        outcome.detail,
                        retry = if (outcome.kind == InstallFailureKind.REDIRECT ||
                            outcome.kind == InstallFailureKind.TOO_LARGE
                        ) null else RetryKind.DOWNLOAD,
                    )
                }
                is DownloadOutcome.Success -> {
                    activeCancel = null
                    _state.value = InstallUiState.Verifying(available.latestVersion)
                    val preflight = preflightFile(ctx, outcome.apkFile, available.latestVersion)
                    if (generation.get() != myGeneration) {
                        runCatching { outcome.apkFile.delete() }
                        return@launch
                    }
                    when (preflight) {
                        is PreflightOutcome.Bad -> {
                            runCatching { outcome.apkFile.delete() }
                            _state.value = InstallUiState.Failed(
                                available.latestVersion,
                                preflight.kind,
                                preflight.detail,
                                retry = null,
                            )
                        }
                        is PreflightOutcome.Ok -> {
                            val pending = PendingUpdate(
                                channel = UpdateChannel.GitHub.name.lowercase(),
                                targetVersion = available.latestVersion,
                                expectedVersionCode = preflight.versionCode,
                                assetName = assetName,
                                apkPath = outcome.apkFile.absolutePath,
                                sha256 = outcome.sha256,
                                releaseUrl = available.releaseUrl,
                                phase = PendingUpdatePhase.DOWNLOADED,
                                createdAt = System.currentTimeMillis(),
                            )
                            reconcileMutex.withLock {
                                if (generation.get() != myGeneration) {
                                    runCatching { outcome.apkFile.delete() }
                                    return@withLock
                                }
                                PendingUpdateStore.save(ctx, pending)
                                _state.value = InstallUiState.ReadyToInstall(
                                    available.latestVersion,
                                    outcome.apkFile.absolutePath,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun cancelDownload() {
        val current = _state.value
        when (current) {
            is InstallUiState.Downloading, is InstallUiState.Verifying -> {
                generation.incrementAndGet()
                activeCancel?.set(true)
                activeCancel = null
                _state.value = InstallUiState.Cancelled(current.latestVersion())
                val ctx = appContext ?: return
                scope.launch {
                    // 下载/校验协程会自行清理临时文件；校验阶段若已改名，移除未登记候选。
                    reconcileMutex.withLock {
                        pendingSnapshot(ctx)?.let { pending ->
                            if (pending.phase == PendingUpdatePhase.INSTALLING ||
                                pending.phase == PendingUpdatePhase.AWAITING_PERMISSION
                            ) return@withLock
                        }
                        PendingUpdateStore.cleanupFiles(ctx, keepFileName = pendingSnapshot(ctx)?.assetName)
                    }
                }
            }
            is InstallUiState.ReadyToInstall -> {
                generation.incrementAndGet()
                _state.value = InstallUiState.Cancelled(current.latestVersion, canRetryInstall = false)
                val ctx = appContext ?: return
                scope.launch { reconcileMutex.withLock { discardPending(ctx) } }
            }
            else -> Unit
        }
    }

    fun requestPermission(activity: Activity) {
        val ctx = activity.applicationContext
        initialize(ctx)
        val pending = PendingUpdateStore.load(ctx) ?: return
        generation.incrementAndGet()
        PendingUpdateStore.save(ctx, pending.copy(phase = PendingUpdatePhase.AWAITING_PERMISSION))
        _state.value = InstallUiState.NeedPermission(pending.targetVersion)
        runCatching { activity.startActivity(ApkInstaller.unknownSourcesIntent(activity)) }
    }

    /** 用户在前台确认安装：先检查授权与已验证文件，再用系统安装器交接。 */
    fun startInstall(activity: Activity) {
        val ctx = activity.applicationContext
        initialize(ctx)
        if (!installBusy.compareAndSet(false, true)) return
        val pending = PendingUpdateStore.load(ctx)
        if (pending == null) {
            installBusy.set(false)
            _state.value = InstallUiState.Failed(null, InstallFailureKind.INSTALLER, retry = null)
            return
        }
        if (UpdateChannels.current != UpdateChannel.GitHub) {
            installBusy.set(false)
            _state.value = InstallUiState.Failed(pending.targetVersion, InstallFailureKind.UNSUPPORTED_CHANNEL, retry = null)
            return
        }
        if (!PendingUpdateStore.isVerifiedCandidatePath(ctx, pending)) {
            discardPending(ctx)
            installBusy.set(false)
            _state.value = InstallUiState.Failed(pending.targetVersion, InstallFailureKind.CHECKSUM, retry = RetryKind.DOWNLOAD)
            return
        }
        if (!ApkInstaller.canRequestPackageInstalls(ctx)) {
            generation.incrementAndGet()
            PendingUpdateStore.save(ctx, pending.copy(phase = PendingUpdatePhase.AWAITING_PERMISSION))
            _state.value = InstallUiState.NeedPermission(pending.targetVersion)
            runCatching { activity.startActivity(ApkInstaller.unknownSourcesIntent(activity)) }
            installBusy.set(false)
            return
        }
        val revisions = generation.incrementAndGet()
        _state.value = InstallUiState.Verifying(pending.targetVersion)
        scope.launch {
            try {
                val apkFile = File(pending.apkPath)
                if (!verifyFileDigest(apkFile, pending.sha256)) {
                    if (generation.get() == revisions) {
                        discardPending(ctx)
                        _state.value = InstallUiState.Failed(
                            pending.targetVersion,
                            InstallFailureKind.CHECKSUM,
                            retry = RetryKind.DOWNLOAD,
                        )
                    }
                    return@launch
                }
                when (val preflight = preflightFile(ctx, apkFile, pending.targetVersion)) {
                    is PreflightOutcome.Bad -> {
                        if (generation.get() == revisions) {
                            discardPending(ctx)
                            _state.value = InstallUiState.Failed(
                                pending.targetVersion,
                                preflight.kind,
                                preflight.detail,
                                retry = null,
                            )
                        }
                        return@launch
                    }
                    is PreflightOutcome.Ok -> {
                        // 清理可能悬挂的旧会话后再创建新会话。
                        pending.installSessionId?.let { old ->
                            if (ApkInstaller.sessionExists(ctx, old)) ApkInstaller.abandonSession(ctx, old)
                        }
                        val now = System.currentTimeMillis()
                        val sessionResult = runCatching { ApkInstaller.startSession(ctx, apkFile) }
                        val sessionId = sessionResult.getOrNull()
                        if (sessionId != null) {
                            if (generation.get() != revisions) {
                                ApkInstaller.abandonSession(ctx, sessionId)
                                return@launch
                            }
                            PendingUpdateStore.save(
                                ctx,
                                pending.copy(
                                    phase = PendingUpdatePhase.INSTALLING,
                                    installSessionId = sessionId,
                                    installStartedAt = now,
                                    expectedVersionCode = preflight.versionCode,
                                    lastFailureKind = null,
                                    lastFailureDetail = null,
                                    retryAllowed = true,
                                ),
                            )
                            _state.value = InstallUiState.Installing(pending.targetVersion)
                        } else if (generation.get() == revisions) {
                            val failed = pending.copy(
                                phase = PendingUpdatePhase.FAILED,
                                installSessionId = null,
                                installStartedAt = null,
                                lastFailureKind = InstallFailureKind.INSTALLER.name,
                                lastFailureDetail = null,
                                retryAllowed = true,
                                expectedVersionCode = preflight.versionCode,
                            )
                            PendingUpdateStore.save(ctx, failed)
                            _state.value = InstallUiState.Failed(
                                pending.targetVersion,
                                InstallFailureKind.INSTALLER,
                                retry = RetryKind.INSTALL,
                            )
                        }
                    }
                }
            } finally {
                installBusy.set(false)
            }
        }
    }

    /** 初次安装交接只在应用处于前台时由 UI 调用；返回前台时重新核验文件与授权。 */
    fun onForeground(context: Context) {
        val ctx = context.applicationContext
        initialize(ctx)
        scope.launch {
            reconcileMutex.withLock { reconcileLocked(ctx) }
        }
    }

    fun retryInstall(activity: Activity) {
        startInstall(activity)
    }

    /** 系统安装结果广播。只接受与待安装记录匹配的 session，并校验确认 Intent 来源包。 */
    fun onInstallResult(
        context: Context,
        status: Int,
        sessionId: Int,
        appSessionId: Int,
        confirmIntent: Intent?,
        statusMessage: String?,
    ) {
        val ctx = context.applicationContext
        initialize(ctx)
        val pending = PendingUpdateStore.load(ctx) ?: return
        if (!InstallResultPolicy.matchesSession(pending.installSessionId, sessionId, appSessionId)) return
        when (val outcome = InstallResultPolicy.outcomeFor(status)) {
            InstallResultPolicy.Outcome.PendingUserAction -> {
                if (confirmIntent == null) {
                    failUntrustedConfirmation(ctx, pending, "missing installer confirmation intent")
                    return
                }
                val resolved = runCatching { confirmIntent.resolveActivity(ctx.packageManager) }.getOrNull()
                val packageName = confirmIntent.component?.packageName
                    ?: resolved?.packageName
                if (!InstallResultPolicy.isTrustedConfirmationPackage(packageName)) {
                    failUntrustedConfirmation(ctx, pending, "untrusted installer confirmation package")
                    return
                }
                generation.incrementAndGet()
                val launch = Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { ctx.startActivity(launch) }.isSuccess) {
                    _state.value = InstallUiState.Installing(pending.targetVersion)
                } else {
                    failUntrustedConfirmation(ctx, pending, "could not open installer confirmation")
                }
            }
            InstallResultPolicy.Outcome.Success -> {
                // 不在这里声称成功：由下一次实际安装版本核对后再确认。
                generation.incrementAndGet()
                _state.value = InstallUiState.Installing(pending.targetVersion)
                Handler(Looper.getMainLooper()).postDelayed({ onForeground(ctx) }, 800)
            }
            is InstallResultPolicy.Outcome.Failure -> {
                generation.incrementAndGet()
                val transition = InstallStatePolicy.transitionForOutcome(pending, outcome, statusMessage)
                PendingUpdateStore.save(ctx, transition.pending)
                pending.installSessionId?.let { ApkInstaller.abandonSession(ctx, it) }
                installBusy.set(false)
                _state.value = transition.state
            }
        }
    }

    private fun failUntrustedConfirmation(ctx: Context, pending: PendingUpdate, detail: String) {
        generation.incrementAndGet()
        val transition = InstallStatePolicy.transitionForOutcome(
            pending,
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.INSTALLER),
            detail,
        )
        PendingUpdateStore.save(ctx, transition.pending)
        pending.installSessionId?.let { ApkInstaller.abandonSession(ctx, it) }
        installBusy.set(false)
        _state.value = transition.state
    }

    private suspend fun reconcileLocked(ctx: Context) {
        val current = _state.value
        if (current is InstallUiState.Downloading || current is InstallUiState.Verifying) return
        val attempt = generation.get()
        val pending = pendingSnapshot(ctx)
        if (pending == null) {
            PendingUpdateStore.cleanupFiles(ctx, keepFileName = null)
            if (current is InstallUiState.Installing ||
                current is InstallUiState.ReadyToInstall ||
                current is InstallUiState.NeedPermission
            ) {
                if (generation.get() == attempt) _state.value = InstallUiState.Idle
            }
            return
        }
        val pathValid = PendingUpdateStore.isVerifiedCandidatePath(ctx, pending)
        val file = File(pending.apkPath)
        val fileValid = pathValid && verifyFileDigest(file, pending.sha256)
        var preflightKind: InstallFailureKind? = null
        var preflightDetail: String? = null
        if (fileValid) {
            when (val preflight = preflightFile(ctx, file, pending.targetVersion)) {
                is PreflightOutcome.Bad -> {
                    preflightKind = preflight.kind
                    preflightDetail = preflight.detail
                }
                is PreflightOutcome.Ok -> Unit
            }
        }
        val installed = ApkPreflight.inspectInstalled(ctx)
        val sessionAlive = pending.phase == PendingUpdatePhase.INSTALLING &&
            pending.installSessionId?.let { ApkInstaller.sessionExists(ctx, it) } == true
        val plan = InstallStatePolicy.planReconcile(
            pending = pending,
            installedVersionName = installed?.versionName,
            installedVersionCode = installed?.longVersionCode ?: 0L,
            nowMillis = System.currentTimeMillis(),
            fileValid = fileValid,
            preflightFailureKind = preflightKind,
            preflightDetail = preflightDetail,
            permissionGranted = ApkInstaller.canRequestPackageInstalls(ctx),
            sessionAlive = sessionAlive,
        )
        if (generation.get() != attempt) return
        plan.abandonSessionId?.let { ApkInstaller.abandonSession(ctx, it) }
        if (plan.clearPending) {
            discardPending(ctx)
        } else {
            plan.persistPending?.let { PendingUpdateStore.save(ctx, it) }
            if (plan.deleteApk && pathValid) runCatching { file.delete() }
        }
        if (generation.get() == attempt) {
            _state.value = plan.state
        }
    }

    fun openStore(context: Context): Boolean {
        val ctx = context.applicationContext
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ctx.packageName}"))
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${ctx.packageName}"))
        if (context !is Activity) {
            market.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(market); true }.getOrElse {
            runCatching { context.startActivity(web); true }.getOrDefault(false)
        }
    }

    private fun preflightFile(context: Context, apkFile: File, expectedVersionName: String): PreflightOutcome {
        val channel = UpdateChannels.current
        if (channel != UpdateChannel.GitHub) {
            return PreflightOutcome.Bad(InstallFailureKind.UNSUPPORTED_CHANNEL, null)
        }
        val installed = ApkPreflight.inspectInstalled(context)
            ?: return PreflightOutcome.Bad(InstallFailureKind.PREFLIGHT, InstallFailures.preflightMessage(ApkPreflight.Failure.INVALID_APK))
        val candidate = ApkPreflight.inspectApk(context, apkFile)
            ?: return PreflightOutcome.Bad(InstallFailureKind.PREFLIGHT, InstallFailures.preflightMessage(ApkPreflight.Failure.INVALID_APK))
        return when (val result = ApkPreflight.evaluate(candidate, installed, Build.VERSION.SDK_INT, expectedVersionName, channel)) {
            ApkPreflight.Result.Compatible -> PreflightOutcome.Ok(candidate.longVersionCode)
            is ApkPreflight.Result.Rejected -> when (result.failure) {
                ApkPreflight.Failure.CROSS_CHANNEL_INSTALL ->
                    PreflightOutcome.Bad(InstallFailureKind.CROSS_CHANNEL, InstallFailures.preflightMessage(result.failure))
                else -> PreflightOutcome.Bad(InstallFailureKind.PREFLIGHT, InstallFailures.preflightMessage(result.failure))
            }
        }
    }

    private fun verifyFileDigest(file: File, expected: String): Boolean = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        actual.equals(expected, ignoreCase = true)
    }.getOrDefault(false)

    private fun pendingSnapshot(context: Context): PendingUpdate? = PendingUpdateStore.load(context)

    private fun discardPending(context: Context) {
        val pending = PendingUpdateStore.load(context)
        if (pending != null) {
            val dir = PendingUpdateStore.updatesDir(context)
            runCatching {
                val file = File(pending.apkPath)
                val dirPath = dir.canonicalPath + File.separator
                if (file.canonicalPath.startsWith(dirPath)) file.delete()
            }
        }
        PendingUpdateStore.clear(context)
        PendingUpdateStore.cleanupFiles(context, keepFileName = null)
    }

    private fun InstallUiState.latestVersion(): String? = when (this) {
        is InstallUiState.Downloading -> latestVersion
        is InstallUiState.Verifying -> latestVersion
        is InstallUiState.ReadyToInstall -> latestVersion
        is InstallUiState.NeedPermission -> latestVersion
        is InstallUiState.Installing -> latestVersion
        is InstallUiState.Installed -> version
        is InstallUiState.Cancelled -> latestVersion
        is InstallUiState.Failed -> latestVersion
        InstallUiState.Idle -> null
    }
}