package com.bbbond.dshapp.store

import com.bbbond.dshapp.R
import com.bbbond.dshapp.localization.AppStrings

import android.content.Context
import com.bbbond.dshapp.crypto.VaultCrypto
import com.bbbond.dshapp.model.ConnectionVault
import java.io.File
import java.io.RandomAccessFile

/**
 * 落盘失败原因。存储操作 MUST 让错误对调用方可见，不得静默吞掉或回退为“操作成功”。
 */
sealed class VaultException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** 密文存在但解密失败（换机后密钥不可用 / 数据损坏 / 密钥被清除）。 */
    class DecryptFailed(cause: Throwable?) : VaultException(AppStrings.get(R.string.vault_store_could_not_decrypt_the_connection_vault), cause)

    /** 加密或落盘 IO 失败。 */
    class WriteFailed(cause: Throwable) : VaultException(AppStrings.get(R.string.vault_store_could_not_write_the_connection_vault), cause)

    /** 入口地址的路径或查询参数中含有将要保存的令牌。 */
    class CredentialInAddress : VaultException(AppStrings.get(R.string.vault_store_the_address_contains_a_launch_token))

    /** 密文存在但 JSON 解析失败（schema 损坏）。 */
    class Corrupted(cause: Throwable?) : VaultException(AppStrings.get(R.string.vault_store_the_connection_vault_is_corrupted), cause)

    /** DataStore 读取失败（IO/文件损坏），不是“没有数据”。 */
    class LoadFailed(cause: Throwable) : VaultException(AppStrings.get(R.string.vault_store_could_not_read_the_connection_vault), cause)

    /** 旧库存在且无法读入，迁移不能完成；旧文件保持不变，等待重试或用户确认重置。 */
    class MigrationFailed(cause: Throwable?) : VaultException(AppStrings.get(R.string.vault_store_could_not_migrate_legacy_data), cause)
}

/** 非致命迁移问题：数据仍可用，但需要让 UI 继续报告（旧文件损坏/清理失败等）。 */
sealed class MigrationIssue(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** 旧 AES 库不可读，但 DataStore 已有可用数据：继续用当前数据，保留旧文件等待重试。 */
    class LegacyUnreadable(cause: Throwable?) : MigrationIssue(AppStrings.get(R.string.vault_store_could_not_read_the_old_vault_current), cause)

    /** 旧数据已成功写入 DataStore，但旧文件删除失败：下次启动继续清理，不重复导入。 */
    class CleanupPending(cause: Throwable?) : MigrationIssue(AppStrings.get(R.string.vault_store_the_old_vault_was_migrated_but_its), cause)

    /** 旧库写入 DataStore 失败：未覆盖任何现有数据，旧文件保留等待重试。 */
    class ImportFailed(cause: Throwable?) : MigrationIssue(AppStrings.get(R.string.vault_store_could_not_migrate_the_old_vault_its), cause)
}

/**
 * 旧版 AES 加密库（schema v1/v2），只作为一次性迁移来源与测试造数入口保留。
 *
 * 新的 Profile 和令牌密文保存到 DataStore。迁移确认 DataStore 持久成功后才调用
 * [clear] 删除旧凭据；失败时文件原样保留，下次启动重试。
 *
 * - 原子写：先写同目录临时文件并 fsync，再 rename 替换目标；
 * - 错误可见：解密/写入失败抛 VaultException，绝不静默清库。
 */
object VaultStore {
    const val FILE_NAME = "dshapp_vault.bin"
    private const val TMP_NAME = "dshapp_vault.bin.tmp"

    fun file(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)
    private fun tmpFile(context: Context): File = File(context.applicationContext.filesDir, TMP_NAME)

    fun exists(context: Context): Boolean = file(context).exists()

    /** 无密文 → null（全新安装）；有密文但解密/解析失败 → DecryptFailed/Corrupted（不删文件）。 */
    fun load(context: Context): ConnectionVault? {
        val f = file(context)
        if (!f.exists()) return null
        val plain = try {
            VaultCrypto.decrypt(f.readBytes())
        } catch (e: Exception) {
            throw VaultException.DecryptFailed(e)
        }
        return try {
            VaultCodec.decode(plain.decodeToString())
        } catch (e: Exception) {
            throw VaultException.Corrupted(e)
        }
    }

    /** 加密 + 原子落盘。仅测试/迁移工具使用；生产 Profile 不写这里。 */
    fun save(context: Context, vault: ConnectionVault) {
        val blob = try {
            VaultCrypto.encrypt(VaultCodec.encode(vault).encodeToByteArray())
        } catch (e: Exception) {
            throw VaultException.WriteFailed(e)
        }
        val target = file(context)
        val tmp = tmpFile(context)
        try {
            target.parentFile?.let { if (!it.exists()) it.mkdirs() }
            RandomAccessFile(tmp, "rw").use { raf ->
                raf.setLength(0)
                raf.write(blob)
                raf.fd.sync()
            }
            android.system.Os.rename(tmp.absolutePath, target.absolutePath)
        } catch (e: Exception) {
            tmp.delete()
            throw VaultException.WriteFailed(e)
        }
    }

    /** 删除旧库（含临时文件）。返回是否已不存在。 */
    fun clear(context: Context): Boolean {
        val target = file(context)
        val tmp = tmpFile(context)
        val deletedTarget = !target.exists() || target.delete()
        tmp.delete()
        return deletedTarget
    }
}
