package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Test

/// APK 预检决策：错包名、拆分 APK、签名不符/轮换谱系、ABI、minSdk、版本码与版本名称。
class ApkPreflightTest {
    private fun installed(
        packageName: String = "com.bbbond.dshapp",
        versionName: String? = "0.6.18",
        versionCode: Long = 25,
        signers: Set<String> = setOf("aa"),
        history: Set<String> = signers,
        abis: List<String> = listOf("arm64-v8a"),
        installer: String? = null,
    ) = ApkPreflight.InstalledAppInfo(
        packageName = packageName,
        versionName = versionName,
        longVersionCode = versionCode,
        signerDigests = signers,
        signerHistoryDigests = history,
        supportedAbis = abis,
        installerPackageName = installer,
    )

    private fun candidate(
        packageName: String = "com.bbbond.dshapp",
        versionName: String? = "0.6.19",
        versionCode: Long = 26,
        minSdk: Int = 26,
        signers: Set<String> = setOf("aa"),
        history: Set<String> = signers,
        abis: List<String> = listOf("arm64-v8a"),
        singleApk: Boolean = true,
        hasPastSigningCertificates: Boolean = false,
        debuggable: Boolean = false,
        testOnly: Boolean = false,
    ) = ApkPreflight.CandidateApkInfo(
        packageName = packageName,
        versionName = versionName,
        longVersionCode = versionCode,
        minSdk = minSdk,
        signerDigests = signers,
        signerHistoryDigests = history,
        abis = abis,
        singleApk = singleApk,
        hasPastSigningCertificates = hasPastSigningCertificates,
        debuggable = debuggable,
        testOnly = testOnly,
    )

    private fun rejected(
        candidate: ApkPreflight.CandidateApkInfo,
        installed: ApkPreflight.InstalledAppInfo = installed(),
        deviceSdk: Int = 36,
        expectedVersionName: String? = "0.6.19",
        channel: UpdateChannel = UpdateChannel.GitHub,
    ): ApkPreflight.Failure? =
        (ApkPreflight.evaluate(candidate, installed, deviceSdk, expectedVersionName, channel) as? ApkPreflight.Result.Rejected)?.failure

    @Test
    fun compatibleCandidatePassesAllChecks() {
        assertEquals(null, rejected(candidate()))
        // 纯 Java APK（没有本地库）也兼容。
        assertEquals(null, rejected(candidate(abis = emptyList())))
        // 版本名称未指定时不强制比较。
        assertEquals(null, rejected(candidate(versionName = "anything"), expectedVersionName = null))
    }

    @Test
    fun wrongPackageSplitOrVersionIsRejected() {
        assertEquals(ApkPreflight.Failure.PACKAGE_MISMATCH, rejected(candidate(packageName = "com.bbbond.dshapp.debug")))
        assertEquals(ApkPreflight.Failure.SPLIT_APK, rejected(candidate(singleApk = false)))
        assertEquals(ApkPreflight.Failure.VERSION_NOT_NEWER, rejected(candidate(versionCode = 25)))
        assertEquals(ApkPreflight.Failure.VERSION_NOT_NEWER, rejected(candidate(versionCode = 24)))
        assertEquals(ApkPreflight.Failure.VERSION_NAME_MISMATCH, rejected(candidate(versionName = "0.6.18")))
        assertEquals(ApkPreflight.Failure.VERSION_NAME_MISMATCH, rejected(candidate(versionName = null)))
        assertEquals(ApkPreflight.Failure.MIN_SDK_TOO_HIGH, rejected(candidate(minSdk = 37)))
        assertEquals(ApkPreflight.Failure.ABI_INCOMPATIBLE, rejected(candidate(abis = listOf("x86_64"))))
        assertEquals(ApkPreflight.Failure.ABI_INCOMPATIBLE, rejected(candidate(abis = listOf("armeabi-v7a")), installed(abis = listOf("arm64-v8a"))))
        assertEquals(ApkPreflight.Failure.INVALID_APK, rejected(candidate(signers = emptySet())))
        assertEquals(ApkPreflight.Failure.INVALID_APK, rejected(candidate(), installed(signers = emptySet())))
    }

    @Test
    fun signatureMustMatchOrComeFromReviewedRotationLineage() {
        assertEquals(ApkPreflight.Failure.SIGNATURE_MISMATCH, rejected(candidate(signers = setOf("bb"))))
        // 安装方是旧签名，候选是轮换后的新签名并在谱系中保留旧签名。
        assertEquals(
            null,
            rejected(
                candidate(
                    signers = setOf("bb"),
                    history = setOf("bb", "aa"),
                    hasPastSigningCertificates = true,
                ),
                installed(signers = setOf("aa")),
            ),
        )
        // 没有签名轮换谱系标记时，多签名/加签名不能绕过。
        assertEquals(
            ApkPreflight.Failure.SIGNATURE_MISMATCH,
            rejected(
                candidate(signers = setOf("aa", "bb"), history = setOf("aa", "bb")),
                installed(signers = setOf("aa")),
            ),
        )
        assertEquals(
            ApkPreflight.Failure.SIGNATURE_MISMATCH,
            rejected(
                candidate(
                    signers = setOf("bb"),
                    history = setOf("bb", "aa"),
                    hasPastSigningCertificates = false,
                ),
                installed(signers = setOf("aa")),
            ),
        )
        // 谱系里没有已安装签名仍然拒绝。
        assertEquals(
            ApkPreflight.Failure.SIGNATURE_MISMATCH,
            rejected(
                candidate(
                    signers = setOf("bb"),
                    history = setOf("bb", "cc"),
                    hasPastSigningCertificates = true,
                ),
                installed(signers = setOf("aa")),
            ),
        )
    }

    @Test
    fun debugAndTestOnlyApksAreRejected() {
        assertEquals(ApkPreflight.Failure.DEBUG_OR_TEST_APK, rejected(candidate(debuggable = true)))
        assertEquals(ApkPreflight.Failure.DEBUG_OR_TEST_APK, rejected(candidate(testOnly = true)))
    }

    @Test
    fun storeInstalledAppRejectsGithubApkButStoreChannelIsNotBlockedByRule() {
        val storeInstalled = installed(installer = "com.android.vending")
        assertEquals(ApkPreflight.Failure.CROSS_CHANNEL_INSTALL, rejected(candidate(), storeInstalled))
        // 商店渠道不走应用内 APK 安装；规则本身不再额外报跨渠道。
        assertEquals(null, rejected(candidate(), storeInstalled, channel = UpdateChannel.Store))
    }

    @Test
    fun installResultStatusesMapToOutcomes() {
        assertEquals(InstallResultPolicy.Outcome.PendingUserAction, InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_PENDING_USER_ACTION))
        assertEquals(InstallResultPolicy.Outcome.Success, InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_SUCCESS))
        assertEquals(
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.CANCELLED, cancelled = true),
            InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_FAILURE_ABORTED),
        )
        assertEquals(
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.BLOCKED),
            InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_FAILURE_BLOCKED),
        )
        assertEquals(
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.DISK_FULL),
            InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_FAILURE_STORAGE),
        )
        assertEquals(
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.INSTALLER),
            InstallResultPolicy.outcomeFor(InstallResultPolicy.STATUS_FAILURE_CONFLICT),
        )
        assertEquals(
            InstallResultPolicy.Outcome.Failure(InstallFailureKind.INSTALLER),
            InstallResultPolicy.outcomeFor(9),
        )
    }
}