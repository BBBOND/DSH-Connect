package com.bbbond.dshapp.ui

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** 桌面图标方案，对应 manifest 里的两个 activity-alias。 */
enum class LauncherIconStyle(
    private val labelRes: Int,
    /** alias 的简单类名后缀；完整组件名由 [LauncherIcon.resolve] 从系统解析。 */
    val aliasSuffix: String,
    private val descriptionRes: Int,
) {
    dark(R.string.launcher_icon_dark, ".LauncherDark", R.string.launcher_icon_terminal_dark_dark_blue_background_white_lettering),
    light(R.string.launcher_icon_light, ".LauncherLight", R.string.launcher_icon_official_light_light_background_dark_lettering_blue);

    val label: String get() = AppStrings.get(labelRes)

    val description: String get() = AppStrings.get(descriptionRes)

    companion object {
        val default: LauncherIconStyle = dark
    }
}

/**
 * 运行时切换桌面图标。
 *
 * Android 不允许直接替换 icon 资源，标准做法是为同一个 Activity 注册多个
 * `activity-alias`（各自带不同 icon 与 LAUNCHER intent-filter），
 * 再用 PackageManager 启停组件，让启动器只看到其中一个。
 *
 * 注意：
 * - 使用 `DONT_KILL_APP`，切换时当前进程与正在进行的操作不会被终止；
 * - 目标 alias 先启用、旧的再禁用，避免出现「一个图标都没有」的瞬间；
 * - 是否立刻刷新图标由启动器决定，个别启动器需要重启桌面或稍等；
 * - 组件启停状态由系统持久化，重启和升级后保持。
 */
object LauncherIcon {

    /**
     * 解析 alias 的真实组件名。
     *
     * 不能用 `packageName + suffix` 直接拼：AGP 会按 **namespace** 重写 `activity-alias`
     * 的 `android:name`，而 applicationId 可能带 `.debug` 之类的后缀。这里以系统解析结果为准，
     * 并带上 `MATCH_DISABLED_COMPONENTS`，否则已禁用的那个入口查不到。
     */
    fun resolve(context: Context, style: LauncherIconStyle): ComponentName? {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(context.packageName)
        }
        val fromSystem = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DISABLED_COMPONENTS)
                .asSequence()
                .mapNotNull { info -> info.activityInfo?.let { ComponentName(it.packageName, it.name) } }
                .firstOrNull { it.className.endsWith(style.aliasSuffix) }
        }.getOrNull()
        if (fromSystem != null) return fromSystem

        // 兜底：同 applicationId 命名（release 变体通常就是这种形态）。
        val guess = ComponentName(context.packageName, context.packageName + style.aliasSuffix)
        return runCatching {
            pm.getActivityInfo(guess, 0)
            guess
        }.getOrNull()
    }

    /** 当前是否启用该方案。未显式设置过时按 manifest 默认值（仅 dark 默认启用）。 */
    fun isEnabled(context: Context, style: LauncherIconStyle): Boolean {
        val component = resolve(context, style) ?: return false
        return try {
            when (context.packageManager.getComponentEnabledSetting(component)) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> false
                else -> style == LauncherIconStyle.default
            }
        } catch (_: Exception) {
            style == LauncherIconStyle.default
        }
    }

    /** 读出当前生效的方案；两个都被禁用时回落到默认。 */
    fun current(context: Context): LauncherIconStyle =
        LauncherIconStyle.entries.firstOrNull { isEnabled(context, it) } ?: LauncherIconStyle.default

    /**
     * 切换图标。返回是否成功；失败（组件不存在、ROM 限制）时不动已有状态。
     */
    fun apply(context: Context, style: LauncherIconStyle): Boolean {
        val pm = context.packageManager
        val target = resolve(context, style) ?: return false
        return try {
            pm.setComponentEnabledSetting(
                target,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            LauncherIconStyle.entries
                .filter { it != style }
                .forEach { other ->
                    resolve(context, other)?.let { component ->
                        pm.setComponentEnabledSetting(
                            component,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                            PackageManager.DONT_KILL_APP,
                        )
                    }
                }
            true
        } catch (_: Exception) {
            false
        }
    }
}
