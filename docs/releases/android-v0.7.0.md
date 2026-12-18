# DSH Connect Android 0.7.0

Tag: `android-v0.7.0` · 版本：`0.7.0` · versionCode：`26` · 稳定版

## 中文要点

- Android 0.7.0（GitHub Release 渠道）：应用内检查更新改为通过 GitHub Releases API 分页按 `android-v` 前缀发现最新稳定 Release，保留 `v0.7.0`/`v0.6.18` 旧 tag 白名单兼容；`ReleaseRedirect` 仅作为旧版手工兼容入口。
- 单个通用 APK 含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`；安装前校验包名、签名/轮换谱系、versionName/versionCode、ABI、minSdk 与来源渠道，使用 `PackageInstaller` 系统安装流程。
- 发布资产必须精确为 `DSH-Connect-0.7.0-android-release.apk` 与同名 `.sha256`。

## English highlights

- Android 0.7.0 (GitHub release channel) discovers updates through paginated GitHub Releases API results filtered by `android-v`, while keeping legacy tag whitelist compatibility for `v0.7.0`/`v0.6.18`; `ReleaseRedirect` remains a legacy manual fallback only.
- One universal APK contains all four ABIs. Preflight checks package name, signature/rotation lineage, versionName/versionCode, ABI, minSdk and distribution channel before handing off to `PackageInstaller`.
- Release assets must be exactly `DSH-Connect-0.7.0-android-release.apk` plus its matching `.sha256`.

## 资产清单

| 资产 | 版本/构建号 | SHA-256 |
| --- | --- | --- |
| `DSH-Connect-0.7.0-android-release.apk` | versionName `0.7.0` / versionCode `26` | `dea744c0da2cdbee5eee6a7c4e073e3220bb4e6f23ab59af9903289cbfc6591c` |
| `DSH-Connect-0.7.0-android-release.apk.sha256` | — | — |

签名证书 SHA-256：`9e713599634e746393533a227a577b3b6b9c02b6f8783f6081afa10867b97884`（由发布 keystore 决定，不提交仓库）。

## 已知限制

- **未在 Android 真机执行覆盖安装、安装授权拒绝/取消/策略阻止、进程替换对账与最低 API 26 验证**；`ApkFixtureInstrumentedTest` 仅编译未在设备运行。
- 商店渠道（`-PdshUpdateChannel=store`）不是本次 0.7.0 GitHub Release 的资产，单独发布需另行构建签名。
- Windows/macOS/Linux Docker 相关验证不在本 Android Release 范围。

## 互链

- [CLI 0.7.0](cli-v0.7.0.md) · [Desktop 0.7.0](desktop-v0.7.0.md) · [iOS 0.7.0](ios-v0.7.0.md) · [0.7.0 旧版迁移说明](v0.7.0-migration.md)
- 发布页：<https://github.com/BBBOND/DSH-Connect/releases/tag/android-v0.7.0>
