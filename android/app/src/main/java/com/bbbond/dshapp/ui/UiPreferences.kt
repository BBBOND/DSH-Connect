package com.bbbond.dshapp.ui

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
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
    // 主题色只替换 Smartisan 调色板的强调色，不再使用壁纸动态取色。
    val accent: com.bbbond.dshapp.ui.smartisan.SmartisanAccent =
        com.bbbond.dshapp.ui.smartisan.SmartisanAccent.Blue,
    val reduceMotion: Boolean = false,
    val blockScreenshots: Boolean = false,
    /** 首页/分屏主页中的连接地址以模糊占位展示，不暴露真实 URL。 */
    val hideConnectionAddresses: Boolean = false,
)

private val Context.uiSettingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "ui_settings")

object UiPreferences {
    private val themeKey = stringPreferencesKey("theme_mode")
    // 旧版本的 dynamic_color / glass_enabled 键保留在磁盘上但不读取，避免迁移时丢数据。
    private val accentKey = stringPreferencesKey("accent_color")
    private val reduceMotionKey = booleanPreferencesKey("reduce_motion")
    private val blockScreenshotsKey = booleanPreferencesKey("block_screenshots")
    private val hideConnectionAddressesKey = booleanPreferencesKey("hide_connection_addresses")

    /** IO 读取失败时先遮蔽地址，其他偏好回落到默认值。 */
    fun settings(context: Context): Flow<UiSettings> =
        context.applicationContext.uiSettingsDataStore.data
            .catch { error -> if (error is IOException) emit(preferencesOf(hideConnectionAddressesKey to true)) else throw error }
            .map { prefs ->
                UiSettings(
                    themeMode = ThemeMode.fromStorage(prefs[themeKey]),
                    accent = com.bbbond.dshapp.ui.smartisan.SmartisanAccent.fromStorage(prefs[accentKey]),
                    reduceMotion = prefs[reduceMotionKey] ?: false,
                    blockScreenshots = prefs[blockScreenshotsKey] ?: false,
                    hideConnectionAddresses = prefs[hideConnectionAddressesKey] ?: false,
                )
            }

    suspend fun setThemeMode(context: Context, mode: ThemeMode) = edit(context) { it[themeKey] = mode.storageValue }
    suspend fun setAccent(context: Context, accent: com.bbbond.dshapp.ui.smartisan.SmartisanAccent) =
        edit(context) { it[accentKey] = accent.storage }
    suspend fun setReduceMotion(context: Context, enabled: Boolean) = edit(context) { it[reduceMotionKey] = enabled }
    suspend fun setBlockScreenshots(context: Context, enabled: Boolean) = edit(context) { it[blockScreenshotsKey] = enabled }
    suspend fun setHideConnectionAddresses(context: Context, enabled: Boolean) =
        edit(context) { it[hideConnectionAddressesKey] = enabled }

    private suspend fun edit(context: Context, block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.applicationContext.uiSettingsDataStore.edit(block)
    }
}