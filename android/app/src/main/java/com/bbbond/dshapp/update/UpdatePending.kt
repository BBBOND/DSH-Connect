package com.bbbond.dshapp.update

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** 待安装记录：下载/校验/权限/安装会话等身份信息，跨进程和配置变化保留。 */
@Serializable
data class PendingUpdate(
    val channel: String,
    val targetVersion: String,
    val expectedVersionCode: Long,
    val assetName: String,
    val apkPath: String,
    val sha256: String,
    val releaseUrl: String,
    val phase: String = PendingUpdatePhase.DOWNLOADED,
    val installSessionId: Int? = null,
    val installStartedAt: Long? = null,
    val lastFailureKind: String? = null,
    val lastFailureDetail: String? = null,
    val retryAllowed: Boolean = true,
    val createdAt: Long,
)

object PendingUpdatePhase {
    const val DOWNLOADED = "downloaded"
    const val AWAITING_PERMISSION = "awaiting_permission"
    const val INSTALLING = "installing"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

object PendingUpdateStore {
    const val CANDIDATE_TTL_MS = 24 * 60 * 60 * 1000L
    const val INSTALL_SESSION_TTL_MS = 30 * 60 * 1000L
    private const val PREFS = "app_update_pending"
    private const val KEY = "pending"
    private const val VERIFIED_DIR = "update-apk"
    private const val TEMP_DIR = "update-tmp"
    private val json = Json { ignoreUnknownKeys = true }

    fun updatesDir(context: Context): File = File(context.applicationContext.filesDir, VERIFIED_DIR)

    /** 临时下载目录不在任何 FileProvider 暴露路径内。 */
    fun tempDir(context: Context): File = File(context.applicationContext.filesDir, TEMP_DIR)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): PendingUpdate? = runCatching {
        prefs(context).getString(KEY, null)?.let { json.decodeFromString<PendingUpdate>(it) }
    }.getOrNull()

    /** 关键安装事务用 commit() 同步落盘，避免进程被系统替换前 apply 尚未写入。 */
    fun save(context: Context, pending: PendingUpdate) {
        prefs(context).edit().putString(KEY, json.encodeToString(pending)).commit()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).commit()
    }

    /** 清理中断的临时下载与不再需要的旧 APK；不删除 keepFileName 指向的候选。 */
    fun cleanupFiles(context: Context, keepFileName: String?) {
        val temp = tempDir(context)
        temp.listFiles()?.forEach { file -> if (file.isFile) runCatching { file.delete() } }
        val dir = updatesDir(context)
        val entries = dir.listFiles() ?: return
        for (file in entries) {
            if (!file.isFile) continue
            val name = file.name
            val isPartial = name.startsWith(".part-")
            val isCandidate = name.endsWith(".apk")
            if (isPartial || (isCandidate && name != keepFileName)) {
                runCatching { file.delete() }
            }
        }
    }

    fun ensureUpdatesDir(context: Context): File? {
        val dir = updatesDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return dir
    }

    fun ensureTempDir(context: Context): File? {
        val dir = tempDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        cleanupFiles(context, keepFileName = load(context)?.assetName)
        if (dir.isDirectory && dir.listFiles().isNullOrEmpty()) return dir
        return dir
    }

    /** 候选路径必须位于私有 update-apk/ 目录内且文件名与记录一致。 */
    fun isVerifiedCandidatePath(context: Context, pending: PendingUpdate): Boolean = runCatching {
        val dir = updatesDir(context)
        val file = File(pending.apkPath)
        if (file.name != pending.assetName) return false
        if (!file.isFile) return false
        val dirPath = dir.canonicalPath + File.separator
        file.canonicalPath.startsWith(dirPath)
    }.getOrDefault(false)
}