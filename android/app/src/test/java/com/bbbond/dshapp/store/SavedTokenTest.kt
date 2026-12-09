package com.bbbond.dshapp.store

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

import com.bbbond.dshapp.crypto.VaultCipher
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.token.CredentialDecision
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.TransientEntries
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 保存 token 的存储契约：密文随元数据落库、重建仓库仍可解密、明文不出现 secret、
/// 地址变化不复用、替换/清理失败不改变已发布状态。
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class SavedTokenTest {
    private val token = "s3cr3t+/=TOKEN"
    private val urlA = "https://dsh.example.com/ui/"
    private val urlB = "https://dsh.example.com/other/"
    private val originB = "https://other.example.com/ui/"
    private val expectedA = TokenUrl.assemble(urlA, "token", token)

    private fun profile(id: String, baseUrl: String = urlA) = ConnectionProfile(
        id = id, name = "配置-$id", baseUrl = baseUrl,
        webProfileId = "web-$id",
        createdAt = "2026-11-17T00:00:00Z", updatedAt = "2026-11-17T00:00:00Z",
    )

    private fun repo(storage: VaultStorage, cipher: VaultCipher = TestCipher()) =
        ProfileRepository.forTesting(storage, cipher)

    private fun keyedRepo(cipher: TestCipher, storage: VaultStorage = InMemoryVaultStorage()) = repo(storage, cipher)

    @After
    fun clearTransient() = TransientEntries.clear()

    @Test
    fun savedToken_decryptsAfterRepositoryRebuild() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val first = repo(storage, cipher)
        assertNotNull(first.saveProfile(profile("a"), makeDefault = true, newToken = token))

        assertEquals("StateFlow 中不得有明文 token", null, first.profiles.single().token)
        assertEquals("元数据与密文必须在同一次保存中提交", 1, storage.saveCount)
        assertTrue(first.hasSavedToken("a"))
        assertEquals(expectedA, first.savedEntryUrl("a"))

        // 模拟进程重启：同一落盘文档重新构造仓库，Keystore（测试用本地 AES）密钥仍可解密。
        val restarted = repo(storage, cipher)
        assertEquals("重启后仍可复用保存的入口", expectedA, restarted.savedEntryUrl("a"))
        assertTrue(restarted.hasSavedToken("a"))
        assertNull(restarted.profiles.single().token)
    }

    @Test
    fun persistedDocument_containsCiphertextButNoPlaintextSecret() {
        val storage = InMemoryVaultStorage()
        val r = keyedRepo(TestCipher(), storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)

        val document = requireNotNull(storage.document)
        val encrypted = requireNotNull(document.profiles.single().encryptedCredential)
        assertFalse("密文里不能出现明文 token", encrypted.contains(token))
        assertFalse("落盘 JSON 不得包含明文 token", StoredVaultCodec.encode(document).contains(token))
        assertFalse("StoredProfile.toString 不得泄露凭据", document.profiles.single().toString().contains(token))
        assertTrue("凭据必须是 Base64 密文 envelope", encrypted.matches(Regex("^[A-Za-z0-9+/]+=*$")))
    }

    @Test
    fun nullOrBlankToken_keepsExistingWhenAddressIdentical() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val r = repo(storage, cipher)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)

        assertNotNull(r.saveProfile(profile("a").copy(name = "改名"), makeDefault = false))
        assertEquals("null 保留旧 token", expectedA, r.savedEntryUrl("a"))

        assertNotNull(r.saveProfile(profile("a"), makeDefault = false, newToken = "   "))
        assertEquals("空白字符串保留旧 token", expectedA, r.savedEntryUrl("a"))
    }

    @Test
    fun newToken_replacesOldCiphertext() {
        val r = keyedRepo(TestCipher())
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        val replacement = "NEW-TOKEN-2"
        r.saveProfile(profile("a"), makeDefault = false, newToken = replacement)
        assertEquals(TokenUrl.assemble(urlA, "token", replacement), r.savedEntryUrl("a"))
    }

    @Test
    fun changedPathOrOrigin_dropsOldCredential() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)

        r.saveProfile(profile("a", urlB), makeDefault = false, newToken = null)
        assertFalse("换 path 不得复用旧 token", r.hasSavedToken("a"))
        assertNull(r.savedEntryUrl("a"))
        assertNull(storage.document!!.profiles.single().encryptedCredential)

        r.saveProfile(profile("a"), makeDefault = false, newToken = token)
        r.rebind("a", originB, "token")
        assertFalse("重绑换 origin 不得复用旧 token", r.hasSavedToken("a"))
        assertNull(r.savedEntryUrl("a"))
    }

    @Test
    fun keepSavedAtNewPath_rebindsCredentialToNewAddress() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val r = repo(storage, cipher)
        assertNotNull(r.saveProfile(profile("a"), makeDefault = true, newToken = token))

        assertNotNull(r.saveProfile(profile("a", urlB), makeDefault = true, credential = CredentialDecision.KeepSaved))

        val restarted = repo(storage, cipher)
        assertEquals(urlB, restarted.profiles.single().baseUrl)
        assertEquals(TokenUrl.assemble(urlB, "token", token), restarted.savedEntryUrl("a"))
    }

    @Test
    fun keepSavedAtNewPath_decryptionFailurePreservesOriginalDocument() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val r = repo(storage, cipher)
        assertNotNull(r.saveProfile(profile("a"), makeDefault = true, newToken = token))
        val before = r.state.value
        val originalDocument = storage.document

        cipher.failDecryption = true
        assertNull(r.saveProfile(profile("a", urlB), makeDefault = false, credential = CredentialDecision.KeepSaved))
        assertTrue(r.lastWriteError is VaultException.DecryptFailed)
        assertEquals(before, r.state.value)
        assertEquals(originalDocument, storage.document)
        assertEquals(1, storage.saveCount)

        cipher.failDecryption = false
        assertEquals(expectedA, repo(storage, cipher).savedEntryUrl("a"))
    }

    @Test
    fun saveAndClearCredential_commitsBothChangesTogether() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val r = repo(storage, cipher)
        assertNotNull(r.saveProfile(profile("a"), makeDefault = true, newToken = token))
        val updated = profile("a").copy(name = "新名字")
        val before = r.state.value
        val originalDocument = storage.document

        storage.failSaves = true
        assertNull(r.saveProfile(updated, makeDefault = false, credential = CredentialDecision.ClearSaved))
        assertEquals(before, r.state.value)
        assertEquals(originalDocument, storage.document)
        assertEquals(expectedA, r.savedEntryUrl("a"))

        storage.failSaves = false
        assertNotNull(r.saveProfile(updated, makeDefault = false, credential = CredentialDecision.ClearSaved))
        assertEquals(2, storage.saveCount)
        val restarted = repo(storage, cipher)
        assertEquals("新名字", restarted.profiles.single().name)
        assertNull(restarted.defaultProfile)
        assertNull(restarted.savedEntryUrl("a"))
    }

    @Test
    fun encryptionFailure_doesNotChangePublishedStateOrOldCredential() {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val r = repo(storage, cipher)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        val before = r.state.value

        cipher.failNext = true
        assertNull("加密失败必须返回 null", r.saveProfile(profile("a").copy(name = "新名字"), false, "NEW-TOKEN"))
        assertEquals("失败后状态不得变化", before, r.state.value)
        assertTrue(r.lastWriteError is VaultException.WriteFailed)
        assertEquals("旧 token 仍可用", expectedA, r.savedEntryUrl("a"))
        assertEquals("旧密文未被覆盖", r.profiles.single().name, before.profiles.single().name)
    }

    @Test
    fun persistFailure_keepsOldCredentialAndState() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        val before = r.state.value

        storage.failSaves = true
        assertNull(r.saveProfile(profile("a").copy(name = "新名字"), false, "NEW-TOKEN"))
        assertEquals(before, r.state.value)
        assertEquals(expectedA, r.savedEntryUrl("a"))
        assertEquals("旧密文保留", "配置-a", storage.document!!.profiles.single().name)
    }

    @Test
    fun clearToken_removesCiphertext_andKeepsProfile() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)

        assertTrue(r.clearToken("a"))
        assertFalse(r.hasSavedToken("a"))
        assertNull(r.savedEntryUrl("a"))
        assertEquals("Profile 本身保留", listOf("a"), r.profiles.map { it.id })
        assertNull(storage.document!!.profiles.single().encryptedCredential)
        assertTrue("重复清理视为成功", r.clearToken("a"))
        assertFalse("未知 Profile 返回 false", r.clearToken("missing"))
    }

    @Test
    fun clearTokenFailure_reportsAndKeepsCiphertext() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)

        storage.failSaves = true
        assertFalse(r.clearToken("a"))
        assertNotNull(r.lastWriteError)
        assertTrue(r.hasSavedToken("a"))
        assertEquals(expectedA, r.savedEntryUrl("a"))
    }

    @Test
    fun removingProfile_deletesCiphertext() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        assertTrue(r.remove("a"))
        assertFalse(r.hasSavedToken("a"))
        assertNull(r.savedEntryUrl("a"))
        assertTrue(storage.document!!.profiles.isEmpty())
        assertFalse(StoredVaultCodec.encode(storage.document!!).contains(token))
    }

    @Test
    fun legacyDocumentWithoutCredential_loadsNormally() {
        val legacy = ConnectionVault.empty.upsertProfile(profile("old")).settingDefault("old")
        val storage = InMemoryVaultStorage(initial = legacy)
        val r = repo(storage)

        assertEquals("旧数据正常加载", listOf("old"), r.profiles.map { it.id })
        assertFalse("旧 0.3 数据没有 token", r.hasSavedToken("old"))
        assertNull(r.savedEntryUrl("old"))
        assertNull(r.lastLoadError)
    }

    @Test
    fun corruptedCredential_throwsHandledExceptionWithoutLeakingToken() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        val original = requireNotNull(storage.document)

        storage.document = original.copy(
            profiles = original.profiles.map { it.copy(encryptedCredential = "AAAA") },
        )
        val restarted = repo(storage)
        try {
            restarted.savedEntryUrl("a")
            org.junit.Assert.fail("损坏密文必须抛可处理异常")
        } catch (e: VaultException.DecryptFailed) {
            assertFalse("异常信息不得包含 token", e.toString().contains(token))
            assertNull(e.cause)
        }
    }

    @Test
    fun staleCredentialBoundToAnotherAddress_isRejected() {
        val storage = InMemoryVaultStorage()
        val r = repo(storage)
        r.saveProfile(profile("a"), makeDefault = true, newToken = token)
        val original = requireNotNull(storage.document)

        // 模拟“元数据被改地址、密文仍是旧地址”的错配：解密必须因绑定校验失败而拒绝。
        storage.document = original.copy(
            profiles = original.profiles.map { it.copy(baseUrl = urlB) },
        )
        val tampered = repo(storage)
        try {
            tampered.savedEntryUrl("a")
            org.junit.Assert.fail("地址绑定不符必须拒绝解密")
        } catch (_: VaultException.DecryptFailed) {
            // 期望：旧的绑定密文不能拼到新地址。
        }
    }

    /// 模拟 Keystore：本地 AES-GCM，可注入加密或解密失败。
    private class TestCipher : VaultCipher {
        var failNext = false
        var failDecryption = false

        override fun encrypt(plain: ByteArray): ByteArray {
            if (failNext) throw IllegalStateException("keystore unavailable")
            val iv = ByteArray(12) { (it * 7 + 1).toByte() }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv))
            return iv + cipher.doFinal(plain)
        }

        override fun decrypt(blob: ByteArray): ByteArray {
            if (failDecryption) throw IllegalStateException("keystore unavailable")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
            return cipher.doFinal(blob, 12, blob.size - 12)
        }

        private fun key() = SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES")
    }
}
