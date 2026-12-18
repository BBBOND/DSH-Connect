# Proposal

## Why

应用以 GitHub Release 分发，安装包不会自动更新。用户需要一个能查看当前版本、检查是否有新版本、并一键前往下载页的入口，同时避免客户端自行下载替换带来的签名与权限问题。

## What Changes

- Android、iOS 与 macOS 桌面端各提供「关于 / 版本更新」入口：显示当前版本，可手动检查，发现新版本时打开对应的 Release 页面或安装包链接。
- 版本比较采用语义化版本：只有远端 tag 严格大于当前版本才提示更新；本机版本无法解析或 tag 不合法时给出明确失败分类。
- 版本来源统一为本仓库的 GitHub Release：Android 优先使用 `releases/latest` 的 302 跳转、API 作为兜底并推导安装包与校验文件；iOS 直接使用 GitHub API 并限制在 `api.github.com` 与本仓库 tag 页面；桌面端把检查委托给 `dshctl self check --json`。
- 客户端不自动下载或替换自身：Android 打开 APK 或发布页，iOS 打开发布页，桌面端打开下载页；`dshctl` 的自助替换属于 CLI 能力，不在本变更范围。
- 桌面端进入设置页时按 30 分钟节流自动检查一次，手动检查会刷新结果。
- 失败按分类展示：网络、超时、限流、未找到、服务端错误、解析失败、本机版本无效。

## Capabilities

### New Capabilities

- `app-updates`: 客户端版本展示、检查更新的版本来源与比较规则、结果呈现与安全边界。

### Modified Capabilities

（无 —— `openspec/specs/` 尚无已归档能力。）

## Impact

- Android：`update/`（`UpdateCheck`、`GitHubReleaseClient`、`ReleaseJson`、`ReleaseAssets`、`ReleaseRedirect`、`Semver`、`AppVersion`）、设置页「关于」区块。
- iOS：`Token/ReleaseUpdate.swift`、设置页「检查更新」。
- macOS 桌面端：`self_update.rs`、设置页「关于 DSH Connect」。
- 测试：Android `UpdateCheckTest`、`ReleaseJsonTest`、`ReleaseAssetsTest`、`ReleaseRedirectTest`、`SemverTest`；iOS `ReleaseUpdateTests`；桌面端 `self_update` 单测。
- 不涉及安装与替换流程，不改变发布资产命名规则（已在 CLI 与发布流程中约束）。
