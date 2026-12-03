package com.bbbond.dshapp.store

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bbbond.dshapp.TestSupport
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/// 真实 Keystore + 独立 DataStore：token 加密落库后重建仓库仍能解密复用，
/// 设备上不出现明文、地址变化不复用、clearToken 删除密文；旧文档无密文可正常加载。
/// 使用 cacheDir 独立文件，不触碰 AppDataStore 与其他测试的数据。
@RunWith(AndroidJUnit4::class)
class CredentialPersistenceInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val storeFile = File(context.cacheDir, "credential-${UUID.randomUUID()}.preferences_pb")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var dataStore: DataStore<Preferences>
    private val token = "s3cr3t+/=TOKEN"
    private val urlA = "https://dsh.example.com/ui/"
    private val expected = TokenUrl.assemble(urlA, "token", token)

    @Before
    fun setUp() {
        ProfileRepository.resetSingletonForTesting()
        TransientEntries.clear()
        dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { storeFile })
        storage().clear()
    }

    @After
    fun tearDown() {
        ProfileRepository.resetSingletonForTesting()
        TransientEntries.clear()
        scope.cancel()
        storeFile.delete()
        File(storeFile.parentFile, "${storeFile.name}.tmp").delete()
    }

    private fun storage() = DataStoreVaultStorage(context, dataStore, allowLegacyMigration = false)

    private fun profile(id: String, baseUrl: String = urlA) = ConnectionProfile(
        id = id, name = "设备-$id", baseUrl = baseUrl,
        webProfileId = "web-$id", allowPrivateHttp = false,
        createdAt = "2026-11-17T00:00:00Z", updatedAt = "2026-11-17T00:00:00Z",
    )

    private fun install(): ProfileRepository = ProfileRepository.installForTesting(context, dataStore)

    @Test
    fun savedToken_survivesRepositoryRebuild_andStaysEncryptedOnDevice() {
        val repo = install()
        val saved = repo.saveProfile(profile("a"), makeDefault = true, newToken = token)
        assertNotNull(saved)
        assertNull("StateFlow 不得有明文 token", saved!!.token)
        assertTrue(repo.hasSavedToken("a"))
        assertEquals(expected, repo.savedEntryUrl("a"))
        assertFalse("私有目录不得出现 token 明文", TestSupport.privateFilesContain(token))

        // 重建仓库（等价进程重启）：仅依赖 DataStore 文档 + Keystore 解出可用入口。
        ProfileRepository.resetSingletonForTesting()
        val restarted = install()
        assertEquals(expected, restarted.savedEntryUrl("a"))
        assertTrue(restarted.hasSavedToken("a"))
        assertNull(restarted.profiles.single().token)
        assertFalse("重启读取后仍无明文", TestSupport.privateFilesContain(token))
    }

    @Test
    fun changedAddress_doesNotReuseSavedToken() {
        val repo = install()
        repo.saveProfile(profile("a"), makeDefault = true, newToken = token)
        repo.saveProfile(profile("a", "https://dsh.example.com/other/"), makeDefault = false)
        assertFalse(repo.hasSavedToken("a"))
        assertNull(repo.savedEntryUrl("a"))

        ProfileRepository.resetSingletonForTesting()
        val restarted = install()
        assertFalse("重启后也不能复用旧地址的凭据", restarted.hasSavedToken("a"))
        assertNull(restarted.savedEntryUrl("a"))
    }

    @Test
    fun clearToken_removesOnlyCredential() {
        val repo = install()
        repo.saveProfile(profile("a"), makeDefault = true, newToken = token)
        assertTrue(repo.clearToken("a"))
        assertFalse(repo.hasSavedToken("a"))
        assertNull(repo.savedEntryUrl("a"))
        assertEquals("Profile 仍在", listOf("a"), repo.profiles.map { it.id })

        ProfileRepository.resetSingletonForTesting()
        val restarted = install()
        assertFalse(restarted.hasSavedToken("a"))
    }

    @Test
    fun legacyDocumentWithoutCredential_loadsAndReportsNoToken() {
        storage().seedProfilesForTesting(
            ConnectionVault.empty.upsertProfile(profile("old")).settingDefault("old"),
        )
        val repo = install()
        assertEquals(listOf("old"), repo.profiles.map { it.id })
        assertFalse(repo.hasSavedToken("old"))
        assertNull(repo.savedEntryUrl("old"))
        assertNull(repo.lastLoadError)
    }
}