package com.bbbond.dshapp.store

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.model.ProfileStatus
import com.bbbond.dshapp.token.TransientEntries
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 存储契约：CRUD、默认转移、保存成功才发布、失败不覆盖、token 不进入发布值/落盘值、
/// 重绑不再接收 token（由 UI 写 TransientEntries 并清理旧值）。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ProfileRepositoryTest {
    private fun profile(id: String, name: String = "配置-$id", token: String? = null) = ConnectionProfile(
        id = id, name = name, baseUrl = "https://dsh.example.com/ui/",
        webProfileId = "web-$id", token = token,
        createdAt = "2026-11-17T00:00:00Z", updatedAt = "2026-11-17T00:00:00Z",
    )

    private fun repo(storage: VaultStorage) = ProfileRepository.forTesting(storage)

    @After
    fun clearTransient() = TransientEntries.clear()

    @Test
    fun upsertAddsAndPublishesOnlyAfterPersist() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        val saved = r.upsert(profile("a"))
        assertNotNull(saved)
        assertEquals(1, r.state.value.profiles.size)
        assertEquals(1, storage.saveCount)
        assertEquals(r.state.value, storage.stored) // 发布值 == 落盘值
        assertEquals("web-a", saved!!.webProfileId)
    }

    @Test
    fun tokenIsStrippedBeforePublishAndPersist() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        TransientEntries.put("a", "https://dsh.example.com/ui/?token=secret")
        val saved = r.upsert(profile("a", token = "secret"))
        assertNull("发布值不得携带 token", saved!!.token)
        assertNull(r.profiles.single().token)
        assertNull(storage.stored!!.profiles.single().token)
        assertFalse(VaultCodec.encode(storage.stored!!).contains("secret"))
    }

    @Test
    fun failedSaveDoesNotPublishOrOverwrite() {
        val storage = InMemoryVaultStorage(initial = ConnectionVault.empty.upsertProfile(profile("a")))
        val r = repo(storage)
        val before = r.state.value
        storage.failSaves = true
        val result = r.upsert(profile("b"))
        assertNull("保存失败必须返回 null", result)
        assertEquals("失败后内存不得变化", before, r.state.value)
        assertEquals("失败后磁盘不得被覆盖", before, storage.stored)
        assertNotNull("失败必须带出错误", r.lastWriteError)
        assertTrue(r.lastWriteError is VaultException.WriteFailed)
    }

    @Test
    fun removeDefaultTransfersToFirstRemaining() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty
                .upsertProfile(profile("a"))
                .upsertProfile(profile("b"))
                .settingDefault("b")
        )
        val r = repo(storage)
        assertTrue(r.remove("b"))
        assertEquals("a", r.state.value.defaultProfileId)
        assertEquals(listOf("a"), r.state.value.profiles.map { it.id })
    }

    @Test
    fun removeLastClearsDefaultToEmptyList() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty.upsertProfile(profile("only")).settingDefault("only")
        )
        val r = repo(storage)
        assertTrue(r.remove("only"))
        assertTrue(r.state.value.profiles.isEmpty())
        assertNull(r.state.value.defaultProfileId)
    }

    @Test
    fun failedRemoveKeepsVault() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty.upsertProfile(profile("a")).settingDefault("a")
        )
        val r = repo(storage)
        storage.failSaves = true
        assertFalse(r.remove("a"))
        assertEquals(1, r.state.value.profiles.size)
        assertEquals("a", r.state.value.defaultProfileId)
    }

    @Test
    fun setDefaultMovesMarker() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty.upsertProfile(profile("a")).upsertProfile(profile("b"))
        )
        val r = repo(storage)
        assertTrue(r.setDefault("b"))
        assertEquals("b", r.state.value.defaultProfileId)
        assertTrue(r.setDefault("a"))
        assertEquals("a", r.state.value.defaultProfileId)
        assertFalse(r.setDefault("missing"))
        assertEquals("a", r.state.value.defaultProfileId)
    }

    @Test
    fun rebindUpdatesBaseUrlAndClearsTransientToken() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty.upsertProfile(profile("a")).settingDefault("a")
        )
        val r = repo(storage)
        r.markInvalid("a")
        assertEquals(ProfileStatus.invalid, r.state.value.profiles.single().status)
        TransientEntries.put("a", "https://old.example.com/ui/?token=OLD")

        val rebound = r.rebind("a", "https://new.example.com/ui/", "token")
        assertNotNull(rebound)
        val stored = storage.stored!!.profiles.single()
        assertEquals("https://new.example.com/ui/", stored.baseUrl)
        assertEquals(ProfileStatus.ok, stored.status)
        assertEquals("a", r.state.value.defaultProfileId) // 名称与默认标记不变
        assertNull("重绑不得把 token 写入发布值", stored.token)
        assertNull("旧一次性入口必须清除", TransientEntries.peek("a"))
        assertFalse(VaultCodec.encode(storage.stored!!).contains("OLD"))
    }

    @Test
    fun failedRebindKeepsOldBaseUrl() {
        val storage = InMemoryVaultStorage(
            ConnectionVault.empty.upsertProfile(profile("a"))
        )
        val r = repo(storage)
        storage.failSaves = true
        assertNull(r.rebind("a", "https://x.example.com/", "token"))
        assertEquals("https://dsh.example.com/ui/", storage.stored!!.profiles.single().baseUrl)
    }

    @Test
    fun decryptFailureIsVisibleAndKeepsCiphertext() {
        val storage = InMemoryVaultStorage(
            initial = ConnectionVault.empty.upsertProfile(profile("a"))
        )
        storage.failLoads = VaultException.DecryptFailed(null)
        val r = repo(storage)
        assertNotNull("解密失败必须带出错误", r.lastLoadError)
        assertTrue(r.lastLoadError is VaultException.DecryptFailed)
        assertEquals("密文未被清掉", 1, storage.stored?.profiles?.size ?: -1)
        assertTrue(r.resetVaultAfterUserConfirmed())
        assertTrue(storage.stored!!.profiles.isEmpty())
        assertNull(r.lastLoadError)
        assertTrue(r.state.value.profiles.isEmpty())
    }

    @Test
    fun loadFailureBlocksMutationsUntilReload() {
        val storage = InMemoryVaultStorage(initial = ConnectionVault.empty.upsertProfile(profile("a")))
        storage.failLoads = VaultException.Corrupted(null)
        val r = repo(storage)
        assertNull(r.upsert(profile("b")))
        assertNotNull(r.lastWriteError)
        assertEquals(0, r.profiles.size)
    }

    @Test
    fun saveProfileSetsDefaultAtomically() {
        val storage = InMemoryVaultStorage(ConnectionVault.empty.upsertProfile(profile("a")).settingDefault("a"))
        val r = repo(storage)
        val saved = r.saveProfile(profile("b"), makeDefault = true)
        assertEquals("b", saved?.id)
        assertEquals("b", r.state.value.defaultProfileId)
        assertEquals("b", storage.stored!!.defaultProfileId)
    }

    @Test
    fun failedSaveProfileKeepsDefaultUnchanged() {
        val storage = InMemoryVaultStorage(ConnectionVault.empty.upsertProfile(profile("a")).settingDefault("a"))
        val r = repo(storage)
        storage.failSaves = true
        assertNull(r.saveProfile(profile("b"), makeDefault = true))
        assertEquals("a", r.state.value.defaultProfileId)
        assertEquals("a", storage.stored!!.defaultProfileId)
    }

    @Test
    fun savingExistingProfileWithoutDefaultClearsDefault() {
        val storage = InMemoryVaultStorage(ConnectionVault.empty.upsertProfile(profile("a")).settingDefault("a"))
        val r = repo(storage)
        assertNotNull(r.saveProfile(profile("a"), makeDefault = false))
        assertNull("取消默认必须落盘", r.state.value.defaultProfileId)
        assertNull(storage.stored!!.defaultProfileId)
    }

    @Test
    fun favoriteAndLastOpenedPersisted() {
        val storage = InMemoryVaultStorage(ConnectionVault.empty.upsertProfile(profile("a")))
        val r = repo(storage)
        assertTrue(r.toggleFavorite("a"))
        assertTrue(r.markOpened("a"))
        assertTrue(storage.stored!!.profiles.single().favorite)
        assertNotNull(storage.stored!!.profiles.single().lastOpenedAt)
    }

    @Test
    fun newProfileIdIsUnique() {
        val r = repo(InMemoryVaultStorage())
        val ids = (1..50).map { r.newProfileId() }.toSet()
        assertEquals(50, ids.size)
        assertNotEquals("", ids.first())
    }
}