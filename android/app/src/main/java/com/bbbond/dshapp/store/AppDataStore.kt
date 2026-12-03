package com.bbbond.dshapp.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * 进程内唯一的 Preferences DataStore（Profile 非敏感字段）。
 *
 * 复用约定：同一个文件在同一进程只能有一个 DataStore 实例，因此这里集中创建；
 * 测试可通过 `ProfileRepository.installForTesting(context, dataStore)` 注入独立实例，
 * 避免碰正式数据文件。
 */
object AppDataStore {
    const val FILE_NAME = "dsh_profiles"
    private const val DIRECTORY = "datastore"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var instance: DataStore<Preferences>? = null

    /** DataStore 主文件；损坏且用户确认重置时需要删除它。 */
    fun file(context: Context): File =
        File(context.applicationContext.filesDir, "$DIRECTORY/$FILE_NAME.preferences_pb")

    fun get(context: Context): DataStore<Preferences> {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { file(context) },
            ).also { instance = it }
        }
    }
}
