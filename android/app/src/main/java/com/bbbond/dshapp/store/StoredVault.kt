package com.bbbond.dshapp.store

import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.token.UrlNormalizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** DataStore 文档。凭据只允许以 Keystore 密文存放在 [StoredProfile.encryptedCredential]。 */
@Serializable
internal data class StoredVault(
    val schemaVersion: Int = STORED_SCHEMA_VERSION,
    val profiles: List<StoredProfile> = emptyList(),
    val defaultProfileId: String? = null,
)

@Serializable
internal data class StoredProfile(
    val id: String,
    val name: String,
    val baseUrl: String,
    val connectionMode: ConnectionMode = ConnectionMode.direct,
    val authPreference: String = "web_session",
    val webProfileId: String? = null,
    val favorite: Boolean = false,
    val lastOpenedAt: String? = null,
    val customUserAgent: Boolean = false,
    val openExternalLinksInBrowser: Boolean = true,
    val desktopSite: Boolean = false,
    // 兼容旧配置键；现在表示允许此连接访问任意 HTTP 主机。
    val allowPrivateHttp: Boolean = false,
    val status: ProfileStatus = ProfileStatus.ok,
    val createdAt: String,
    val updatedAt: String,
    val encryptedCredential: String? = null,
) {
    override fun toString(): String = "StoredProfile([redacted])"
}

internal const val STORED_SCHEMA_VERSION = 1

internal object StoredVaultCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(vault: StoredVault): String = json.encodeToString(vault)

    fun decode(text: String): StoredVault {
        val raw = json.decodeFromString<StoredVault>(text)
        require(raw.schemaVersion in 1..STORED_SCHEMA_VERSION) { "Unsupported profile schema" }
        require(raw.profiles.map { it.id }.distinct().size == raw.profiles.size) { "Duplicate profile ids" }
        return raw
    }
}

/** 只保留非敏感字段；baseUrl 再次规范化（去 fragment / 敏感参数，保留尾斜杠）。 */
internal fun ConnectionVault.toStored(previous: StoredVault? = null): StoredVault {
    val existing = previous?.profiles.orEmpty().associateBy { it.id }
    return StoredVault(
        profiles = profiles.map { profile ->
            val metadata = profile.toStored()
            val prior = existing[profile.id]
            if (prior != null && prior.baseUrl == metadata.baseUrl) {
                metadata.copy(encryptedCredential = prior.encryptedCredential)
            } else metadata
        },
        defaultProfileId = defaultProfileId?.takeIf { id -> profiles.any { it.id == id } },
    )
}

internal fun StoredVault.withCredential(id: String, encrypted: String?): StoredVault = copy(
    profiles = profiles.map { if (it.id == id) it.copy(encryptedCredential = encrypted) else it },
)

internal fun ConnectionProfile.toStored(): StoredProfile = StoredProfile(
    id = id,
    name = name,
    baseUrl = UrlNormalizer.normalize(baseUrl)?.baseUrl ?: UrlNormalizer.stripSensitive(baseUrl),
    connectionMode = connectionMode,
    authPreference = authPreference,
    webProfileId = webProfileId,
    favorite = favorite,
    lastOpenedAt = lastOpenedAt,
    customUserAgent = customUserAgent,
    openExternalLinksInBrowser = openExternalLinksInBrowser,
    desktopSite = desktopSite,
    allowPrivateHttp = allowPrivateHttp,
    status = status,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

internal fun StoredVault.toVault(): ConnectionVault = ConnectionVault(
    version = ConnectionVault.SCHEMA_VERSION,
    profiles = profiles.map {
        ConnectionProfile(
            id = it.id,
            name = it.name,
            baseUrl = it.baseUrl,
            connectionMode = it.connectionMode,
            authPreference = it.authPreference,
            webProfileId = it.webProfileId,
            favorite = it.favorite,
            lastOpenedAt = it.lastOpenedAt,
            customUserAgent = it.customUserAgent,
            openExternalLinksInBrowser = it.openExternalLinksInBrowser,
            desktopSite = it.desktopSite,
            allowPrivateHttp = it.allowPrivateHttp,
            status = it.status,
            createdAt = it.createdAt,
            updatedAt = it.updatedAt,
        )
    },
    defaultProfileId = defaultProfileId?.takeIf { id -> profiles.any { it.id == id } },
)

/**
 * 持久化规范形态：剥离 token、规范化 baseUrl（去 fragment/敏感参数、保留尾斜杠）。
 * 仓库发布值与 DataStore 写入值都先经过它，保证“发布 == 落盘”。
 */
internal fun ConnectionVault.normalizedForStorage(): ConnectionVault = sanitized().toStored().toVault()

/** 合并旧库：现有 DataStore 数据优先，旧库补齐缺失 id，保持现有顺序。 */
internal fun mergeVaults(current: ConnectionVault?, legacy: ConnectionVault): ConnectionVault {
    val base = current ?: ConnectionVault.empty
    val existingIds = base.profiles.map { it.id }.toSet()
    val additions = legacy.profiles.filterNot { it.id in existingIds }
    val merged = base.copy(profiles = base.profiles + additions)
    val default = merged.defaultProfileId
        ?.takeIf { id -> merged.profiles.any { it.id == id } }
        ?: legacy.defaultProfileId?.takeIf { id -> merged.profiles.any { it.id == id } }
    return merged.copy(defaultProfileId = default).sanitized()
}
