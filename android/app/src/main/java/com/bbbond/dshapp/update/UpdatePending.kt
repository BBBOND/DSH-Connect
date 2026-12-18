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
    val fallbackUri: String? = null,
    val grantedPackages: List<String> = emptyList(),
    val createdAt: Long,
)

object PendingUpdatePhase {
    const val DOWNLOADED = "downloaded"
    const val AWAITING_PERMISSION = "awaiting_permission"
    const val INSTALLING = "installing"
    const val HANDED_TO_SYSTEM = "handed_to_system"
}

object PendingUpdateStore {
    const val CANDIDATE_TTL_MS = 24 * 60 * 60 * 1000L
    private const val PREFS = "app_update_pending"
    private const val KEY = "pending"
    private val json = Json { ignoreUnknownKeys = true }

    fun updatesDir(context: Context): File = File(context.applicationContext.filesDir, "update-apk")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): PendingUpdate? = runCatching {
        prefs(context).getString(KEY, null)?.let { json.decodeFromString<PendingUpdate>(it) }
    }.getOrNull()

    fun save(context: Context, pending: PendingUpdate) {
        prefs(context).edit().putString(KEY, json.encodeToString(pending)).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    /** 清理中断的临时下载与不再需要的旧 APK；不删除 keepFileName 指向的候选。 */
    fun cleanupFiles(context: Context, keepFileName: String?) {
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
}