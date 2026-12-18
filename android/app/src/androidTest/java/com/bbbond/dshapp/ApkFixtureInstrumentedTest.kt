package com.bbbond.dshapp

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.bbbond.dshapp.update.ApkPreflight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/// 用真实签名 APK fixture 在设备上验证 PackageManager 解析出的包名、版本、
/// minSdk、签名与单 APK 形态，并接入 ApkPreflight 决策。
@RunWith(AndroidJUnit4::class)
class ApkFixtureInstrumentedTest {
    @Test
    fun realSignedApkFixturePassesInspectionAndPreflight() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fixture = File(context.cacheDir, "signed-release.apk")
        context.assets.open("update-fixtures/signed-release.apk").use { input ->
            fixture.outputStream().use { output -> input.copyTo(output) }
        }
        val candidate = ApkPreflight.inspectApk(context, fixture)
        assertNotNull("PackageManager must parse the signed fixture", candidate)
        candidate!!
        assertEquals("com.bbbond.dshapp", candidate.packageName)
        assertEquals("0.6.19", candidate.versionName)
        assertEquals(26L, candidate.longVersionCode)
        assertEquals(26, candidate.minSdk)
        assertTrue(candidate.singleApk)
        assertTrue(candidate.signerDigests.isNotEmpty())
        assertTrue(candidate.abis.isEmpty())
        assertFalse(candidate.debuggable)
        assertFalse(candidate.testOnly)

        val installed = ApkPreflight.InstalledAppInfo(
            packageName = "com.bbbond.dshapp",
            versionName = "0.6.18",
            longVersionCode = 25,
            signerDigests = candidate.signerDigests,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertEquals(
            ApkPreflight.Result.Compatible,
            ApkPreflight.evaluate(candidate, installed, 36, "0.6.19"),
        )
        assertTrue(
            ApkPreflight.evaluate(candidate, installed.copy(packageName = "com.other"), 36, "0.6.19")
                is ApkPreflight.Result.Rejected,
        )
    }
}
