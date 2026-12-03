package com.bbbond.dshapp

import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.TestSupport.fillField
import com.bbbond.dshapp.TestSupport.waitForFieldText
import com.bbbond.dshapp.TestSupport.waitForTag
import com.bbbond.dshapp.TestSupport.waitForText
import com.bbbond.dshapp.stub.StubHttpServer
import com.bbbond.dshapp.token.TokenUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BindTokenOriginInstrumentedTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun importedDraftTokenRequiresReplacementAfterPortChange() {
        TestSupport.resetVault()
        val original = StubHttpServer().apply { start() }
        val replacement = StubHttpServer().apply { start() }
        try {
            val originalAddress = "${original.origin}/ui/"
            val replacementAddress = "${replacement.origin}/ui/"
            val intent = Intent(TestSupport.target, MainActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, TokenUrl.assemble(originalAddress, "token", "original-fixture-token"))
            }
            ActivityScenario.launch<MainActivity>(intent).use {
                compose.waitForFieldText("bind_url", originalAddress)
                compose.fillField("bind_url", replacementAddress)
                compose.waitForFieldText("bind_url", replacementAddress)
                compose.onNodeWithTag("bind_http_consent").performScrollTo().performClick()
                compose.onNodeWithTag("bind_save").performClick()

                compose.waitForText("服务器地址已更改，请清空当前令牌，或输入新服务器的启动令牌。")
                assertTrue(TestSupport.repo().profiles.isEmpty())

                compose.onNodeWithTag("bind_token").performScrollTo()
                compose.fillField("bind_token", "replacement-fixture-token")
                compose.onNodeWithTag("bind_save").performClick()
                compose.waitForTag("web_content")

                val saved = TestSupport.repo().profiles.single()
                assertEquals(replacementAddress, saved.baseUrl)
                assertEquals(
                    "replacement-fixture-token",
                    TestSupport.repo().savedEntryUrl(saved.id)?.let { TokenUrl.parse(it)?.token },
                )
            }
        } finally {
            original.stop()
            replacement.stop()
            TestSupport.resetVault()
        }
    }
}
