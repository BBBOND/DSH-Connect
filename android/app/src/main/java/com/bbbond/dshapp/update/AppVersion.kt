package com.bbbond.dshapp.update

import android.content.Context

/** 用 PackageManager 读取本机 versionName，不依赖 BuildConfig 是否生成。 */
object AppVersion {
    fun current(context: Context): String? = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
