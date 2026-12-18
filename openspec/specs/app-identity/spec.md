# app-identity Specification

## Purpose
定义双端应用图标资源的交付与切换行为：iOS 按系统图标样式选择浅色 / 深色 / 着色变体，Android 在设置中手动选择深 / 浅桌面图标，且不改变应用内业务数据。

## Requirements
### Requirement: iOS 应用图标变体
iOS App SHALL 提供浅色、深色与着色三套 1024×1024 不透明图标资源，并由系统主屏幕图标样式选择；浅色与深色变体 MUST 与 Android 图标包同源，着色变体 MUST 为灰度图以便系统着色。

#### Scenario: 系统切换深色图标
- **WHEN** 用户在 iOS 主屏幕启用深色或着色图标样式
- **THEN** 桌面显示对应的 DSH 图标变体，应用内连接与 WebView 状态不变

### Requirement: Android 应用内图标切换
Android 设置 SHALL 提供深色 / 浅色桌面图标二选一，切换后系统只保留一个启用入口；实现 MUST 使用组件启停而非安装第二个应用，且启停状态 MUST 在系统重启与应用升级后保持。

#### Scenario: 切换桌面图标
- **WHEN** 用户在 Android 设置中选择浅色图标
- **THEN** 系统启用浅色启动入口并禁用深色入口，桌面随后显示浅色 DSH 图标

#### Scenario: 切换后重启设备
- **WHEN** 用户切换图标样式后重启设备
- **THEN** 上次选择仍生效，桌面仍只有一个 DSH 启动入口

### Requirement: 图标切换不破坏数据
切换桌面图标 MUST NOT 清空连接配置、加密凭据、WebView Cookie 或用户偏好设置。

#### Scenario: 切换图标后打开应用
- **WHEN** 用户切换图标样式后从桌面启动应用
- **THEN** 应用进入原有启动路由，连接列表与默认配置保持原样
