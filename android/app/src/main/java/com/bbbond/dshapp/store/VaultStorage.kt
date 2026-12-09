package com.bbbond.dshapp.store

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.bbbond.dshapp.crypto.VaultCrypto
import com.bbbond.dshapp.model.ConnectionVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Profile 持久化后端抽象。
 *
 * 文档仅包含公开的 Profile 字段与可选的凭据密文。测试可注入 [InMemoryVaultStorage]。
 */
internal interface VaultStorage {
    /** 无数据返回 null；读取/解析失败抛 VaultException；可能触发一次性旧库迁移。 */
    fun load(): StoredVault?

    /** 持久化成功后返回；失败抛 VaultException.WriteFailed，原数据不得被覆盖。 */
    fun save(vault: StoredVault)

    fun clear()

    /** 删除旧 AES 库（迁移来源）。返回是否已无旧文件；默认无旧库。 */
    fun clearLegacy(): Boolean = true

    /** 非致命迁移问题；由 UI 继续展示，不能静默吞掉。 */
    fun latestMigrationIssue(): MigrationIssue? = null
}

/**
 * DataStore 实现：元数据与凭据密文作为一个 Profile 文档提交。
 *
 * 旧 AES v1/v2 库处理（一次性、可重试）：
 * 1. 读取/解密旧库并合并（当前 DataStore 优先，旧库补齐缺失 id）；
 * 2. 在**同一个** DataStore transaction 写入 profiles 与“已导入”标记；
 * 3. 回读校验与内存值一致后，才删除旧密文文件；
 * 4. 任一步失败：不覆盖现有 DataStore、不删除旧文件，错误经 [VaultException]/[MigrationIssue]
 *    暴露给仓库与 UI；下次启动重新尝试。
 */
internal class DataStoreVaultStorage(
    context: Context,
    private val dataStore: DataStore<Preferences> = AppDataStore.get(context),
    private val allowLegacyMigration: Boolean = true,
) : VaultStorage {
    private val appContext = context.applicationContext

    @Volatile
    private var issue: MigrationIssue? = null

    private data class Document(val vault: StoredVault, val legacyImported: Boolean)

    override fun load(): StoredVault? {
        issue = null
        val document = readDocument()
        if (!allowLegacyMigration) return document?.vault

        if (!VaultStore.exists(appContext)) {
            // 旧库不存在：普通读取。补一次“已导入”标记，避免以后误把新数据当迁移源。
            if (document != null && !document.legacyImported) markImportedQuietly()
            return document?.vault
        }
        if (document?.legacyImported == true) {
            // 导入已完成，仅剩清理：删除失败不影响使用，但继续报告。
            if (!VaultStore.clear(appContext)) {
                issue = MigrationIssue.CleanupPending(null)
            }
            return document.vault
        }
        return importLegacy(document)
    }

    override fun save(vault: StoredVault) {
        val json = StoredVaultCodec.encode(vault)
        try {
            runBlocking(Dispatchers.IO) {
                // 不在这里写“已导入”标记：只有迁移真正完成或旧库被显式删除时才写。
                // 否则“DataStore 有数据 + 旧库暂时不可读”会被误标为已处理，导致旧数据永久失去重试机会。
                dataStore.edit { preferences -> preferences[PROFILES_JSON] = json }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw VaultException.WriteFailed(e)
        }
    }

    override fun clear() {
        try {
            runBlocking(Dispatchers.IO) { dataStore.edit { it.clear() } }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // DataStore 文件损坏时 edit 先读后写会再次失败：用户确认重置后允许删除文件重建。
            deleteStoreFiles()
            try {
                runBlocking(Dispatchers.IO) { dataStore.edit { it.clear() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw VaultException.WriteFailed(e)
            }
        }
        issue = if (VaultStore.clear(appContext)) null else MigrationIssue.CleanupPending(null)
    }

    private fun deleteStoreFiles() {
        val main = AppDataStore.file(appContext)
        main.delete()
        File("${main.absolutePath}.tmp").delete()
    }

    override fun clearLegacy(): Boolean {
        val cleared = VaultStore.clear(appContext)
        if (cleared) markImportedQuietly() else issue = MigrationIssue.CleanupPending(null)
        return cleared
    }

    /**
     * 仅测试用：写入 Profile 文档但不写“旧库已导入”标记，用于模拟“已有新数据、旧库待合并/重试”。
     * 生产保存走 [save]，同样不会写标记；标记只在迁移完成或旧库被显式删除时写入。
     */
    fun seedProfilesForTesting(vault: ConnectionVault, tokens: Map<String, String> = emptyMap()) {
        var seeded = vault.toStored()
        vault.profiles.forEach { profile ->
            val token = tokens[profile.id] ?: return@forEach
            val sealed = VaultCrypto.sealCredential(profile, token)
            seeded = seeded.withCredential(profile.id, sealed)
        }
        val json = StoredVaultCodec.encode(seeded)
        runBlocking(Dispatchers.IO) { dataStore.edit { it[PROFILES_JSON] = json } }
    }

    override fun latestMigrationIssue(): MigrationIssue? = issue

    private fun importLegacy(document: Document?): StoredVault {
        val legacy = try {
            VaultStore.load(appContext)
        } catch (e: VaultException) {
            // 旧库是唯一数据源：致命，必须让 UI 报告，且不动旧文件。
            if (document == null) throw e
            // 已有可用的新数据：继续使用，旧文件保留等待重试。
            issue = MigrationIssue.LegacyUnreadable(e)
            return document.vault
        } ?: return document?.vault ?: StoredVault()

        val merged = mergeVaults(document?.vault?.toVault(), legacy).toStored(document?.vault)
        val json = StoredVaultCodec.encode(merged)
        try {
            runBlocking(Dispatchers.IO) {
                dataStore.edit { preferences ->
                    preferences[PROFILES_JSON] = json
                    preferences[LEGACY_IMPORTED] = true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (document == null) throw VaultException.MigrationFailed(e)
            issue = MigrationIssue.ImportFailed(e)
            return document.vault
        }

        // 只有确认持久化内容与预期一致，才允许删除旧凭据。
        val verified = try {
            readDocument()
        } catch (e: VaultException) {
            null
        }
        if (verified?.vault != merged) {
            if (document == null) {
                throw VaultException.MigrationFailed(IllegalStateException(AppStrings.get(R.string.vault_storage_could_not_verify_migrated_data)))
            }
            issue = MigrationIssue.ImportFailed(IllegalStateException(AppStrings.get(R.string.vault_storage_could_not_verify_migrated_data)))
            return document.vault
        }
        if (!VaultStore.clear(appContext)) {
            issue = MigrationIssue.CleanupPending(null)
        }
        return merged
    }

    private fun readDocument(): Document? {
        val preferences = try {
            runBlocking(Dispatchers.IO) { dataStore.data.first() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw VaultException.LoadFailed(e)
        }
        val text = preferences[PROFILES_JSON] ?: return null
        val stored = try {
            StoredVaultCodec.decode(text)
        } catch (_: Exception) {
            throw VaultException.Corrupted(null)
        }
        return Document(stored, preferences[LEGACY_IMPORTED] ?: false)
    }

    private fun markImportedQuietly() {
        runCatching {
            runBlocking(Dispatchers.IO) { dataStore.edit { it[LEGACY_IMPORTED] = true } }
        }
    }

    private companion object {
        val PROFILES_JSON = stringPreferencesKey("profiles_json")
        val LEGACY_IMPORTED = booleanPreferencesKey("legacy_vault_imported")
    }
}

/** 测试实现：纯内存，可注入保存/读取失败以验证“失败不发布、不覆盖”契约。 */
internal class InMemoryVaultStorage(
    initial: ConnectionVault? = null,
    var failSaves: Boolean = false,
    var failLoads: VaultException? = null,
    var migrationIssue: MigrationIssue? = null,
) : VaultStorage {
    var document: StoredVault? = initial?.toStored()
    val stored: ConnectionVault? get() = document?.toVault()
    var saveCount: Int = 0
    var clearCount: Int = 0

    override fun load(): StoredVault? {
        failLoads?.let { throw it }
        return document
    }

    override fun save(vault: StoredVault) {
        if (failSaves) throw VaultException.WriteFailed(java.io.IOException("injected failure"))
        document = vault
        saveCount++
    }

    override fun clear() {
        document = null
        clearCount++
    }

    override fun latestMigrationIssue(): MigrationIssue? = migrationIssue
}
