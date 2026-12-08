package com.bbbond.dshapp.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

enum class ProfileStatus { ok, invalid }

/** 连接配置选择的网络路径。VPN 模式先建立或验证可用隧道，再打开工作台。 */
@Serializable
enum class ConnectionMode {
    @SerialName("direct") direct,
    @SerialName("tailscale") tailscale,
    @SerialName("system_vpn") systemVpn,
}

/**
 * 一条非敏感 DSH Web 连接配置。
 *
 * 启动令牌（DSH 进程级、一次性）不属于 Profile：只能作为 [token] 在本次进程内临时存在，
 * 序列化时被忽略；仓库在发布/落盘前还会统一剥离，绝不进入 DataStore、普通 Profile 或日志。
 */
@Serializable
data class ConnectionProfile(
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
    /** 运行时临时认证入口；不持久化、不进入 StateFlow 中的稳定值。 */
    @Transient val token: String? = null,
    /** 凭据参数名固定为 token；保留字段以兼容旧 schema，不持久化。 */
    @Transient val credentialParamName: String? = "token",
)

@Serializable
data class ConnectionVault(
    val version: Int = SCHEMA_VERSION,
    val profiles: List<ConnectionProfile> = emptyList(),
    val defaultProfileId: String? = null,
) {
    companion object {
        /**
         * v1：token/fingerprint 也放在加密库里；v2：token 改为 @Transient；
         * v3：Profile 持久化切换到非敏感 DataStore，旧 AES 库只作为一次性迁移来源。
         */
        const val SCHEMA_VERSION = 3
        val empty = ConnectionVault()
    }

    val defaultProfile: ConnectionProfile?
        get() = profiles.firstOrNull { it.id == defaultProfileId }

    /** 默认连接置顶，其余按收藏、最近打开、名称排序。 */
    val orderedProfiles: List<ConnectionProfile>
        get() = profiles.sortedWith(
            compareByDescending<ConnectionProfile> { it.id == defaultProfileId }
                .thenByDescending { it.favorite }
                .thenByDescending { it.lastOpenedAt ?: "" }
                .thenBy { it.name.lowercase() },
        )

    /**
     * 剥离全部运行时凭据。任何持久化、任何对外发布的稳定快照都必须先经过这里，
     * 保证 token 既不在 DataStore，也不留在 Profile 列表/StateFlow 中。
     */
    fun sanitized(): ConnectionVault = copy(
        version = SCHEMA_VERSION,
        profiles = profiles.map { it.copy(token = null, credentialParamName = "token") },
    )

    fun upsertProfile(profile: ConnectionProfile): ConnectionVault {
        val existing = profiles.indexOfFirst { it.id == profile.id }
        return copy(profiles = if (existing < 0) profiles + profile else profiles.toMutableList().apply { this[existing] = profile })
    }

    fun removingProfile(id: String): ConnectionVault {
        val rest = profiles.filterNot { it.id == id }
        val newDefault = when {
            defaultProfileId != id -> defaultProfileId
            rest.isEmpty() -> null
            else -> rest.first().id
        }
        return copy(profiles = rest, defaultProfileId = newDefault)
    }

    fun settingDefault(id: String): ConnectionVault =
        if (profiles.any { it.id == id }) copy(defaultProfileId = id) else this
}
