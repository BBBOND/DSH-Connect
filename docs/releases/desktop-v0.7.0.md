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
| `DSH-Connect-0.7.0-macos-universal.dmg` | macOS Universal (arm64 + x86_64) | `d52e0fbb0fb04cc68e0e0a7f0fdb48a26f48c55ba0ca529c2c3a8c15dfb2c1a7` |
| `DSH-Connect-0.7.0-macos-universal.dmg.sha256` | — | — |
| `DSH-Connect-0.7.0-linux-x86_64.tar.gz` | Linux x86_64 | `fe9a1c7872c6e29e99586c2478728484e8504010be8f2900bedb6d6df4c4f738` |
| `DSH-Connect-0.7.0-linux-x86_64.tar.gz.sha256` | — | — |
| `DSH-Connect-0.7.0-linux-aarch64.tar.gz` | Linux aarch64 | `e82a87b4f5048f16fef1881175a5571c6da6c0289aebdb09a179a43b05b3d0a4` |
| `DSH-Connect-0.7.0-linux-aarch64.tar.gz.sha256` | — | — |

macOS DMG 内含完整 `DSH Connect.app`（`CFBundleVersion` 由 0.7.0 生成，期望 `7000`）及 `dshctl`；Linux 包内含 `dsh-desktop`、`dshctl`、`README-cli.md`、`README-desktop.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`。

## 已知限制

- **本 0.7.0 macOS Universal DMG 为 ad hoc 签名（未使用 Developer ID、未启用 Hardened Runtime、未公证/装订）**；本仓库环境没有 Developer ID 证书、`DSH_EXPECTED_TEAM_ID` 与公证账号，首次打开可能需要在 Finder 中右键「打开」。`scripts/verify-release.py` 的 `--require-developer-id` / `--require-notarized` 门槛未通过，也未声称通过。
- **应用内自更新限制**：桌面端自更新校验要求候选应用具备 Developer ID Application 签名、Hardened Runtime、公证/装订与匹配 Team；因此当前 ad hoc 0.7.0 DMG 不会被应用内更新接受，用户需从本发布页手工下载安装；要启用应用内更新，需提供 Developer ID 签名并公证的发行版。
- 真实 hdiutil 挂载、Finder 拖入 Applications、旧版备份恢复、菜单栏驻留退出与运行中网关回归仍需要签名预发行包和 GUI 环境验证。
- Linux 桌面更新仍为手工安装；Docker 镜像不随本 Release 发布。

## 互链

- [CLI 0.7.0](cli-v0.7.0.md) · [Android 0.7.0](android-v0.7.0.md) · [iOS 0.7.0](ios-v0.7.0.md) · [0.7.0 旧版迁移说明](v0.7.0-migration.md)
- 发布页：<https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.7.0>
