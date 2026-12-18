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
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 应用级更新下载/校验/安装管理器（进程内单例）。
 * 下载任务脱离设置页 Composable，记录渠道、目标版本、候选文件与安装会话身份；
 * 进程重启或回到前台时用实际安装版本与待安装记录对账。
 */
object AppUpdateManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = kotlinx.coroutines.flow.MutableStateFlow<InstallUiState>(InstallUiState.Idle)
    val state: kotlinx.coroutines.flow.StateFlow<InstallUiState> = _state

    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    private val generation = AtomicLong(0)
    private val cancelFlag = AtomicBoolean(false)
    private val installBusy = AtomicBoolean(false)

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            appContext = context.applicationContext
            initialized = true
        }
        onForeground(context)
    }

    private fun context(): Context? = appContext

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
                if (channel == UpdateChannel.Store) InstallFailureKind.UNSUPPORTED_CHANNEL else InstallFailureKind.UNSUPPORTED_CHANNEL,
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
        // 同一版本已下载验证完成时等待用户确认安装，不重复下载。
        if (current is InstallUiState.ReadyToInstall && PendingUpdateStore.load(ctx)?.targetVersion == available.latestVersion) {
            return
        }
        if (current is InstallUiState.ReadyToInstall || current is InstallUiState.NeedPermission) {
            discardPending(ctx)
        }
        val myGeneration = generation.incrementAndGet()
        cancelFlag.set(false)
        _state.value = InstallUiState.Downloading(available.latestVersion, 0L, null)
        scope.launch {
            val dir = PendingUpdateStore.ensureUpdatesDir(ctx)
            if (dir == null) {
                if (generation.get() == myGeneration) {
                    _state.value = InstallUiState.Failed(available.latestVersion, InstallFailureKind.IO, retry = RetryKind.DOWNLOAD)
                }
                return@launch
            }
            PendingUpdateStore.cleanupFiles(ctx, keepFileName = null)
            var lastReported = 0L
            val outcome = UpdateDownloader.download(
                checksumUrl = checksumUrl,
                apkUrl = action.download.url,
                tag = tag,
                assetName = assetName,
                updatesDir = dir,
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
            if (generation.get() != myGeneration) return@launch
            when (outcome) {
                DownloadOutcome.Cancelled -> _state.value = InstallUiState.Cancelled(available.latestVersion)
                is DownloadOutcome.Failed -> {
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
                    _state.value = InstallUiState.Verifying(available.latestVersion)
                    when (val preflight = preflightFile(ctx, outcome.apkFile, available.latestVersion)) {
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
                            if (generation.get() != myGeneration) return@launch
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

    fun cancelDownload() {
        val current = _state.value
        if (current is InstallUiState.Downloading || current is InstallUiState.Verifying) {
            generation.incrementAndGet()
            cancelFlag.set(true)
            _state.value = InstallUiState.Cancelled(current.latestVersion())
            val ctx = context() ?: return
            scope.launch {
                val pending = PendingUpdateStore.load(ctx)
                if (pending == null || pending.phase == PendingUpdatePhase.DOWNLOADED) {
                    PendingUpdateStore.cleanupFiles(ctx, keepFileName = pending?.assetName)
                }
            }
        }
    }

    fun requestPermission(activity: Activity) {
        val ctx = activity.applicationContext
        initialize(ctx)
        val pending = PendingUpdateStore.load(ctx) ?: return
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
        if (!ApkInstaller.canRequestPackageInstalls(ctx)) {
            PendingUpdateStore.save(ctx, pending.copy(phase = PendingUpdatePhase.AWAITING_PERMISSION))
            _state.value = InstallUiState.NeedPermission(pending.targetVersion)
            runCatching { activity.startActivity(ApkInstaller.unknownSourcesIntent(activity)) }
            installBusy.set(false)
            return
        }
        val revisions = generation.incrementAndGet()
        _state.value = InstallUiState.Verifying(pending.targetVersion)
        scope.launch {
            val dir = PendingUpdateStore.updatesDir(ctx)
            val apkFile = File(pending.apkPath)
            val insideDir = runCatching {
                apkFile.canonicalPath.startsWith(dir.canonicalPath + File.separator)
            }.getOrDefault(false)
            if (!insideDir || !apkFile.isFile || !verifyFileDigest(apkFile, pending.sha256)) {
                if (generation.get() == revisions) {
                    discardPending(ctx)
                    _state.value = InstallUiState.Failed(
                        pending.targetVersion,
                        InstallFailureKind.CHECKSUM,
                        retry = RetryKind.DOWNLOAD,
                    )
                }
                installBusy.set(false)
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
                    installBusy.set(false)
                    return@launch
                }
                is PreflightOutcome.Ok -> {
                    val sessionResult = runCatching { ApkInstaller.startSession(ctx, apkFile) }
                    val sessionId = sessionResult.getOrNull()
                    if (sessionId != null) {
                        PendingUpdateStore.save(
                            ctx,
                            pending.copy(
                                phase = PendingUpdatePhase.INSTALLING,
                                installSessionId = sessionId,
                                expectedVersionCode = preflight.versionCode,
                            ),
                        )
                        if (generation.get() == revisions) {
                            _state.value = InstallUiState.Installing(pending.targetVersion)
                        }
                        installBusy.set(false)
                    } else {
                        // 主路径失败时只在确认有系统 APK 安装器可处理时走 FileProvider 兜底。
                        Handler(Looper.getMainLooper()).post {
                            val fallback = ApkInstaller.startFallback(activity, apkFile)
                            if (fallback != null) {
                                PendingUpdateStore.save(
                                    ctx,
                                    pending.copy(
                                        phase = PendingUpdatePhase.HANDED_TO_SYSTEM,
                                        installSessionId = null,
                                        fallbackUri = fallback.uri,
                                        grantedPackages = fallback.packages,
                                        expectedVersionCode = preflight.versionCode,
                                    ),
                                )
                                if (generation.get() == revisions) {
                                    _state.value = InstallUiState.Installing(pending.targetVersion)
                                }
                            } else if (generation.get() == revisions) {
                                _state.value = InstallUiState.Failed(
                                    pending.targetVersion,
                                    InstallFailureKind.INSTALLER,
                                    retry = RetryKind.INSTALL,
                                )
                            }
                            installBusy.set(false)
                        }
                    }
                }
            }
        }
    }

    /** 初次安装交接只在应用处于前台时由 UI 调用；返回前台时重新核验文件与授权。 */
    fun onForeground(context: Context) {
        val ctx = context.applicationContext
        if (!initialized) {
            if (appContext == null) {
                synchronized(this) {
                    if (!initialized) {
                        appContext = ctx
                        initialized = true
                    }
                }
            }
        }
        scope.launch { reconcileNow(ctx) }
    }

    fun retryInstall(activity: Activity) {
        startInstall(activity)
    }

    /** 系统安装结果广播。只接受与待安装记录匹配的 session。 */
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
        val expected = pending.installSessionId ?: return
        if (sessionId != expected && appSessionId != expected) return
        when (val outcome = InstallResultPolicy.outcomeFor(status)) {
            InstallResultPolicy.Outcome.PendingUserAction -> {
                if (confirmIntent != null) {
                    val launch = Intent(confirmIntent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(launch) }
                }
                _state.value = InstallUiState.Installing(pending.targetVersion)
            }
            InstallResultPolicy.Outcome.Success -> {
                // 不在这里声称成功：由下一次实际安装版本核对后再确认。
                _state.value = InstallUiState.Installing(pending.targetVersion)
                Handler(Looper.getMainLooper()).postDelayed({ onForeground(ctx) }, 800)
            }
            is InstallResultPolicy.Outcome.Failure -> {
                PendingUpdateStore.save(
                    ctx,
                    pending.copy(phase = PendingUpdatePhase.DOWNLOADED, installSessionId = null),
                )
                if (outcome.cancelled) {
                    _state.value = InstallUiState.Cancelled(pending.targetVersion)
                } else {
                    _state.value = InstallUiState.Failed(
                        pending.targetVersion,
                        outcome.kind,
                        statusMessage?.trim()?.take(160),
                        retry = if (outcome.kind == InstallFailureKind.BLOCKED) null else RetryKind.INSTALL,
                    )
                }
            }
        }
    }

    private suspend fun reconcileNow(ctx: Context) {
        val current = _state.value
        if (current is InstallUiState.Downloading || current is InstallUiState.Verifying) return
        val pending = PendingUpdateStore.load(ctx)
        if (pending == null) {
            PendingUpdateStore.cleanupFiles(ctx, keepFileName = null)
            if (current is InstallUiState.Installing || current is InstallUiState.ReadyToInstall || current is InstallUiState.NeedPermission) {
                _state.value = InstallUiState.Idle
            }
            return
        }
        if (System.currentTimeMillis() - pending.createdAt > PendingUpdateStore.CANDIDATE_TTL_MS) {
            discardPending(ctx)
            if (_state.value !is InstallUiState.Installed) _state.value = InstallUiState.Idle
            return
        }
        PendingUpdateStore.cleanupFiles(ctx, keepFileName = pending.assetName)
        val installed = ApkPreflight.inspectInstalled(ctx)
        if (installed != null) {
            val target = Semver.parse(pending.targetVersion)
            val installedVersion = Semver.parse(installed.versionName)
            val updated = (target != null && installedVersion != null && installedVersion >= target) ||
                installed.longVersionCode >= pending.expectedVersionCode
            if (updated) {
                discardPending(ctx)
                PendingUpdateStore.cleanupFiles(ctx, keepFileName = null)
                _state.value = InstallUiState.Installed(pending.targetVersion)
                return
            }
        }
        val dir = PendingUpdateStore.updatesDir(ctx)
        val apkFile = File(pending.apkPath)
        val insideDir = runCatching { apkFile.canonicalPath.startsWith(dir.canonicalPath + File.separator) }
            .getOrDefault(false)
        if (!insideDir || !apkFile.isFile || !verifyFileDigest(apkFile, pending.sha256)) {
            discardPending(ctx)
            _state.value = InstallUiState.Failed(pending.targetVersion, InstallFailureKind.CHECKSUM, retry = RetryKind.DOWNLOAD)
            return
        }
        when (val preflight = preflightFile(ctx, apkFile, pending.targetVersion)) {
            is PreflightOutcome.Bad -> {
                discardPending(ctx)
                _state.value = InstallUiState.Failed(pending.targetVersion, preflight.kind, preflight.detail, retry = null)
                return
            }
            is PreflightOutcome.Ok -> Unit
        }
        if (pending.phase == PendingUpdatePhase.INSTALLING && pending.installSessionId != null &&
            ApkInstaller.sessionExists(ctx, pending.installSessionId)
        ) {
            _state.value = InstallUiState.Installing(pending.targetVersion)
            return
        }
        if (pending.phase == PendingUpdatePhase.INSTALLING || pending.phase == PendingUpdatePhase.HANDED_TO_SYSTEM) {
            revokeGrants(ctx, pending)
            PendingUpdateStore.save(
                ctx,
                pending.copy(
                    phase = PendingUpdatePhase.DOWNLOADED,
                    installSessionId = null,
                    fallbackUri = null,
                    grantedPackages = emptyList(),
                ),
            )
            _state.value = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath)
            return
        }
        if (pending.phase == PendingUpdatePhase.AWAITING_PERMISSION) {
            if (ApkInstaller.canRequestPackageInstalls(ctx)) {
                PendingUpdateStore.save(ctx, pending.copy(phase = PendingUpdatePhase.DOWNLOADED))
                _state.value = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath)
            } else {
                _state.value = InstallUiState.NeedPermission(pending.targetVersion)
            }
            return
        }
        _state.value = InstallUiState.ReadyToInstall(pending.targetVersion, pending.apkPath)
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

    private fun revokeGrants(context: Context, pending: PendingUpdate) {
        val uri = pending.fallbackUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (uri != null) {
            runCatching {
                context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun discardPending(context: Context) {
        val pending = PendingUpdateStore.load(context)
        if (pending != null) {
            revokeGrants(context, pending)
            runCatching { File(pending.apkPath).delete() }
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