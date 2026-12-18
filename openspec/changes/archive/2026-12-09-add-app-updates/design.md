# Design

## Context

安装包通过 GitHub Release 分发，没有应用商店通道，也没有服务端。三个客户端都需要一个轻量的版本检查：读取当前版本、查询最新 Release、比较、把用户带到下载页。桌面端已随包提供 `dshctl`，命令行本身具备版本探测与校验能力。

## Goals / Non-Goals

**Goals**

- 用最低成本判断"有没有新版本"，失败时给出可理解的分类。
- 不引入额外后端，不消耗不必要的 GitHub API 配额。
- 客户端只负责"告知并跳转"，不自动替换自身。
- 版本比较与资产选择是可单测的纯逻辑。

**Non-Goals**

- 不实现应用内下载安装、增量更新或后台自动更新。
- 不替代 `dshctl self update` 的二进制自替换。
- 不为 iOS 提供安装包（仍需自行签名）。

## Decisions

### D1. 版本来源统一为仓库 Release，策略按平台取舍

- Android：主路径请求 `https://github.com/BBBOND/DSH-Connect/releases/latest` 的 302，从 `Location` 提取 tag，再由 tag 推导 APK、校验文件与发布页地址，不占 REST 配额；API 仅作兜底。
- iOS：使用 GitHub API 获取 latest release，限制重定向目标为 `api.github.com`，只接受本仓库 `releases/tag/` 页面与 `https://github.com:443` 的发布页。
- 桌面端：委托 `dshctl self check --json`，复用已有的版本探测、缓存与错误分类。

### D2. 比较规则：严格大于才提示

解析 `vX.Y.Z` 形式（允许 `v`/`V` 前缀）；`latest <= current` 视为已是最新。本机版本解析失败或不合法 tag 视为失败而非"有更新"，避免误报。

### D3. 资产选择只认本平台

Android 优先 `...-android-release.apk`，其次只接受文件名同时含 `android` 与 `.apk` 的资产；同名 `.sha256` 存在时一并给出。没有匹配资产时退回发布页，而不是随便挑一个文件。

### D4. 只跳转，不替换

Android 打开 APK 直链或发布页交给系统浏览器；iOS 打开 Release 页面；桌面端用系统浏览器打开下载页。应用包签名（尤其 macOS `.app`）不应被客户端自己改写。

### D5. 结果分类与呈现

检查结果保留分类（网络 / 超时 / 限流 / 未找到 / 服务端 / HTTP 错误 / 解析失败 / 本机版本无效），文案在展示时生成；设置页显示当前版本与最近一次结果，桌面端额外记录检查时间。

### D6. 桌面端节流

首次进入设置页自动检查，之后 30 分钟内不重复；手动「检查更新」总是执行并刷新缓存。

## Risks / Trade-offs

- GitHub API 未认证时有速率限制；Android 走跳转规避，iOS 与桌面端仍有失败可能，按限流分类提示。
- 检查结果只反映 Release tag，不反映用户本地签名版本与构建号差异。
- Android 打开直链依赖浏览器下载行为，用户可能仍手动安装。
- 桌面端依赖 `dshctl` 在 `PATH` 或包内路径可用，缺失时显示安装提示。

## Migration Plan

无数据迁移。新增入口与结果状态不写入连接库。

## Open Questions

- 是否在启动时提示新版本，而不只在设置页。
- 是否在 Android 端校验 APK 的 SHA-256（目前只提供校验文件地址）。
