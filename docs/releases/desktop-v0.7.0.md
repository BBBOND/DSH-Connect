# DSH Connect Desktop 0.7.0

Tag: `desktop-v0.7.0` · 版本：`0.7.0` · 稳定版

## 中文要点

- 桌面端 0.7.0：macOS（Universal DMG + Finder 手动交接/旧版备份恢复）与 Linux（x86_64/aarch64 tar.gz），内含配套 `dshctl`。
- 桌面端更新检查直接查询 `desktop-v` 组件 Release（GitHub Releases API 分页筛选稳定版），保留 `v0.7.0`/`v0.6.18` 旧 tag 回退；macOS 仅在发现精确配对 DMG 与 `.sha256` 时提供应用内下载与手工 Finder 安装。
- 不使用 Sparkle 自动替换；应用退出/替换前保留旧版备份，失败不删除当前应用。

## English highlights

- Desktop 0.7.0 ships a macOS Universal DMG with the manual Finder handoff/backup recovery flow and Linux x86_64/aarch64 archives containing the bundled `dshctl`.
- Desktop update discovery queries the `desktop-v` component Release through paginated GitHub Releases API results, keeping `v0.7.0`/`v0.6.18` legacy fallback; macOS downloads/handoff only with an exact DMG and `.sha256` pair.
- Sparkle auto-replacement is not enabled. The previous app backup is kept and failures leave the running app untouched.

## 资产清单

| 资产 | 架构 | SHA-256 |
| --- | --- | --- |
| `DSH-Connect-0.7.0-macos-universal.dmg` | macOS Universal (arm64 + x86_64) | `<SHA-256>` |
| `DSH-Connect-0.7.0-macos-universal.dmg.sha256` | — | — |
| `DSH-Connect-0.7.0-linux-x86_64.tar.gz` | Linux x86_64 | `<SHA-256>` |
| `DSH-Connect-0.7.0-linux-x86_64.tar.gz.sha256` | — | — |
| `DSH-Connect-0.7.0-linux-aarch64.tar.gz` | Linux aarch64 | `<SHA-256>` |
| `DSH-Connect-0.7.0-linux-aarch64.tar.gz.sha256` | — | — |

macOS DMG 内含完整 `DSH Connect.app`（`CFBundleVersion` 由 0.7.0 生成，期望 `7000`）及 `dshctl`；Linux 包内含 `dsh-desktop`、`dshctl`、`README-cli.md`、`README-desktop.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`。

## 已知限制

- **Developer ID 签名与公证尚未在本仓库环境验证**；没有 `DSH_CODE_SIGN_IDENTITY`、`DSH_EXPECTED_TEAM_ID`、`DSH_NOTARY_PROFILE` 时只能生成临时签名/本地调试包，不能作为公开分发验收。
- 真实 hdiutil 挂载、Finder 拖入 Applications、旧版备份恢复、菜单栏驻留退出与运行中网关回归需要签名预发行包和 GUI 环境。
- Linux 桌面更新仍为手工安装；Docker 镜像不随本 Release 发布。

## 互链

- [CLI 0.7.0](cli-v0.7.0.md) · [Android 0.7.0](android-v0.7.0.md) · [iOS 0.7.0](ios-v0.7.0.md) · [0.7.0 旧版迁移说明](v0.7.0-migration.md)
- 发布页：<https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.7.0>
