package com.bbbond.dshapp

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.confirmExitToConnections
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.model.ConnectionProfile
import com.bbbond.dshapp.model.ConnectionVault
import com.bbbond.dshapp.store.VaultStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/// 旧 AES 库（v1/v2）→ DataStore 迁移与损坏恢复：
/// 可读则无损导入非敏感字段、token 不迁移、成功后删除旧文件；
/// 不可读且为唯一数据源才进入“无法读取连接数据”，取消保留密文；已有 DataStore 时不致命。
@RunWith(AndroidJUnit4::class)
class VaultRecoveryInstrumentedTest {
    @get:Rule
    val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val legacyFile get() = File(TestSupport.target.filesDir, "dshapp_vault.bin")

    @Before
    fun before() = TestSupport.resetVault()

    @After
    fun after() {
        scenario?.close()
        scenario = null
        TestSupport.resetVault()
    }

    private fun legacyProfile(id: String, name: String) = ConnectionProfile(
        id = id,
        name = name,
        baseUrl = "https://legacy.example.com/ui/",
        webProfileId = "legacy-web-$id",
        favorite = true,
        createdAt = "2026-11-17T00:00:00Z",
        updatedAt = "2026-11-17T00:00:00Z",
    )

    @Test
    fun readableLegacyVault_isImportedWithoutToken_andRemoved() {
        val legacy = ConnectionVault.empty
            .upsertProfile(legacyProfile("old", "旧连接"))
            .settingDefault("old")
        VaultStore.save(TestSupport.target, legacy)
        assertTrue(legacyFile.exists())

        scenario = ActivityScenario.launch(MainActivity::class.java)
        // 旧库带默认连接：按冷启动契约直达工作台，再返回列表验证迁移结果。
        compose.waitForTag("web_content")
        TestSupport.sendBackKey()
        compose.confirmExitToConnections()
        compose.waitForText("旧连接")
        val migrated = TestSupport.repo().state.value
        assertEquals("old", migrated.defaultProfileId)
        val profile = migrated.profiles.single()
        assertEquals("legacy-web-old", profile.webProfileId)
        assertTrue(profile.favorite)
        assertNull(profile.token)
        assertEquals("https://legacy.example.com/ui/", profile.baseUrl)
        assertFalse("迁移成功后应删除旧密文文件", legacyFile.exists())
    }

    @Test
    fun corruptLegacyVault_withNoDataStore_showsError_cancelPreservesCiphertext() {
        val bad = byteArrayOf(1, 2, 3, 4)
        legacyFile.writeBytes(bad)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("无法读取连接数据")
        compose.onNodeWithText("清除旧数据并重新绑定").performClick()
        compose.waitForText("清除原有连接？")
        compose.onNodeWithText("取消").performClick()
        compose.waitForText("无法读取连接数据")
        assertArrayEquals(bad, legacyFile.readBytes())
        assertNotNull(TestSupport.repo().lastLoadError)
    }

    @Test
    fun explicitResetAfterCorruption_opensEmptyList() {
        legacyFile.writeBytes(byteArrayOf(9, 8, 7))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("无法读取连接数据")
        compose.onNodeWithText("清除旧数据并重新绑定").performClick()
        compose.onNodeWithText("清除并重新绑定").performClick()
        compose.waitForText("还没有连接")
        assertNull(TestSupport.repo().lastLoadError)
        assertTrue(TestSupport.repo().state.value.profiles.isEmpty())
    }

    @Test
    fun corruptLegacyVault_withExistingDataStore_isNonFatal() {
        TestSupport.seed(TestSupport.profile("new", "新数据", "https://new.example.com/ui/"))
        legacyFile.writeBytes(byteArrayOf(4, 5, 6))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForText("DSH Connect")
        compose.waitForText("新数据")
        // 旧库保留等待下次重试，但不得阻断现有数据。
        assertTrue("旧库保留等待重试", legacyFile.exists())
        assertNull(TestSupport.repo().lastLoadError)
        assertTrue(
            "已有 DataStore 时旧库损坏是非致命问题",
            TestSupport.repo().lastMigrationIssue is com.bbbond.dshapp.store.MigrationIssue.LegacyUnreadable,
        )
        assertEquals("new", TestSupport.repo().profiles.single().id)
    }
}
