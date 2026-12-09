package com.bbbond.dshapp.web

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 刚刚通过系统「保存到」写完的文件，用于在提示条里提供「打开」。 */
data class SavedFile(
    val uri: Uri,
    val mimeType: String?,
    val displayName: String?,
)

enum class OpenSavedResult {
    OPENED,
    NO_HANDLER,
    COPY_FAILED,
    SOURCE_UNREADABLE,
}

/**
 * 把刚保存的文件交给系统「打开方式」选择器。
 *
 * 为什么不直接把 SAF 的 content:// 丢给其他应用：文档提供方（网盘、部分 ROM 的文件管理器）
 * 不一定支持跨应用读授权，安装器拿不到流时会直接失败。这里统一复制到应用缓存的
 * downloads/ 目录，再用 FileProvider 授予该文件的临时只读权限，任何能读 content:// 的应用都能打开，
 * 包括 APK 的系统安装器。
 */
object SavedFileOpener {

    val CHOOSER_TITLE: String get() = AppStrings.get(R.string.saved_file_opener_open_with)
    private const val CACHE_DIR = "downloads"
    private const val MAX_NAME_LENGTH = 96
    private const val MAX_CACHE_AGE_MS = 24L * 60 * 60 * 1000

    /** 按扩展名与提供方声明的 MIME 决定最终类型；APK 必须用安装器认识的类型。 */
    fun resolveMimeType(displayName: String?, declared: String?): String {
        val name = displayName.orEmpty().lowercase()
        if (name.endsWith(".apk")) return "application/vnd.android.package-archive"
        // 去掉 ;charset=... 这类参数，Intent 只需要裸 MIME。
        val declaredClean = declared
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            .orEmpty()
        if (declaredClean.isNotEmpty() && declaredClean != "application/octet-stream") {
            return declaredClean
        }
        return when {
            name.endsWith(".pdf") -> "application/pdf"
            name.endsWith(".txt") || name.endsWith(".log") || name.endsWith(".md") -> "text/plain"
            name.endsWith(".png") -> "image/png"
            name.endsWith(".jpg") || name.endsWith(".jpeg") -> "image/jpeg"
            name.endsWith(".zip") -> "application/zip"
            name.endsWith(".json") -> "application/json"
            else -> "application/octet-stream"
        }
    }

    /** 去掉路径分隔符与控制字符，避免把缓存文件名写成越界路径。 */
    fun sanitizeFileName(name: String?, fallback: String): String {
        val raw = name?.trim().orEmpty().ifEmpty { fallback }
        // 只保留最后一段：服务端给出的文件名不应包含目录结构。
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base
            .filterNot { it.isISOControl() }
            .trim('.')
        val safe = cleaned.ifEmpty { fallback }
        if (safe.length <= MAX_NAME_LENGTH) return safe
        val dot = safe.lastIndexOf('.')
        return if (dot in 1 until safe.length - 1) {
            val ext = safe.substring(dot).take(16)
            safe.substring(0, MAX_NAME_LENGTH - ext.length) + ext
        } else {
            safe.substring(0, MAX_NAME_LENGTH)
        }
    }

    suspend fun open(context: Context, saved: SavedFile): OpenSavedResult = withContext(Dispatchers.IO) {
        val mime = resolveMimeType(saved.displayName, saved.mimeType)
        val file = copyToCache(context, saved) ?: return@withContext OpenSavedResult.COPY_FAILED
        withContext(Dispatchers.Main) {
            try {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(view, CHOOSER_TITLE).apply {
                    if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
                OpenSavedResult.OPENED
            } catch (_: ActivityNotFoundException) {
                OpenSavedResult.NO_HANDLER
            } catch (_: SecurityException) {
                OpenSavedResult.NO_HANDLER
            } catch (_: Exception) {
                OpenSavedResult.NO_HANDLER
            }
        }
    }

    private fun copyToCache(context: Context, saved: SavedFile): File? {
        return copyToCache(context.cacheDir, saved.displayName) {
            context.contentResolver.openInputStream(saved.uri)
        }
    }

    /** 每次授权都使用独立路径，旧 URI 不能读取以后打开的同名文件。 */
    internal fun copyToCache(cacheDir: File, displayName: String?, openSource: () -> InputStream?): File? {
        val dir = File(cacheDir, CACHE_DIR).apply { mkdirs() }
        pruneCache(dir)
        var directory: File? = null
        return try {
            val input = openSource() ?: return null
            input.use { stream ->
                val unique = Files.createTempDirectory(dir.toPath(), "open-").toFile()
                directory = unique
                val target = File(unique, sanitizeFileName(displayName, "download"))
                target.outputStream().use { out -> stream.copyTo(out) }
                target
            }
        } catch (_: Exception) {
            directory?.deleteRecursively()
            null
        }
    }

    /** 下次准备缓存时清理超过 24 小时的副本；不是定时删除，也不等于 URI 授权有效期。 */
    private fun pruneCache(dir: File) {
        val cutoff = System.currentTimeMillis() - MAX_CACHE_AGE_MS
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.lastModified() < cutoff) {
                    if (file.isDirectory) file.deleteRecursively() else file.delete()
                }
            }
        }
    }
}
