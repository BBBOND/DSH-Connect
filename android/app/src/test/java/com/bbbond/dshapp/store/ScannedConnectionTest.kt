package com.bbbond.dshapp.store

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

import com.bbbond.dshapp.crypto.VaultCipher
import com.bbbond.dshapp.token.ScannedConnection
import com.bbbond.dshapp.token.TokenUrl
import com.bbbond.dshapp.token.displayName
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

@GraphicsMode(GraphicsMode.Mode.LEGACY)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class ScannedConnectionTest {
    private val secret = "scan-fixture-secret+/="
    private val base = "https://example.com/ui/"
    private val launch get() = TokenUrl.assemble(base, "token", secret)

    @Test fun splitsCredentialsAndSanitizesAddressWithoutExposingTokenInDebugText() {
        val scanned = requireNotNull(ScannedConnection.parse("https://EXAMPLE.com/ui/?token=fixture%2Bkey&view=chat&password=discard#discard"))
        assertEquals("https://EXAMPLE.com/ui/?view=chat", scanned.baseUrl)
        assertEquals("fixture+key", scanned.token)
        assertFalse(scanned.toString().contains("fixture+key"))
    }

    @Test fun rejectsMissingDuplicateUnsupportedAndOversizedScanInputs() {
        listOf("not a link", "https://example.com/", "https://example.com/?token=",
            "https://example.com/?token=%20", "https://example.com/?token=fixture&TOKEN=other",
            "file:///tmp/a?token=fixture", "https://user:pass@example.com/?token=fixture",
            "https://example.com/fixture/?token=fixture", "https://example.com/?token=" + "x".repeat(16_385))
            .forEach { assertNull(ScannedConnection.parse(it)) }
    }

    @Test fun firstScanSavesEncryptedCredentialsWithoutDefaultOrImplicitHttpConsent() {
        val storage = InMemoryVaultStorage()
        val cipher = ScanCipher()
        val repo = ProfileRepository.forTesting(storage, cipher)
        val result = repo.importScannedConnection("http://192.168.2.10/ui/?token=scan-fixture-secret%2B%2F%3D") as ScannedConnectionResult.Saved
        assertTrue(result.created)
        assertTrue(result.requiresHttpConsent)
        assertEquals(ScannedConnection.defaultName(result.profile.id), result.profile.name)
        assertFalse(result.profile.allowPrivateHttp)
        assertNull(repo.state.value.defaultProfileId)
        assertNull(result.profile.token)
        assertEquals(secret, TokenUrl.parse(requireNotNull(repo.savedEntryUrl(result.profile.id)))?.token)
        assertFalse(StoredVaultCodec.encode(requireNotNull(storage.document)).contains(secret))
        assertFalse(result.toString().contains(secret))
        val restored = ProfileRepository.forTesting(storage, cipher)
        assertEquals(secret, TokenUrl.parse(requireNotNull(restored.savedEntryUrl(result.profile.id)))?.token)
    }

    @Test fun repeatedScanKeepsExistingPreferencesDefaultAndCiphertext() {
        val storage = InMemoryVaultStorage()
        val repo = ProfileRepository.forTesting(storage, ScanCipher())
        val first = repo.importScannedConnection(launch) as ScannedConnectionResult.Saved
        val original = first.profile.copy(name = "我的服务器", favorite = true, desktopSite = true)
        repo.saveProfile(original, makeDefault = true)
        val before = storage.document
        val writes = storage.saveCount
        val repeat = repo.importScannedConnection(TokenUrl.assemble("https://EXAMPLE.com/ui/", "token", secret)) as ScannedConnectionResult.Saved
        assertFalse(repeat.created)
        assertEquals(original.id, repeat.profile.id)
        assertEquals("我的服务器", repeat.profile.name)
        assertTrue(repeat.profile.favorite && repeat.profile.desktopSite)
        assertEquals(original.id, repo.state.value.defaultProfileId)
        assertEquals(writes, storage.saveCount)
        assertEquals(before, storage.document)
    }

    @Test fun differentCredentialsCreateIndependentConfigurationWithoutOverwritingExisting() {
        val repo = ProfileRepository.forTesting(InMemoryVaultStorage(), ScanCipher())
        val original = repo.importScannedConnection(launch) as ScannedConnectionResult.Saved
        repo.setDefault(original.profile.id)
        val second = repo.importScannedConnection(TokenUrl.assemble(base, "token", "other-fixture")) as ScannedConnectionResult.Saved
        assertTrue(second.created)
        assertNotEquals(original.profile.id, second.profile.id)
        assertEquals(2, repo.profiles.size)
        assertEquals(original.profile.id, repo.state.value.defaultProfileId)
        assertEquals(launch, repo.savedEntryUrl(original.profile.id))
    }

    @Test fun invalidCodesNeverWriteConfigurations() {
        val storage = InMemoryVaultStorage()
        val repo = ProfileRepository.forTesting(storage, ScanCipher())
        assertEquals(ScannedConnectionResult.InvalidCode, repo.importScannedConnection(base))
        assertTrue(repo.profiles.isEmpty())
        assertEquals(0, storage.saveCount)
    }

    @Test fun publicHttpScansSaveWithoutImplicitConsentAndKeepLegacyStoredPermission() {
        listOf("public.example.test", "8.8.8.8", "[2001:db8::1]").forEach { host ->
            val storage = InMemoryVaultStorage()
            val cipher = ScanCipher()
            val repo = ProfileRepository.forTesting(storage, cipher)
            val result = repo.importScannedConnection("http://$host/ui/?token=fixture") as ScannedConnectionResult.Saved
            assertTrue(result.created && result.requiresHttpConsent)
            val legacy = result.profile.copy(name = host.uppercase())
            assertEquals(result.profile.name, legacy.displayName(true))
            assertEquals(legacy.name, legacy.displayName(false))
            assertEquals("Work", legacy.copy(name = "Work").displayName(true))
            assertFalse(result.profile.allowPrivateHttp)
            assertNull(repo.state.value.defaultProfileId)
            val allowed = result.profile.copy(allowPrivateHttp = true)
            assertNotNull(repo.saveProfile(allowed, makeDefault = false))
            val encoded = StoredVaultCodec.encode(requireNotNull(storage.document))
            assertTrue(encoded.contains("\"allowPrivateHttp\":true"))
            val restored = ProfileRepository.forTesting(storage, cipher)
            assertTrue(restored.profiles.single().allowPrivateHttp)
            val repeat = restored.importScannedConnection("http://$host/ui/?token=fixture") as ScannedConnectionResult.Saved
            assertFalse(repeat.created || repeat.requiresHttpConsent)
        }
    }

    @Test fun storageFailureDoesNotPublishTheScannedProfile() {
        val storage = InMemoryVaultStorage(failSaves = true)
        val repo = ProfileRepository.forTesting(storage, ScanCipher())
        assertEquals(ScannedConnectionResult.SaveFailed, repo.importScannedConnection(launch))
        assertTrue(repo.profiles.isEmpty())
        assertNull(storage.document)
    }

    @Test fun encryptionAndDuplicateDecryptionFailuresPreserveExistingState() {
        val storage = InMemoryVaultStorage()
        val cipher = ScanCipher()
        val repo = ProfileRepository.forTesting(storage, cipher)
        cipher.failEncryption = true
        assertEquals(ScannedConnectionResult.SaveFailed, repo.importScannedConnection(launch))
        assertTrue(repo.profiles.isEmpty())
        cipher.failEncryption = false
        repo.importScannedConnection(launch)
        val before = storage.document
        cipher.failDecryption = true
        assertEquals(ScannedConnectionResult.SaveFailed, repo.importScannedConnection(launch))
        assertEquals(before, storage.document)
        assertEquals(1, repo.profiles.size)
    }

    private class ScanCipher : VaultCipher {
        var failEncryption = false
        var failDecryption = false
        private val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")
        override fun encrypt(plain: ByteArray): ByteArray {
            check(!failEncryption)
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return iv + cipher.doFinal(plain)
        }
        override fun decrypt(blob: ByteArray): ByteArray {
            check(!failDecryption)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
            return cipher.doFinal(blob, 12, blob.size - 12)
        }
    }
}
