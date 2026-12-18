package com.bbbond.dshapp.update

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * 系统安装交接（仅主路径 PackageInstaller.Session）：
 * - canRequestPackageInstalls 按应用判定，引导到 ACTION_MANAGE_UNKNOWN_APP_SOURCES；
 * - 流式写入已验证 APK 并 commit，结果通过本应用显式 PendingIntent 发给未导出的接收器；
 * - 不再使用 ACTION_VIEW + FileProvider 兜底：无法在各 OEM 上可靠地只识别系统安装器，
 *   因此移除跨应用 URI 授权入口，只依赖系统 PackageInstaller。
 */
object ApkInstaller {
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
                    // 仅用于本应用校验；系统广播也会带 PackageInstaller.EXTRA_SESSION_ID。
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

    fun abandonSession(context: Context, sessionId: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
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