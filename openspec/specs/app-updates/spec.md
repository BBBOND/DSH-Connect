# app-updates Specification

## Purpose
定义客户端的版本展示与检查更新行为：版本来源、比较规则、结果呈现、跳转边界与失败分类。 检查更新只读取公开版本信息，不改变已安装应用、连接数据或工作区状态。

## Requirements
### Requirement: 展示当前版本

应用 SHALL 在设置页展示当前安装版本；桌面端与 Android SHALL 使用安装包版本，iOS SHALL 同时展示版本号与构建号。

#### Scenario: 查看版本
- **WHEN** 用户打开设置页的「关于」
- **THEN** 显示当前版本，且在检查更新前不发起网络请求

### Requirement: 手动检查更新

应用 SHALL 提供手动检查入口，检查期间显示进行中状态并防止重复触发。

#### Scenario: 检查到新版本
- **WHEN** 远端最新 tag 严格大于当前版本
- **THEN** 应用显示新版本号，并提供前往下载页或安装包的操作

#### Scenario: 已是最新
- **WHEN** 远端最新 tag 小于或等于当前版本
- **THEN** 应用提示已是最新，不显示下载入口

### Requirement: 版本比较规则

应用 MUST 使用语义化版本比较；本机版本无法解析或 tag 不合法时 MUST 归类为失败，MUST NOT 当作有新版本。

#### Scenario: 非法 tag
- **WHEN** 远端 tag 为 `nightly` 或 `v0.6`
- **THEN** 应用提示无法识别版本，而不是提示有更新

### Requirement: 只跳转不自动替换

客户端 MUST NOT 自动下载或替换自身；发现新版本时只打开下载页或安装包链接，由用户决定。

#### Scenario: Android 打开安装包
- **WHEN** Release 中存在本平台 APK
- **THEN** 应用打开该 APK 的下载地址或发布页，不在应用内安装

### Requirement: 平台版本来源

Android SHALL 优先使用 `releases/latest` 跳转推导版本与资产，API 仅作兜底；iOS SHALL 只信任 `api.github.com` 与该仓库的 tag 页面；桌面端 SHALL 委托 `dshctl self check --json`。

#### Scenario: 跳转被篡改
- **WHEN** `Location` 指向其他主机或非本仓库 tag 页面
- **THEN** 应用判定失败，不使用该地址

### Requirement: 检查失败分类

检查失败时应用 MUST 按网络、超时、限流、未找到、服务端错误、HTTP 错误、解析失败、本机版本无效分类提示，且不得显示"发现新版本"。

#### Scenario: 限流
- **WHEN** GitHub 返回 403 或 429
- **THEN** 应用提示请求过于频繁并建议稍后再试

### Requirement: 桌面端自动检查节流

桌面端进入设置页时 SHALL 自动检查一次，并在 30 分钟内不重复；手动检查 SHALL 立即执行。

#### Scenario: 短时间内重复进入设置
- **WHEN** 用户 30 分钟内第二次打开设置页
- **THEN** 不重复发起检查，显示上一次结果

