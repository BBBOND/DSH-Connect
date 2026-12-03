package com.bbbond.dshapp

import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.model.ConnectionMode
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.web.WireGuardConnection
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VpnConnectionInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun vpnModesKeepWebViewClosedUntilRouteWasVerified() {
        val stub = StubHttpServer().apply { start() }
        try {
            for (mode in listOf(ConnectionMode.tailscale, ConnectionMode.systemVpn)) {
                TestSupport.resetVault()
                TestSupport.seed(
                    TestSupport.profile("vpn", "隧道", "${stub.origin}/ui/").copy(connectionMode = mode),
                    defaultId = "vpn",
                    tokens = mapOf("vpn" to "vpn-fixture-entry"),
                )
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.waitForTag("vpn_gate")
                    compose.onNodeWithTag("web_content").assertDoesNotExist()
                    assertTrue(stub.requests.isEmpty())
                }
            }
        } finally {
            stub.stop()
            TestSupport.resetVault()
        }
    }

    @Test
    fun encryptedWireGuardImportPreservesPreviousConfigWhenReplacementIsInvalid() = runBlocking {
        check(TestSupport.target.packageName.endsWith(".debug"))
        val encrypted = File(TestSupport.target.noBackupFilesDir, "wireguard.conf.enc")
        val original = encrypted.takeIf { it.exists() }?.readBytes()
        val local = File.createTempFile("wg-fixture", ".conf", TestSupport.target.cacheDir)
        val privateKey = syntheticKey()
        try {
            local.writeText(
                """
                [Interface]
                PrivateKey = $privateKey
                Address = 10.231.0.2/32

                [Peer]
                PublicKey = ${syntheticKey()}
                AllowedIPs = 10.231.0.1/32
                Endpoint = 127.0.0.1:51820
                """.trimIndent(),
            )
            val wireGuard = WireGuardConnection.get(TestSupport.target)
            wireGuard.importConfig(Uri.fromFile(local))
            val saved = encrypted.readBytes()
            assertFalse(saved.toString(Charsets.ISO_8859_1).contains(privateKey))

            local.writeText("[Interface]")
            assertTrue(runCatching { wireGuard.importConfig(Uri.fromFile(local)) }.isFailure)
            assertArrayEquals(saved, encrypted.readBytes())
        } finally {
            local.delete()
            if (original == null) encrypted.delete() else encrypted.writeBytes(original)
        }
    }

    private fun syntheticKey(): String =
        Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
}
