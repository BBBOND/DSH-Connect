package com.bbbond.dshapp.model

import com.bbbond.dshapp.store.VaultCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// Schema v3 契约：非敏感字段 round-trip、普通 Profile JSON 不含令牌明文（令牌另行加密保存）、
/// v1/v2 旧 JSON 读取后升级且丢弃 token、默认转移与列表排序稳定。
class ConnectionVaultTest {
    private fun profile(id: String, name: String = "配置-$id") = ConnectionProfile(
        id = id, name = name, baseUrl = "https://dsh.example.com/ui/",
        webProfileId = "web-$id",
        createdAt = "2026-11-17T00:00:00Z", updatedAt = "2026-11-17T00:00:00Z",
    )

    @Test
    fun codecRoundTripKeepsNonSensitiveFields() {
        val vault = ConnectionVault.empty
            .upsertProfile(profile("a"))
            .upsertProfile(profile("b").copy(favorite = true, lastOpenedAt = "2026-11-18T10:00:00Z"))
            .settingDefault("b")
        val restored = VaultCodec.decode(VaultCodec.encode(vault))
        assertEquals(vault, restored)
        assertEquals("b", restored.defaultProfileId)
        assertEquals("web-a", restored.profiles.first { it.id == "a" }.webProfileId)
        assertTrue(restored.profiles.first { it.id == "b" }.favorite)
        assertEquals("2026-11-18T10:00:00Z", restored.profiles.first { it.id == "b" }.lastOpenedAt)
    }

    @Test
    fun deletingDefaultMovesToFirstRemaining() {
        val vault = ConnectionVault.empty
            .upsertProfile(profile("a"))
            .upsertProfile(profile("b"))
            .settingDefault("b")
            .removingProfile("b")
        assertEquals("a", vault.defaultProfileId)
        assertEquals(listOf("a"), vault.profiles.map { it.id })
    }

    @Test
    fun deletingLastProfileClearsDefault() {
        val vault = ConnectionVault.empty
            .upsertProfile(profile("only"))
            .settingDefault("only")
            .removingProfile("only")
        assertTrue(vault.profiles.isEmpty())
        assertNull(vault.defaultProfileId)
    }

    @Test
    fun profileJsonExcludesTokenHandledBySeparateEncryptedStore() {
        val withToken = profile("a").copy(token = "one-time-token", credentialParamName = "token")
        val vault = ConnectionVault.empty.upsertProfile(withToken)
        val encoded = VaultCodec.encode(vault)
        assertFalse(encoded.contains("one-time-token"))
        assertNull(VaultCodec.decode(encoded).profiles.single().token)
    }

    @Test
    fun sanitizedStripsTokenWhileKeepingLayoutFields() {
        val dirty = ConnectionVault.empty
            .upsertProfile(profile("a").copy(token = "secret", credentialParamName = "token", favorite = true))
            .settingDefault("a")
        val clean = dirty.sanitized()
        assertNull(clean.profiles.single().token)
        assertTrue(clean.profiles.single().favorite)
        assertEquals(ConnectionVault.SCHEMA_VERSION, clean.version)
    }

    @Test
    fun legacyV1JsonWithTokenIsUpgradedAndTokenDropped() {
        // v1 曾把 token 放在加密库里；读取时必须忽略且升级到当前版本。
        val legacy = """
            {"version":1,"profiles":[{"id":"old","name":"旧","baseUrl":"https://dsh.example.com/ui/",
            "token":"legacy-token","createdAt":"2026-11-17T00:00:00Z","updatedAt":"2026-11-17T00:00:00Z"}],
            "defaultProfileId":"old"}
        """.trimIndent()
        val vault = VaultCodec.decode(legacy)
        assertEquals(ConnectionVault.SCHEMA_VERSION, vault.version)
        assertEquals("old", vault.defaultProfileId)
        assertNull(vault.profiles.single().token)
        assertFalse(VaultCodec.encode(vault).contains("legacy-token"))
    }

    @Test
    fun codecRejectsUnknownVersionAndDuplicateIds() {
        val duplicate = """{"version":3,"profiles":[
            {"id":"a","name":"A","baseUrl":"https://e.com/","createdAt":"x","updatedAt":"x"},
            {"id":"a","name":"B","baseUrl":"https://e.com/","createdAt":"x","updatedAt":"x"}],
            "defaultProfileId":null}""".trimIndent()
        assertTrue(runCatching { VaultCodec.decode(duplicate) }.isFailure)
        assertTrue(runCatching { VaultCodec.decode("""{"version":99,"profiles":[]}""") }.isFailure)
    }

    @Test
    fun orderingFavoritesThenRecentThenName() {
        val vault = ConnectionVault.empty
            .upsertProfile(profile("a", "beta"))
            .upsertProfile(profile("b", "Alpha").copy(favorite = true))
            .upsertProfile(profile("c", "gamma").copy(lastOpenedAt = "2026-11-19T00:00:00Z"))
            .upsertProfile(profile("d", "delta"))
        assertEquals(listOf("b", "c", "a", "d"), vault.orderedProfiles.map { it.id })
        assertEquals(listOf("d", "b", "c", "a"), vault.settingDefault("d").orderedProfiles.map { it.id })
    }
}
