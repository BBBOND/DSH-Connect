# 更新测试 fixture

`signed-release.apk` 是仅用于测试的最小真实签名 APK（约 8 KB），由 Android build-tools 36.0.0
`aapt2` + `zipalign` + `apksigner` 生成，使用一次性测试密钥签名（不用于任何发布）：

- package: `com.bbbond.dshapp`
- versionCode: 26 / versionName: `0.6.19`
- minSdk: 26 / targetSdk: 36
- 证书 SHA-256: `2c9400cfbe9c2d2e406a43998ce35a8e6d9d1d97c7b33d32b351dc890e01cddb`

`AndroidManifest-source.xml` 是生成时使用的源清单，便于核对版本号与包名。
同一份 APK 也复制到 `androidTest/assets/update-fixtures/` 供设备端 `ApkFixtureInstrumentedTest`
用真实 `PackageManager` 解析验证。
