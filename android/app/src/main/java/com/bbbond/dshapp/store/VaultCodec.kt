package com.bbbond.dshapp.store

import com.bbbond.dshapp.model.ConnectionVault
import kotlinx.serialization.json.Json

/**
 * 加密库 JSON 编解码，仅用于读取旧 AES v1/v2 库（迁移来源）。
 *
 * 新的 Profile 与令牌密文保存在 DataStore。
 * 解码 v1/v2 时未知字段（token、trustedCertFingerprint…）被忽略，等价于丢弃旧凭据。
 */
object VaultCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(vault: ConnectionVault): String =
        json.encodeToString(vault.sanitized().copy(version = ConnectionVault.SCHEMA_VERSION))

    fun decode(text: String): ConnectionVault {
        val raw = json.decodeFromString<ConnectionVault>(text)
        require(raw.version in 1..ConnectionVault.SCHEMA_VERSION) { "Unsupported vault version" }
        require(raw.profiles.map { it.id }.distinct().size == raw.profiles.size) { "Duplicate profiles" }
        return raw.copy(version = ConnectionVault.SCHEMA_VERSION).sanitized()
    }
}
