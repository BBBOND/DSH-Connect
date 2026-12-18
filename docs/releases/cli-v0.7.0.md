# DSH Connect CLI 0.7.0

Tag: `cli-v0.7.0` · 版本：`0.7.0` · 稳定版

## 中文要点

- `dshctl` 0.7.0：本机网关、设备令牌、二维码、Tailscale/WireGuard 接入、远程 DSH 更新与 Docker/Compose 部署文档。
- 组件化发布：CLI 更新通过 GitHub Releases API 按 `cli-v` 前缀发现最新稳定版本；保留旧 tag 白名单 `v0.7.0`、`v0.6.18` 兼容。
- `dshctl self update` 仍要求精确匹配本机架构的独立 CLI 包与同名 `.sha256`，校验失败不会替换当前二进制。

## English highlights

- `dshctl` 0.7.0 bundles the local gateway, device tokens, QR pairing, Tailscale/WireGuard access, remote DSH updates, and Docker/Compose deployment documentation.
- Component releases: CLI update discovery uses the GitHub Releases API filtered by the `cli-v` prefix; legacy tags `v0.7.0` and `v0.6.18` remain whitelisted for compatibility.
- `dshctl self update` still requires the exact per-architecture CLI archive and matching `.sha256`; invalid packages never replace the current binary.

## 资产清单

| 资产 | 架构 | SHA-256 |
| --- | --- | --- |
| `DSH-Connect-0.7.0-cli-macos-universal.tar.gz` | macOS Universal (arm64 + x86_64) | `668c20ddd024455f403bc6180d0c4f4d6e1cb5d7c9c649fcd6eb98a1528a3498` |
| `DSH-Connect-0.7.0-cli-macos-universal.tar.gz.sha256` | — | — |
| `DSH-Connect-0.7.0-cli-linux-x86_64.tar.gz` | Linux x86_64 | `db974c19bd62a98bfc6105a19eb02559a426fb4d07ed13ccb7877f51bb103867` |
| `DSH-Connect-0.7.0-cli-linux-x86_64.tar.gz.sha256` | — | — |
| `DSH-Connect-0.7.0-cli-linux-aarch64.tar.gz` | Linux aarch64 | `6d1885c925650cb4773349946c79dac8b8e181a830b84486e1cb8de58fc78fc7` |
| `DSH-Connect-0.7.0-cli-linux-aarch64.tar.gz.sha256` | — | — |

每个包内文件清单：`dshctl`、`LICENSE`、`THIRD_PARTY_NOTICES.md`。

## 已知限制

- CLI 仍需要 PATH 中可用的 Node.js 与 `dsh`，或通过 `DSHCTL_DSH_BIN` 指定。
- Docker 镜像只完成仓库内 Dockerfile/Compose/文档与本地排查，**0.7.0 不发布 GHCR/镜像仓库制品**；真实多架构 `docker build` 仍需 Docker 环境验收。
- 桌面端/移动端的签名、公证、真机安装与 Apple 渠道验证不随本 CLI Release 提供。

## 互链

- [Desktop 0.7.0](desktop-v0.7.0.md) · [Android 0.7.0](android-v0.7.0.md) · [iOS 0.7.0](ios-v0.7.0.md) · [0.7.0 旧版迁移说明](v0.7.0-migration.md)
- 发布页：<https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.7.0>
