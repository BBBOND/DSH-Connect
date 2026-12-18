# Proposal

## Why

Android 和桌面端检查到新版后把安装交给浏览器，用户还需自行选择安装包、下载和核对。把下载、验证和安装交接放进应用，可以明确告知进度和失败原因，并根据发行渠道遵守系统安装边界。

## What Changes

- Android GitHub 发行版在设置内下载并验证正式 APK，用户授权后由系统安装器覆盖更新，保留原包数据。
- iOS/iPadOS 继续提供版本信息。在配置有对应分发渠道时打开 App Store 或 TestFlight 等系统渠道。目前仅提供源码的发行方式继续显示发布说明及重新签名安装指引。
- macOS 在应用内下载并验证 DMG。下载完成后提示安装确认（设置页内联确认卡片，并在其他页面顶部显示待确认入口），展示加载安装器状态，备份当前已安装应用并登记安装事务，打开 Finder 安装窗口并在交接成功后退出；新版启动后核对实际版本并清理事务，旧版备份保留供手动恢复。当前仅交付手工 Finder 路径；Sparkle 2 自动替换与重启需要独立的发行签名、公证、appcast/EdDSA 与恢复实测，作为后续可选变更，不在本次启用。
- Linux 桌面继续使用用户手工安装的发行流程，应用内检索时给出与平台相关的安装说明。
- 更新检查、安装包下载和安装分别显示状态。安装包校验失败时保留原版本和数据。网关 DSH 运行时更新与独立 CLI 自更新继续使用各自入口。

## Capabilities

### New Capabilities

无。

### Modified Capabilities

- `app-updates` 涵盖发行渠道、可信下载、Android 覆盖安装、iOS 系统渠道与结果对账。
- `desktop-shell` 涵盖 macOS 安装确认、DMG 交接、旧版备份、安装事务核对、手动恢复及失败恢复；自动替换/重启列为后续可选变更。

## Impact

- Android 的 `update/`、设置页、发行变体 Manifest、安装交接与本地化资源。
- iOS 的 `Token/ReleaseUpdate.swift` 和设置页，发行渠道配置需与包签名和 Apple 分发设置一致。
- macOS 的 `desktop/src/self_install.rs`、`self_update.rs`、设置页和退出逻辑、`desktop/package-macos.sh`、发行资产与签名流程；`cli/src/selfupdate.rs` 的 `derived_assets` 补齐 macOS DMG 与 `.sha256`，复用 `dshctl self check --json` 并保留现有字段和 CLI 自更新包名。
- 后续实施需同步更新安装文档、发行预检和平台测试。
