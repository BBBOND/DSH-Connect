package com.bbbond.dshapp.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/// PendingUpdateStore：持久化字段、候选路径包含校验与临时文件清理。
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatePendingStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PendingUpdateStore.clear(context)
        PendingUpdateStore.cleanupFiles(context, keepFileName = null)
    }

    @After
    fun tearDown() {
        PendingUpdateStore.clear(context)
        PendingUpdateStore.cleanupFiles(context, keepFileName = null)
    }

    private fun pending(apk: File, name: String = apk.name) = PendingUpdate(
        channel = "github",
        targetVersion = "0.6.19",
        expectedVersionCode = 26,
        assetName = name,
        apkPath = apk.absolutePath,
        sha256 = "a".repeat(64),
        releaseUrl = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
        phase = PendingUpdatePhase.FAILED,
        lastFailureKind = InstallFailureKind.INSTALLER.name,
        lastFailureDetail = "system error",
        retryAllowed = true,
        createdAt = 1234,
    )

    @Test
    fun pendingFieldsRoundTripAndLegacyUnknownFieldsAreIgnored() {
        val dir = PendingUpdateStore.ensureUpdatesDir(context)!!
        val apk = File(dir, "DSH-Connect-0.6.19-android-release.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val original = pending(apk)
        PendingUpdateStore.save(context, original)
        assertEquals(original, PendingUpdateStore.load(context))

        val prefs = context.getSharedPreferences("app_update_pending", Context.MODE_PRIVATE)
        prefs.edit().putString(
            "pending",
            """{"channel":"github","targetVersion":"0.6.19","expectedVersionCode":26,"assetName":"x.apk","apkPath":"/x","sha256":"abc","releaseUrl":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19","phase":"cancelled","fallbackUri":"content://legacy","createdAt":1}""",
        ).commit()
        val loaded = PendingUpdateStore.load(context)!!
        assertEquals(PendingUpdatePhase.CANCELLED, loaded.phase)
        assertEquals(null, loaded.installSessionId)
    }

    @Test
    fun verifiedCandidatePathMustStayInsideUpdateApkWithMatchingName() {
        val dir = PendingUpdateStore.ensureUpdatesDir(context)!!
        val apk = File(dir, "DSH-Connect-0.6.19-android-release.apk").apply { writeBytes(byteArrayOf(1)) }
        assertTrue(PendingUpdateStore.isVerifiedCandidatePath(context, pending(apk)))

        // 文件名与记录不一致
        assertFalse(PendingUpdateStore.isVerifiedCandidatePath(context, pending(apk, name = "other.apk")))

        // 目录外文件（例如 cache 或路径穿越）
        val outside = File(context.cacheDir, "outside.apk").apply { writeBytes(byteArrayOf(1)) }
        assertFalse(PendingUpdateStore.isVerifiedCandidatePath(context, pending(outside)))
        assertFalse(PendingUpdateStore.isVerifiedCandidatePath(context, pending(File(dir, "../outside.apk"))))

        // 不存在
        assertFalse(
            PendingUpdateStore.isVerifiedCandidatePath(
                context,
                pending(File(dir, "missing.apk")),
            ),
        )
    }

    @Test
    fun cleanupRemovesPartialFilesAndUnkeptApksButKeepsVerifiedCandidate() {
        val dir = PendingUpdateStore.ensureUpdatesDir(context)!!
        val temp = PendingUpdateStore.tempDir(context).apply { mkdirs() }
        val keep = File(dir, "keep.apk").apply { writeBytes(byteArrayOf(1)) }
        val old = File(dir, "old.apk").apply { writeBytes(byteArrayOf(2)) }
        val legacyPartial = File(dir, ".part-legacy").apply { writeBytes(byteArrayOf(3)) }
        val tempPartial = File(temp, ".part-current").apply { writeBytes(byteArrayOf(4)) }
        PendingUpdateStore.cleanupFiles(context, keepFileName = keep.name)
        assertTrue(keep.exists())
        assertFalse(old.exists())
        assertFalse(legacyPartial.exists())
        assertFalse(tempPartial.exists())
    }
}