# DSH Connect iOS 0.7.0

Tag: `ios-v0.7.0` · 版本：`0.7.0` · 构建号：`19` · 源码渠道

## 中文要点

- iOS 0.7.0 仅提供**源码发布**（tag `ios-v0.7.0`），不提供 IPA/预编译安装包，也不需要 Apple 开发者签名即可查看源码。
- 更新检查通过 GitHub Releases API 分页按 `ios-v` 前缀发现最新稳定 Release；`DSHUpdateChannel=source` 默认只显示发布说明与重新签名安装指引，保留历史 `vX.Y.Z+build` 构建号比较兼容。
- 源码重新签名必须保持相同 Apple Team、Bundle ID `com.bbbond.dshapp`（扩展 `com.bbbond.dshapp.share`、`com.bbbond.dshapp.packet-tunnel`）、App Group `group.com.bbbond.dshapp` 与对应 Keychain 访问组，才能保留连接数据与凭据。

## English highlights

- iOS 0.7.0 is a **source-only release** (`ios-v0.7.0`). No IPA or prebuilt package is attached; Apple developer signing is not required to read or build the source.
- Update discovery filters paginated GitHub Releases API results by the `ios-v` prefix; `DSHUpdateChannel=source` shows release notes and re-signing instructions, while legacy `vX.Y.Z+build` build-number comparison remains compatible.
- Re-signing must keep the same Apple Team, bundle IDs, App Group and Keychain access groups to preserve connection data and credentials.

## 资产清单

无预编译二进制资产（不提供 IPA/APK/DMG/tar.gz）。Release 页面仅包含 GitHub 源码快照与发布说明；校验和占位：无（本 Release 不提供二进制校验文件）。

## 已知限制

- **未在真实 App Store / TestFlight 渠道、带商店收据的签名真机上验证渠道跳转、安装后版本对账与扩展权限**；当前只验证模拟器源码渠道。
- 没有 Apple 开发者签名/描述文件时不能在真机安装；iOS 17+ 最低部署目标。
- 不实现应用内 IPA 自更新；Apple 渠道更新由系统负责。

## 互链

- [CLI 0.7.0](cli-v0.7.0.md) · [Desktop 0.7.0](desktop-v0.7.0.md) · [Android 0.7.0](android-v0.7.0.md) · [0.7.0 旧版迁移说明](v0.7.0-migration.md)
- 发布页：<https://github.com/BBBOND/DSH-Connect/releases/tag/ios-v0.7.0>
