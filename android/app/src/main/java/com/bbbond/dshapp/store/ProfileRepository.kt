package com.bbbond.dshapp.store

import com.bbbond.dshapp.R
import com.bbbond.dshapp.remoteupdate.RemoteUpdateProfile
import com.bbbond.dshapp.web.CleartextGate
import com.bbbond.dshapp.localization.AppStrings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.bbbond.dshapp.crypto.VaultCipher
import com.bbbond.dshapp.crypto.VaultCrypto
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.token.CredentialDecision
import com.bbbond.dshapp.token.NavigationPolicy
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import com.bbbond.dshapp.token.ScannedConnection
import com.bbbond.dshapp.token.UrlNormalizer
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.util.UUID

/**
 * Profile 仓库：内存镜像 + 持久化 + 一次启动令牌的生命周期协调。
 *
 * 核心契约：
 * - 单线程（主线程）顺序写：mutate 在内存副本上应用 → 持久化 → 成功后才发布新 StateFlow 值；
 * - 持久化失败：内存与 StateFlow 不变（不吞错、不用内存假象覆盖真实状态），错误经 [lastWriteError] 上报；
 * - 对外发布的 Profile/StateFlow 永远没有明文 token；token 只以 Keystore 密文（[StoredProfile.encryptedCredential]）
 *   与元数据在同一文档里提交，且密文绑定 profileId / 规范化 baseUrl / 参数名；
 * - 地址完全一致时可直接保留旧密文；显式续用仅限同源，并会按新地址重新加密；删除 Profile 同时删密文；
 * - 编辑/重新绑定/删除成功后清理该 Profile 的 [TransientEntries]；
 * - 旧库迁移失败：旧文件保留、现有数据不被覆盖，[lastLoadError]/[lastMigrationIssue] 持续报告。
 */
class ProfileRepository private constructor(
    private val storage: VaultStorage?,
    private val cipher: VaultCipher = VaultCrypto,
) {

    /** 最近一次致命加载错误（旧库是唯一数据源且不可读）；读取失败时禁止修改库。 */
    var lastLoadError: VaultException? = null
        private set

    /** 最近一次非致命迁移问题（旧文件损坏但新数据可用、旧文件删除失败等），UI 继续展示。 */
    var lastMigrationIssue: MigrationIssue? = null
        private set

    /** 当前持久化文档（含密文）；只在内存中使用，绝不整体对外发布。 */
    @Volatile
    private var document: StoredVault? = loadDocument()

    private val _state = MutableStateFlow(publishable())
    val state: StateFlow<ConnectionVault> = _state

    /**
     * 每次落盘提交（含只清除/替换密文、发布值 Equal 因而 [state] 不发射的提交）递增。
     * 供首页发现凭据变化后丢弃远程更新蓝点；不包含任何凭据内容。
     */
    private val _vaultRevision = MutableStateFlow(0L)
    val vaultRevision: StateFlow<Long> = _vaultRevision

    // Only connection changes invalidate queued work. A revoke/regrant pair also
    // advances the generation when StateFlow conflates both writes.
    private var nextGeneration = 0L
    @Volatile
    private var targets = emptyMap<String, Pair<StoredProfile, RemoteUpdateProfile>>()

    private fun publishTargets(vault: StoredVault?) {
        targets = vault?.profiles.orEmpty().filter {
            it.encryptedCredential != null && CleartextGate.allowed(it.baseUrl, it.allowPrivateHttp)
        }.associate { stored ->
            val previous = targets[stored.id]
            val profile = previous?.takeIf { (old, _) ->
                old.baseUrl == stored.baseUrl && old.allowPrivateHttp == stored.allowPrivateHttp &&
                    old.encryptedCredential == stored.encryptedCredential
            }?.second ?: RemoteUpdateProfile(
                stored.id, stored.baseUrl, stored.allowPrivateHttp, ++nextGeneration,
            )
            stored.id to (stored to profile)
        }
    }

    internal fun updateProfiles() = targets.values.map { it.second }

    internal fun isCurrent(profile: RemoteUpdateProfile) = targets[profile.id]?.second == profile

    internal fun updateToken(profile: RemoteUpdateProfile): String? {
        val (stored, snapshot) = targets[profile.id] ?: return null
        if (snapshot != profile || !CleartextGate.allowed(stored.baseUrl, stored.allowPrivateHttp)) return null
        return cipher.openCredentialToken(stored)?.takeIf { isCurrent(snapshot) }
    }

    init {
        publishTargets(document)
        // 加载阶段可能已完成一次性旧库迁移，这里保留其非致命问题供 UI 展示。
        lastMigrationIssue = storage?.latestMigrationIssue()
    }

    /** 最近一次保存失败错误（UI 以 snackbar/dialog 呈现“保存失败”），每次 mutate 前清空。 */
    var lastWriteError: VaultException? = null
        private set

    private fun loadDocument(): StoredVault? = try {
        storage?.load()
    } catch (e: VaultException) {
        lastLoadError = e
        null
    }

    private fun publishable(): ConnectionVault =
        document?.toVault()?.normalizedForStorage() ?: ConnectionVault.empty

    val profiles: List<ConnectionProfile> get() = _state.value.profiles
    val defaultProfile: ConnectionProfile? get() = _state.value.defaultProfile

    /** 在副本上应用变更并持久化；成功返回新 vault 并发布，失败返回 null 且不发布。 */
    @Synchronized
    private fun mutate(action: (ConnectionVault) -> ConnectionVault): ConnectionVault? {
        lastWriteError = null
        if (lastLoadError != null) {
            lastWriteError = VaultException.WriteFailed(IllegalStateException(AppStrings.get(R.string.profile_repository_could_not_read_existing_data)))
            return null
        }
        val nextVault = action(_state.value).normalizedForStorage()
        // 元数据与未改动的密文一起提交；地址变化的 Profile 由 toStored 丢弃旧密文。
        return commit(nextVault.toStored(document ?: StoredVault()))
    }

    /** 落盘成功后才替换内存文档并发布；公开值永远剥离 token。 */
    private fun commit(next: StoredVault): ConnectionVault? {
        try {
            storage?.save(next)
        } catch (e: VaultException) {
            lastWriteError = e
            return null
        }
        publishTargets(next)
        document = next
        val published = next.toVault().normalizedForStorage()
        _state.value = published
        _vaultRevision.value = _vaultRevision.value + 1
        return published
    }

    private fun mutateProfile(action: (ConnectionVault) -> ConnectionVault, id: String): ConnectionProfile? {
        val next = mutate(action) ?: return null
        TransientEntries.clear(id)
        return next.profiles.firstOrNull { it.id == id }
    }

    /** 保存（新增或更新）。updatedAt 刷新；绑定/编辑用。成功返回已保存 profile，失败 null。 */
    fun upsert(profile: ConnectionProfile): ConnectionProfile? {
        val now = Instant.now().toString()
        return mutateProfile(
            { it.upsertProfile(profile.copy(updatedAt = now)) },
            profile.id,
        )
    }

    /**
     * 保存元数据与（可选）新 token，两者同一文档提交。
     *
     * [newToken] 为 null/空白时保留现有密文（前提：地址完全一致；地址变了旧密文自动丢弃）；
     * 非空时用 Keystore 加密替换。加密或落盘失败都返回 null 且不改变任何已发布状态。
     */
    fun saveProfile(
        profile: ConnectionProfile,
        makeDefault: Boolean,
        newToken: String? = null,
    ): ConnectionProfile? = saveProfile(
        profile,
        makeDefault,
        credential = newToken?.takeIf { it.isNotBlank() }?.let { CredentialDecision.Replace(it) }
            ?: CredentialDecision.None,
    )

    /** 绑定页的保存：连接、默认项和凭据在同一次提交中生效。 */
    @Synchronized
    internal fun saveProfile(
        profile: ConnectionProfile,
        makeDefault: Boolean,
        credential: CredentialDecision,
    ): ConnectionProfile? {
        lastWriteError = null
        if (lastLoadError != null) {
            lastWriteError = VaultException.WriteFailed(IllegalStateException(AppStrings.get(R.string.profile_repository_could_not_read_existing_data)))
            return null
        }
        val now = Instant.now().toString()
        val current = _state.value
        var next = current.upsertProfile(profile.copy(updatedAt = now, token = null))
        next = next.copy(
            defaultProfileId = when {
                makeDefault -> profile.id
                current.defaultProfileId == profile.id -> null
                else -> current.defaultProfileId
            }
        )
        val previousDocument = document ?: StoredVault()
        val nextDocument = next.normalizedForStorage().toStored(previousDocument)
        val savedDocument = try {
            val destination = nextDocument.profiles.first { it.id == profile.id }.baseUrl
            val token = when (credential) {
                is CredentialDecision.Replace -> credential.token
                CredentialDecision.KeepSaved -> tokenForUpdatedAddress(
                    previousDocument.profiles.firstOrNull { it.id == profile.id }, destination,
                )
                CredentialDecision.None, CredentialDecision.ClearSaved -> null
            }
            when {
                credential == CredentialDecision.ClearSaved -> nextDocument.withCredential(profile.id, null)
                token == null -> nextDocument
                else -> {
                    if (TokenUrl.containsTokenInPathOrQuery(destination, token)) {
                        throw VaultException.CredentialInAddress()
                    }
                    val sealed = cipher.sealCredential(
                        profile.copy(baseUrl = destination, credentialParamName = TokenUrl.CREDENTIAL_PARAM),
                        token,
                    )
                    nextDocument.withCredential(profile.id, sealed)
                }
            }
        } catch (e: VaultException) {
            lastWriteError = e
            return null
        }
        val published = commit(savedDocument) ?: return null
        TransientEntries.clear(profile.id)
        return published.profiles.firstOrNull { it.id == profile.id }
    }

    /** 地址相同时可保留原密文。同源改址须先解密，失败则取消整次保存。 */
    private fun tokenForUpdatedAddress(previous: StoredProfile?, destination: String): String? {
        if (previous?.encryptedCredential == null) throw VaultException.DecryptFailed(null)
        if (previous.baseUrl == destination) return null
        if (!NavigationPolicy.sameOrigin(previous.baseUrl, destination)) {
            throw VaultException.WriteFailed(IllegalStateException(AppStrings.get(R.string.profile_repository_the_saved_token_can_only_be_reused)))
        }
        return cipher.openCredentialToken(previous) ?: throw VaultException.DecryptFailed(null)
    }

    /**
     * 解密保存的启动入口 URL（拼接 token）；未保存 token 返回 null。
     * 密文损坏、密钥不可用或与当前 baseUrl 绑定不符时抛 [VaultException.DecryptFailed]。
     */
    fun savedEntryUrl(id: String): String? {
        val profile = document?.profiles?.firstOrNull { it.id == id } ?: return null
        val token = cipher.openCredentialToken(profile) ?: return null
        return TokenUrl.assemble(profile.baseUrl, TokenUrl.CREDENTIAL_PARAM, token)
    }

    /** 是否保存过 token；不解密、不返回任何凭据。 */
    fun hasSavedToken(id: String): Boolean =
        document?.profiles?.firstOrNull { it.id == id }?.encryptedCredential != null

    /** Scan saves a configuration only; it never opens a page, selects a default or grants HTTP consent. */
    @Synchronized
    fun importScannedConnection(raw: String): ScannedConnectionResult {
        lastWriteError = null
        if (lastLoadError != null) return ScannedConnectionResult.SaveFailed
        val scanned = ScannedConnection.parse(raw) ?: return ScannedConnectionResult.InvalidCode
        val destination = URI(scanned.baseUrl)
        try {
            val existing = document?.profiles?.firstOrNull { stored ->
                if (!NavigationPolicy.sameOrigin(stored.baseUrl, scanned.baseUrl)) return@firstOrNull false
                val previous = URI(stored.baseUrl)
                previous.rawPath == destination.rawPath && previous.rawQuery == destination.rawQuery &&
                    cipher.openCredentialToken(stored) == scanned.token
            }
            if (existing != null) {
                profiles.firstOrNull { it.id == existing.id }?.let {
                    return ScannedConnectionResult.Saved(it, created = false)
                }
            }
        } catch (e: VaultException) {
            lastWriteError = e
            return ScannedConnectionResult.SaveFailed
        }
        val now = Instant.now().toString()
        val id = newProfileId()
        val profile = ConnectionProfile(
            id = id, name = ScannedConnection.defaultName(id), baseUrl = scanned.baseUrl,
            createdAt = now, updatedAt = now,
        )
        val saved = saveProfile(profile, makeDefault = false, credential = CredentialDecision.Replace(scanned.token))
            ?: return ScannedConnectionResult.SaveFailed
        return ScannedConnectionResult.Saved(saved, created = true)
    }

    /** 删除已保存 token（保留 Profile）。没有可删密文时也视为成功。 */
    @Synchronized
    fun clearToken(id: String): Boolean {
        val current = document ?: return false
        if (current.profiles.none { it.id == id }) return false
        if (current.profiles.first { it.id == id }.encryptedCredential == null) return true
        return commit(current.withCredential(id, null)) != null
    }

    /** 删除配置。默认转移规则在 [ConnectionVault.removingProfile] 内实现。 */
    fun remove(id: String): Boolean {
        val removed = mutate({ it.removingProfile(id) }) != null
        if (removed) TransientEntries.clear(id)
        return removed
    }

    fun setDefault(id: String): Boolean {
        if (_state.value.profiles.none { it.id == id }) return false
        return mutate({ it.settingDefault(id) }) != null
    }

    fun toggleFavorite(id: String): Boolean = mutate({ vault ->
        val current = vault.profiles.firstOrNull { it.id == id } ?: return@mutate vault
        vault.upsertProfile(current.copy(favorite = !current.favorite))
    }) != null

    fun markOpened(id: String): Boolean = mutate({ vault ->
        val current = vault.profiles.firstOrNull { it.id == id } ?: return@mutate vault
        vault.upsertProfile(current.copy(lastOpenedAt = Instant.now().toString()))
    }) != null

    fun markInvalid(id: String) {
        updateStatus(id, ProfileStatus.invalid)
    }

    fun markOk(id: String) {
        updateStatus(id, ProfileStatus.ok)
    }

    /**
     * 重新绑定：更新地址与参数名，状态回 ok。不接收新 token ——
     * 地址变化时旧密文随地址绑定失效被丢弃；新 token 由 [saveProfile] 写入。
     */
    fun rebind(id: String, baseUrl: String, credentialParamName: String?): ConnectionProfile? = mutateProfile(
        { vault ->
            val current = vault.profiles.firstOrNull { it.id == id } ?: return@mutateProfile vault
            vault.upsertProfile(
                current.copy(
                    baseUrl = baseUrl,
                    credentialParamName = credentialParamName ?: current.credentialParamName,
                    status = ProfileStatus.ok,
                )
            )
        },
        id,
    )

    private fun updateStatus(id: String, status: ProfileStatus) {
        mutateProfile({ vault ->
            val current = vault.profiles.firstOrNull { it.id == id } ?: return@mutateProfile vault
            vault.upsertProfile(current.copy(status = status))
        }, id)
    }

    /**
     * 用户确认放弃本地数据（旧库损坏/解密失败后）：写入空库并删除旧 AES 文件。
     * 仅应在上层弹窗确认后调用；不是常规业务路径。
     */
    @Synchronized
    fun resetVaultAfterUserConfirmed(): Boolean {
        try {
            storage?.save(StoredVault())
            storage?.clearLegacy()
        } catch (e: Exception) {
            // 存储本身损坏时 save 会先读后写而失败；用户已确认放弃数据，允许删除后重建。
            try {
                storage?.clear()
                storage?.save(StoredVault())
            } catch (e2: Exception) {
                lastWriteError = VaultException.WriteFailed(e2)
                return false
            }
        }
        TransientEntries.clear()
        lastLoadError = null
        lastMigrationIssue = storage?.latestMigrationIssue()
        publishTargets(null)
        document = StoredVault()
        _state.value = ConnectionVault.empty
        _vaultRevision.value = _vaultRevision.value + 1
        return true
    }

    @Synchronized
    fun reload(): Boolean {
        lastLoadError = null
        val loaded = loadDocument()
        lastMigrationIssue = storage?.latestMigrationIssue()
        publishTargets(loaded)
        document = loaded
        _state.value = publishable()
        _vaultRevision.value = _vaultRevision.value + 1
        return lastLoadError == null
    }

    fun clearDefault(): Boolean = mutate { it.copy(defaultProfileId = null) } != null

    fun newProfileId(): String = UUID.randomUUID().toString()

    companion object {
        @Volatile
        private var instance: ProfileRepository? = null

        fun get(context: Context): ProfileRepository =
            instance ?: synchronized(this) {
                instance ?: ProfileRepository(DataStoreVaultStorage(context.applicationContext)).also { instance = it }
            }

        /** 测试用：注入存储后端（与可选密码实现）的纯内存实例。 */
        internal fun forTesting(
            storage: VaultStorage?,
            cipher: VaultCipher = VaultCrypto,
        ): ProfileRepository = ProfileRepository(storage, cipher)

        /** 仅仪器测试用：重置单例，下一次 get(context) 重新从磁盘 load。 */
        fun resetSingletonForTesting() {
            synchronized(this) { instance = null }
        }

        /** 仅仪器测试用：用给定 DataStore 构造仓库并替换单例（隔离测试数据）。 */
        fun installForTesting(
            context: Context,
            dataStore: DataStore<Preferences>,
            migrateLegacy: Boolean = false,
        ): ProfileRepository {
            val repo = ProfileRepository(
                DataStoreVaultStorage(context.applicationContext, dataStore, allowLegacyMigration = migrateLegacy)
            )
            synchronized(this) { instance = repo }
            return repo
        }

        /**
         * 仅仪器测试用：清空 DataStore 文档与旧 AES 文件后播种 Profile。
         *
         * [tokens] 中的 token 会被加密后随元数据一起播种，用于验证“重启仓库后仍能解密复用”；
         * 需要本次启动的一次性入口时，另用 `TransientEntries.put(id, url)`。
         */
        fun seedForTesting(
            context: Context,
            vault: ConnectionVault,
            tokens: Map<String, String> = emptyMap(),
            dataStore: DataStore<Preferences> = AppDataStore.get(context),
        ) {
            val storage = DataStoreVaultStorage(context.applicationContext, dataStore, allowLegacyMigration = false)
            storage.clear()
            storage.seedProfilesForTesting(vault, tokens)
            TransientEntries.clear()
            resetSingletonForTesting()
        }

        /** 仅仪器测试用：清空 DataStore、旧 AES 文件、一次性入口并重置单例。 */
        fun clearAllForTesting(
            context: Context,
            dataStore: DataStore<Preferences> = AppDataStore.get(context),
        ) {
            DataStoreVaultStorage(context.applicationContext, dataStore, allowLegacyMigration = false).clear()
            VaultStore.clear(context.applicationContext)
            TransientEntries.clear()
            resetSingletonForTesting()
        }
    }
}
