# launch-flow Specification

## Purpose
定义冷启动时的路由决策：无任何配置进入绑定流程；有配置则直接以默认配置带 token 加载 DSH Web，实现"点开即用"。

## Requirements
### Requirement: 首次启动进入绑定流程
当设备上不存在任何已保存的连接配置时，应用冷启动 SHALL 直接进入绑定流程（添加连接配置页），不显示中间页。

#### Scenario: 全新安装首次打开
- **WHEN** 用户在全新安装后首次打开应用
- **THEN** 应用直接显示绑定页，引导粘贴 DSH Web 启动 URL

### Requirement: 日常启动直达默认配置
当存在连接配置且当前设备已设默认启动配置时，应用冷启动 SHALL 跳过任何选择界面，立即以默认配置进入 DSH Web 工作区；从点击图标到开始加载 SHALL 无需任何手动操作。首次加载是否携带 token 由平台会话策略决定。

#### Scenario: 冷启动直达
- **WHEN** 用户已配置默认启动链接，点击应用图标
- **THEN** 应用直接进入承载 DSH Web 的 WebView 并开始加载该配置的入口，无中间选择页

### Requirement: 无默认配置时进入选择
当存在连接配置但当前设备未设置默认启动配置时，应用冷启动 SHALL 展示连接配置选择页，用户选择后立即进入对应 DSH Web，并可当场将所选配置设为默认。

#### Scenario: 多配置无默认
- **WHEN** 用户添加了两个连接但未设默认，打开应用
- **THEN** 应用显示配置选择列表；用户点击其一后立即加载对应 DSH Web

### Requirement: 平台会话启动策略
冷启动与会话恢复 MUST 按平台策略执行：iOS 以保存的 token 组装启动 URL；Android 先以稳定 `baseUrl` 和已有 Cookie 进入，仅在主 frame 401 时用加密保存的凭据组装一次 token URL，二次 401 MUST 停止自动恢复并提示更新凭据。

#### Scenario: iOS 冷启动重放令牌
- **WHEN** iOS 中存在默认连接配置并冷启动
- **THEN** 首个加载请求为基础 URL 加 token 查询参数，由 DSH Web 换取会话 Cookie

#### Scenario: Android 会话有效时启动
- **WHEN** Android 中存在默认连接配置且本地 Cookie 仍有效
- **THEN** 应用以稳定 `baseUrl` 进入 DSH Web，不重放 token URL

#### Scenario: Android 401 单次恢复
- **WHEN** Android 主 frame 返回 401 且存在该连接的加密凭据
- **THEN** 应用用凭据组装 token URL 恢复一次；若再次 401，停止自动恢复并显示重新认证提示

### Requirement: 手动切换连接
应用 SHALL 提供从 WebView 页面返回连接管理/选择页的入口；切换到另一配置时，WebView MUST 销毁当前会话状态后重新以新配置启动。

#### Scenario: 切换到另一环境
- **WHEN** 用户在运行中从菜单选择另一连接配置
- **THEN** 当前 WebView 会话被清除并按新配置重新加载，不残留上一配置的 cookie 或页面状态
