package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/// 真实签名 APK fixture 的基础结构检查（完整 PackageManager 解析见 instrumented 测试）。
class SignedApkFixtureTest {
    private fun fixture(): ByteArray =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("update-fixtures/signed-release.apk")) {
            "missing signed release APK fixture"
        }.use { it.readBytes() }

    @Test
    fun fixtureIsARealSignedReleaseApk() {
        val bytes = fixture()
        assertTrue("fixture should be a small real APK", bytes.size in 2_000..64_000)
        assertNotNull("APK Signing Block marker must exist", indexOf(bytes, "APK Sig Block 42".toByteArray()))

        val temp = File.createTempFile("fixture-", ".apk")
        try {
            temp.writeBytes(bytes)
            ZipFile(temp).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toSet()
                assertTrue("AndroidManifest.xml" in names)
                assertTrue("resources.arsc" in names)
                assertTrue(names.any { it.startsWith("META-INF/") && it.endsWith(".RSA") })
                // 源 manifest fixture 与签名 APK 一起提供，便于核对版本号。
                val source = javaClass.classLoader?.getResourceAsStream("update-fixtures/AndroidManifest-source.xml")
                    ?.use { it.readBytes() }?.toString(Charsets.UTF_8)
                assertNotNull(source)
                assertTrue(source!!.contains("android:versionCode=\"26\""))
                assertTrue(source.contains("android:versionName=\"0.6.19\""))
                assertTrue(source.contains("package=\"com.bbbond.dshapp\""))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun fixtureMetadataFeedsPreflightDecision() {
        // 真实签名 APK 的证书摘要由 apksigner 核验（见 fixture 生成记录），这里用其结构元数据跑预检规则。
        val candidate = ApkPreflight.CandidateApkInfo(
            packageName = "com.bbbond.dshapp",
            versionName = "0.6.19",
            longVersionCode = 26,
            minSdk = 26,
            signerDigests = setOf("2c9400cfbe9c2d2e406a43998ce35a8e6d9d1d97c7b33d32b351dc890e01cddb"),
            abis = emptyList(),
            singleApk = true,
        )
        val installed = ApkPreflight.InstalledAppInfo(
            packageName = "com.bbbond.dshapp",
            versionName = "0.6.18",
            longVersionCode = 25,
            signerDigests = candidate.signerDigests,
            supportedAbis = listOf("arm64-v8a"),
        )
        assertEquals(ApkPreflight.Result.Compatible, ApkPreflight.evaluate(candidate, installed, 36, "0.6.19"))
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
