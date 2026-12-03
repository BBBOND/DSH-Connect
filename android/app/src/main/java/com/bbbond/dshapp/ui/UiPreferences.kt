package com.bbbond.dshapp.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * 仅影响原生管理层的偏好：主题、动态色、玻璃材质、动画与最近任务预览。
 * 与连接数据（加密库）和 WebView 站点数据完全分离；这里不保存任何 URL、Token 或 Cookie。
 */
enum class ThemeMode(val storageValue: String) {
    system("system"),
    light("light"),
    dark("dark");

    companion object {
        fun fromStorage(value: String?): ThemeMode = entries.firstOrNull { it.storageValue == value } ?: system
    }
}

data class UiSettings(
    val themeMode: ThemeMode = ThemeMode.system,
    val dynamicColor: Boolean = true,
    val glassEnabled: Boolean = true,
    val reduceMotion: Boolean = false,
    val blockScreenshots: Boolean = false,
)

private val Context.uiSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ui_settings")

object UiPreferences {
    private val themeKey = stringPreferencesKey("theme_mode")
    private val dynamicColorKey = booleanPreferencesKey("dynamic_color")
    private val glassKey = booleanPreferencesKey("glass_enabled")
    private val reduceMotionKey = booleanPreferencesKey("reduce_motion")
    private val blockScreenshotsKey = booleanPreferencesKey("block_screenshots")

    /** 读取失败（文件损坏/IO）时回落到默认值，管理页仍可使用，不阻塞启动。 */
    fun settings(context: Context): Flow<UiSettings> =
        context.applicationContext.uiSettingsDataStore.data
            .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
            .map { prefs ->
                UiSettings(
                    themeMode = ThemeMode.fromStorage(prefs[themeKey]),
                    dynamicColor = prefs[dynamicColorKey] ?: true,
                    glassEnabled = prefs[glassKey] ?: true,
                    reduceMotion = prefs[reduceMotionKey] ?: false,
                    blockScreenshots = prefs[blockScreenshotsKey] ?: false,
                )
            }

    suspend fun setThemeMode(context: Context, mode: ThemeMode) = edit(context) { it[themeKey] = mode.storageValue }
    suspend fun setDynamicColor(context: Context, enabled: Boolean) = edit(context) { it[dynamicColorKey] = enabled }
    suspend fun setGlassEnabled(context: Context, enabled: Boolean) = edit(context) { it[glassKey] = enabled }
    suspend fun setReduceMotion(context: Context, enabled: Boolean) = edit(context) { it[reduceMotionKey] = enabled }
    suspend fun setBlockScreenshots(context: Context, enabled: Boolean) = edit(context) { it[blockScreenshotsKey] = enabled }

    private suspend fun edit(context: Context, block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.applicationContext.uiSettingsDataStore.edit(block)
    }
}