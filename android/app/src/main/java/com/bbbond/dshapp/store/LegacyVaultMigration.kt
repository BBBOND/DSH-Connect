package com.bbbond.dshapp.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.bbbond.dshapp.model.ConnectionVault

/**
 * 旧 AES v1/v2 库 → DataStore 迁移的诊断/测试入口。
 *
 * 生产路径不需要显式调用：`ProfileRepository.get(context)` 构造 [DataStoreVaultStorage] 时
 * 会自动执行同样的迁移。这里提供显式入口，便于仪器测试构造“旧文件 + DataStore”组合并断言
 * 一次性、可重试、失败不覆盖的行为。
 *
 * 迁移规则：
 * - 非敏感字段无损合并（当前 DataStore 优先，旧库补齐缺失 id）；
 * - token/旧证书 pin 字段不迁移、不回放；
 * - DataStore 写入并回读校验成功后才删除旧密文；
 * - 失败保留旧文件、不覆盖现有数据，下次调用重试。
 */
object LegacyVaultMigration {
    enum class Status {
        /** 没有旧库也没有 DataStore 数据。 */
        notNeeded,

        /** 本次成功导入并删除了旧库。 */
        imported,

        /** 旧库早已导入（或不存在），DataStore 是权威数据。 */
        alreadyImported,

        /** 数据已导入，但旧文件删除失败；下次启动继续清理。 */
        cleanupPending,

        /** 旧库不可读或写入失败；旧文件保留等待重试。 */
        failed,
    }

    data class Result(
        val status: Status,
        val issue: MigrationIssue? = null,
        val error: VaultException? = null,
        val vault: ConnectionVault? = null,
    )

    fun migrateIfNeeded(
        context: Context,
        dataStore: DataStore<Preferences> = AppDataStore.get(context),
    ): Result {
        val legacyExistedBefore = VaultStore.exists(context)
        val storage = DataStoreVaultStorage(context.applicationContext, dataStore)
        return try {
            val document = storage.load()
            val vault = document?.toVault()?.normalizedForStorage()
            val issue = storage.latestMigrationIssue()
            val legacyStillExists = VaultStore.exists(context)
            val status = when {
                issue is MigrationIssue.CleanupPending -> Status.cleanupPending
                issue != null -> Status.failed
                legacyExistedBefore && !legacyStillExists -> Status.imported
                legacyExistedBefore -> Status.failed
                vault == null -> Status.notNeeded
                else -> Status.alreadyImported
            }
            Result(status, issue = issue, vault = vault)
        } catch (e: VaultException) {
            Result(Status.failed, error = e, vault = null)
        }
    }
}
