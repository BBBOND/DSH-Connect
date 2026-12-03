package com.bbbond.dshapp.crypto

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.store.ProfileRepository
import com.bbbond.dshapp.store.VaultException
import com.bbbond.dshapp.store.VaultStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/// 旧 AES 库（仅迁移来源）与 Keystore 原语：
/// round-trip 只针对非敏感字段；旧 AES 库不写 token（新令牌走独立加密文档）；原子写不留临时文件；损坏保留密文。
@RunWith(AndroidJUnit4::class)
class VaultCryptoInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val vaultFile get() = File(context.filesDir, "dshapp_vault.bin")

    @Test
    fun encryptDecryptRoundTrip() {
        val plain = "secret-token-明文-123".encodeToByteArray()
        assertArrayEquals(plain, VaultCrypto.decrypt(VaultCrypto.encrypt(plain)))
    }

    @Test
    fun tamperedCiphertextFails() {
        val blob = VaultCrypto.encrypt("data".encodeToByteArray())
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 0x01).toByte()
        try {
            VaultCrypto.decrypt(blob)
            fail("tampered blob must not decrypt")
        } catch (_: Exception) { /* 期望失败 */ }
    }

    private fun sampleVault(token: String?) = ConnectionVault.empty.upsertProfile(
        ConnectionProfile(
            id = "p1", name = "家庭", baseUrl = "https://dsh.example.com:8443/ui/",
            webProfileId = "web-p1", token = token,
            createdAt = "2026-11-17T00:00:00Z", updatedAt = "2026-11-17T00:00:00Z",
        )
    ).settingDefault("p1")

    @Test
    fun legacyStoreRoundTripKeepsNonSensitiveFields_andDropsToken() {
        VaultStore.clear(context)
        ProfileRepository.clearAllForTesting(context)
        val secretToken = "SUPER-SECRET-TOKEN-xyz"
        VaultStore.save(context, sampleVault(secretToken))

        val loaded = VaultStore.load(context)!!
        val profile = loaded.profiles.single()
        assertEquals("p1", loaded.defaultProfileId)
        assertEquals("家庭", profile.name)
        assertEquals("https://dsh.example.com:8443/ui/", profile.baseUrl)
        assertEquals("web-p1", profile.webProfileId)
        assertNull("旧库也不得回放 token", profile.token)

        val rawVault = vaultFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("旧 AES 库不得含 token 明文", rawVault.contains(secretToken))
        assertFalse("旧 AES 库仍应加密 baseUrl", rawVault.contains("dsh.example.com"))
        val anyTokenOnDisk = context.filesDir.walkTopDown()
            .filter { it.isFile }
            .any { file -> runCatching { file.readBytes().toString(Charsets.ISO_8859_1).contains(secretToken) }.getOrDefault(false) }
        assertFalse("整个私有目录不得出现 token 明文", anyTokenOnDisk)
        VaultStore.clear(context)
    }

    @Test
    fun atomicSave_leavesNoTempFile() {
        VaultStore.clear(context)
        ProfileRepository.clearAllForTesting(context)
        VaultStore.save(context, sampleVault("t1"))
        VaultStore.save(context, sampleVault("t2"))
        assertTrue(vaultFile.exists())
        assertFalse("不得残留临时文件", File(context.filesDir, "dshapp_vault.bin.tmp").exists())
        val loaded = VaultStore.load(context)!!.profiles.single()
        assertNull(loaded.token)
        assertEquals("家庭", loaded.name)
        VaultStore.clear(context)
    }

    @Test
    fun corruptedCiphertext_loadThrows_andKeepsFile() {
        VaultStore.clear(context)
        ProfileRepository.clearAllForTesting(context)
        VaultStore.save(context, sampleVault("t1"))
        val originalSize = vaultFile.length()
        val bytes = vaultFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x7F).toByte()
        vaultFile.writeBytes(bytes)
        try {
            VaultStore.load(context)
            fail("损坏密文必须抛错")
        } catch (e: VaultException.DecryptFailed) {
            assertNotNull(e.cause)
        }
        assertTrue("解密失败必须保留密文文件", vaultFile.exists())
        assertEquals(originalSize, vaultFile.length())
        VaultStore.clear(context)
    }
}