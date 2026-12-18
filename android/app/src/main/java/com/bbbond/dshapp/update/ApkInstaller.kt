package com.bbbond.dshapp.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * 系统安装交接：
 * - 主路径：PackageInstaller.Session 流式提交已验证 APK，结果回调限定到本应用接收器与对应 session；
 * - 权限：canRequestPackageInstalls 按应用判定，引导到 ACTION_MANAGE_UNKNOWN_APP_SOURCES；
 * - 兜底：仅在确认有系统 APK 安装器处理时用独立 FileProvider 的只读 content:// 交给 ACTION_VIEW。
 */
object ApkInstaller {
    const val APK_MIME = "application/vnd.android.package-archive"

    fun canRequestPackageInstalls(context: Context): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    fun unknownSourcesIntent(context: Context): Intent {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        )
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    /** 用 PackageInstaller 创建并提交安装会话，返回 session id。 */
    fun startSession(context: Context, apkFile: File): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(apkFile.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("base.apk", 0L, apkFile.length()).use { output ->
                        input.copyTo(output, 64 * 1024)
                        session.fsync(output)
                    }
                }
                val resultIntent = Intent(context, InstallResultReceiver::class.java).apply {
                    action = InstallResultReceiver.ACTION_INSTALL_RESULT
                    putExtra(InstallResultReceiver.EXTRA_APP_SESSION_ID, sessionId)
                }
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    flags = flags or PendingIntent.FLAG_MUTABLE
                }
                val pending = PendingIntent.getBroadcast(context, sessionId, resultIntent, flags)
                session.commit(pending.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw error
        }
        return sessionId
    }

    fun sessionExists(context: Context, sessionId: Int): Boolean =
        runCatching { context.packageManager.packageInstaller.getSessionInfo(sessionId) != null }
            .getOrDefault(false)

    data class FallbackHandoff(val uri: String, val packages: List<String>)

    /**
     * 兜底路径：独立 FileProvider（${applicationId}.updates）只暴露 update-apk/ 下的单个
     * 已验证 APK；确认系统有 APK 安装器可处理时才打开，并记录授权以便之后回收。
     */
    fun startFallback(activity: Activity, apkFile: File): FallbackHandoff? {
        val uri = runCatching {
            FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apkFile)
        }.getOrNull() ?: return null
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val handlers = runCatching {
            activity.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList())
        val packages = handlers.mapNotNull { it.activityInfo }
            .filter {
                it.packageName != activity.packageName &&
                    !it.name.contains("ResolverActivity", ignoreCase = true)
            }
            .map { it.packageName }
            .distinct()
        if (packages.isEmpty()) return null
        for (pkg in packages) {
            runCatching { activity.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val started = runCatching { activity.startActivity(intent) }.isSuccess
        if (!started) {
            packages.forEach { pkg ->
                runCatching { activity.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
            return null
        }
        return FallbackHandoff(uri.toString(), packages)
    }
}

/** 只接收本应用显式 PendingIntent 发来的安装结果；校验 session 身份后交给管理器对账。 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val appSessionId = intent.getIntExtra(EXTRA_APP_SESSION_ID, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        AppUpdateManager.onInstallResult(
            context.applicationContext,
            status,
            sessionId,
            appSessionId,
            confirm,
            message,
        )
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.bbbond.dshapp.action.INSTALL_RESULT"
        const val EXTRA_APP_SESSION_ID = "com.bbbond.dshapp.extra.SESSION_ID"
    }
}