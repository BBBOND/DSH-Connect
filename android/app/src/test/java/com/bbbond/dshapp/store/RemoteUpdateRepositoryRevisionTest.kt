package com.bbbond.dshapp.store

import com.bbbond.dshapp.crypto.VaultCipher
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.remoteupdate.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 首页远程更新状态依赖 [ProfileRepository.vaultRevision] 发现凭据变化：
 * 即使清除/替换密文后发布的 ConnectionVault 与之前相等（StateFlow 不会发射），
 * revision 也必须递增，让首页能丢弃旧蓝点。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN")
class RemoteUpdateRepositoryRevisionTest {
    private fun profile() = ConnectionProfile(
        id = "a",
        name = "配置-a",
        baseUrl = "https://dsh.example.com/ui/",
        createdAt = "2026-11-17T00:00:00Z",
        updatedAt = "2026-11-17T00:00:00Z",
    )

    @Test
    fun vaultRevisionIncrementsWhenCredentialIsClearedOrReplacedEvenIfPublishedVaultIsEqual() {
        val storage = InMemoryVaultStorage()
        val repo = ProfileRepository.forTesting(storage, TestCipher())
        assertTrue(repo.saveProfile(profile(), makeDefault = true, newToken = "token-one") != null)
        val initialRevision = repo.vaultRevision.value
        val initialVault = repo.state.value

        assertTrue(repo.clearToken("a"))
        assertEquals("凭据清除不改变可见元数据，StateFlow 值相等", initialVault, repo.state.value)
        assertTrue("凭据清除仍须递增 revision", repo.vaultRevision.value > initialRevision)
        val afterClear = repo.vaultRevision.value

        assertTrue(repo.saveProfile(profile(), makeDefault = true, newToken = "token-two") != null)
        assertTrue("替换凭据须递增 revision", repo.vaultRevision.value > afterClear)
        val afterReplace = repo.vaultRevision.value

        repo.toggleFavorite("a")
        assertTrue(repo.vaultRevision.value > afterReplace)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun nonLoopbackHttpRequiresCurrentConsentEvenAfterWaitingForAPermit() = runTest {
        val storage = InMemoryVaultStorage()
        val cipher = TestCipher()
        val first = ProfileRepository.forTesting(storage, cipher)
        val scanned = first.importScannedConnection("http://gateway.test/?token=fixture") as ScannedConnectionResult.Saved
        assertTrue(scanned.requiresHttpConsent)
        assertTrue(first.updateProfiles().isEmpty())
        val repo = ProfileRepository.forTesting(storage, cipher)
        val connection = scanned.profile
        val id = connection.id
        val allowed = connection.copy(allowPrivateHttp = true)
        val calls = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        var updating = false
        val job = RemoteUpdateJob("test", "staging")
        val client = object : RemoteUpdateClient {
            override suspend fun fetch(request: RemoteUpdateRequest): RemoteUpdateFetchResult {
                if (request.profile.id == "a") release.await()
                else calls.add("GET")
                return RemoteUpdateFetchResult.Supported(
                    RemoteUpdateStatus(current = "1", latest = "2", updateAvailable = true,
                        job = job.takeIf { updating }),
                )
            }

            override suspend fun start(request: RemoteUpdateRequest): RemoteUpdateStartResult {
                calls.add("POST")
                updating = true
                return RemoteUpdateStartResult.Accepted(job)
            }
        }
        val store = RemoteUpdateStore(
            this, client, RepositoryRemoteUpdateCredentials(repo), AndroidRemoteUpdateMessages,
            StandardTestDispatcher(testScheduler), maxConcurrent = 1,
        )
        fun sync() = store.syncProfiles(repo.updateProfiles())
        val owner = Any()
        try {
            sync()
            store.resume(owner)
            runCurrent()
            store.pause(owner)
            store.resume(owner)
            store.refresh(id)
            store.triggerUpdate(id)
            runCurrent()
            assertTrue(calls.isEmpty())

            repo.saveProfile(allowed, false)
            sync()
            runCurrent()
            store.triggerUpdate(id)
            runCurrent()
            advanceTimeBy(1001)
            assertEquals(listOf("GET", "POST", "GET"), calls)
            calls.clear()
            // Revoke before the UI collector runs, including a pending poll.
            repo.saveProfile(connection, false)
            advanceTimeBy(2000)
            sync()
            store.pause(owner)
            store.resume(owner)
            runCurrent()
            assertTrue(calls.isEmpty())
            assertEquals(RemoteUpdateState.Unknown, store.stateOf(id))

            updating = false
            repo.saveProfile(allowed, false)
            sync()
            runCurrent()
            val before = repo.updateProfiles().single()
            assertEquals(listOf("GET"), calls)
            calls.clear()
            repo.saveProfile(profile(), false, "blocker")
            sync()
            runCurrent()
            store.triggerUpdate(id)
            store.refresh(id)
            runCurrent()
            repo.saveProfile(allowed, false, "rotated")
            assertTrue(repo.updateToken(before) == null)
            val rotated = repo.updateProfiles().single { it.id == id }
            repo.saveProfile(allowed.copy(baseUrl = "https://changed.test/"), false, "changed")
            assertTrue(repo.updateToken(rotated) == null)
            release.complete(Unit)
            runCurrent()
            assertTrue(calls.isEmpty())
            sync()
            runCurrent()
            assertEquals(listOf("GET"), calls)
        } finally {
            store.close()
        }
    }

    /** 本地 AES-GCM 模拟 Keystore，仅用于加密保存/解密校验。 */
    private class TestCipher : VaultCipher {
        override fun encrypt(plain: ByteArray): ByteArray {
            val iv = ByteArray(12) { (it * 7 + 1).toByte() }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv))
            return iv + cipher.doFinal(plain)
        }

        override fun decrypt(blob: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
            return cipher.doFinal(blob, 12, blob.size - 12)
        }

        private fun key() = SecretKeySpec(ByteArray(32) { (it + 3).toByte() }, "AES")
    }
}
