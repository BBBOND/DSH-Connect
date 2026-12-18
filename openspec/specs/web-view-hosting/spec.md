# web-view-hosting Specification

## Purpose
定义 WebView 承载 DSH Web 的行为契约：token URL 组装、同源导航放行、外部链接接管、手势与状态保持，使 DSH Web 在移动端达到接近原生应用的体验。

## Requirements
### Requirement: token URL 组装启动
进入 WebView 时，应用 SHALL 按平台会话策略决定启动 URL：iOS 以"基础 URL + 保存的 token 查询参数"加载；Android 优先以稳定 `baseUrl` 与已有 Cookie 加载，仅在主 frame 401 时携带保存的凭据恢复一次。token MUST 只出现在启动或单次恢复请求中。

#### Scenario: 带 token 启动
- **WHEN** 应用以某连接配置进入 WebView
- **THEN** iOS 首个加载 URL 为基础 URL 加 token 查询参数；Android 以稳定基础 URL 进入或按 401 恢复流程加载，DSH Web 正常换取会话 cookie 并进入界面

### Requirement: 会话保持
DSH Web 通过 token 换取的会话凭据（cookie）MUST 被持久化保留：应用被系统回收或用户短暂离开后再次打开，SHALL 尽量复用有效会话直接进入界面，不重复闪烁登录流程。

#### Scenario: 短暂离开后返回
- **WHEN** 用户将应用切到后台数分钟后返回
- **THEN** WebView 保持或恢复到原页面状态，会话仍有效，无需重新走 token 交换

### Requirement: 同源导航放行
WebView 内指向该连接配置同源（相同 scheme 与 authority，含端口）的导航 SHALL 直接在 WebView 内完成；页面内发起的 API 与 WebSocket 请求 MUST 不被拦截或改写。

#### Scenario: 页面内正常操作
- **WHEN** 用户在 DSH Web 内进行对话、打开会话列表等触发 API 与 WebSocket 的操作
- **THEN** 全部同源请求在 WebView 内正常完成，无跨源拦截错误

### Requirement: 外部链接接管
WebView 内指向非该配置同源的外部链接 SHALL 由系统浏览器打开，不在应用内加载；文件下载与预览类链接 SHALL 交给系统对应处理器处理。

#### Scenario: 点击外部链接
- **WHEN** 用户在 DSH Web 内点击指向第三方站点（如文档、GitHub）的链接
- **THEN** 系统浏览器打开该链接，应用内 WebView 不发生导航

### Requirement: 基础导航手势
应用 SHALL 支持页面内前进/后退导航（系统返回手势与页面内按钮），并在刷新操作时以当前会话重新加载页面；返回到 WebView 历史起点后再返回 SHALL 离开 WebView 回到应用入口层。

#### Scenario: 后退手势
- **WHEN** 用户在 DSH Web 内已前进数页后执行系统返回手势
- **THEN** WebView 回退上一页；到达历史起点后再执行返回，退出 WebView 层级

### Requirement: iOS 工作区原生操作入口
iOS 工作区 SHALL 使用系统导航返回，并在系统工具栏的「更多」菜单中提供后退、前进、刷新、复制当前去敏地址、用 Safari 打开、连接主页与清理当前登录态。系统工具栏被移到侧边时，返回与「更多」按钮 MUST 仍可达；标题可根据工具栏位置隐藏。

#### Scenario: 侧边工具栏形态下返回
- **WHEN** iPhone Duo 将系统工具栏排到侧边
- **THEN** 返回键与「更多」入口显示在侧边工具栏，用户可返回连接主页或刷新页面

#### Scenario: 复制当前地址
- **WHEN** 用户在「更多」菜单选择复制当前地址
- **THEN** 系统剪贴板得到去掉凭据参数与敏感查询串后的可分享地址

### Requirement: 自签名证书信任
当用户连接的 DSH Web 部署使用自签名或私有 CA 证书时，应用 SHALL 提供用户手动信任该证书的途径；信任决定 MUST 被持久化且仅对该基础 URL 生效，默认行为 MUST 仍是拒绝不受信任的证书。

#### Scenario: 手动信任私有 CA
- **WHEN** 用户添加一个使用自签名证书的 DSH Web 地址并通过校验页选择信任该证书
- **THEN** 该配置后续加载正常完成；其他配置不受该信任决定影响
