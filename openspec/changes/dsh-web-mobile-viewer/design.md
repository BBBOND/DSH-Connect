# Design

## Context

本项目从零开始，不涉及既有代码。目标载体是用户自部署的 DSH Web（`dsh --profile web`，经反向代理暴露，例如 `https://dsh.example.com:8443`）。DSH 启动时打印带 process token 的 URL，浏览器首次访问 `/` 入口时以该 token 换取签名 cookie；DSH 进程重启后 token 刷新、旧 token 失效。这两个事实决定了 App 的核心行为：保存"基础 URL + token"，在需要时用 token 换取会话；并具备失效检测与重新绑定能力。见 proposal.md 的 Why 与各 specs/ 下的行为契约。

实现范围已扩展到原生壳层、应用图标、设备能力与 iPhone Duo 自适应布局。新增的平台能力须以系统 API 和可用窗口几何为准，不得按设备名硬编码，也不得把原生控件叠加到 DSH Web 内容上。

## Goals / Non-Goals

**Goals:**

- iOS 与 Android 两个原生 App，共用同一套领域模型与行为约定，代码各自独立实现（SwiftUI / Kotlin Compose）。
- 凭据安全：整库或密文信封加密落盘，密钥由 Keychain / Keystore 保护，日志与诊断零明文。
- 冷启动到 DSH Web 加载之间零手动操作（有默认配置时）。
- 原生管理层在不同窗口形态下保持可用：短屏、双栏、半折叠与键盘弹出时不遮挡、不丢状态。
- 对自签名/私有 CA 部署，iOS 保留用户按 baseUrl 手动信任；Android V1 按统一安全策略拒绝证书错误。
- 提供系统设备能力（文件选择/下载、摄像头/麦克风）且只服务于可信 DSH Origin。

**Non-Goals:**

- 不做 DSH 协议的原生客户端（聊天 UI、会话管理等全部交给 DSH Web），App 只是壳。
- 不做多用户/云同步；配置严格本地。
- 不做 App 内代理、抓包或对 DSH Web 的任何改造。
- 第一版不做 iOS Widget / App Shortcuts / 桌面小组件等入口扩展。
- 不做本地生物识别门禁锁（Face ID 解锁进入 App）；如后续需要再立变更。
- 不把 Android V1 的 TLS / Token 策略反向套用到 iOS；双端策略差异由 specs 明确。

## Decisions

### D1. 单仓库双原生工程，不引入跨平台框架

仓库布局：

```
ios/          SwiftUI App（XcodeGen 管理工程文件）
android/      Kotlin + Jetpack Compose App（Gradle Kotlin DSL）
docs/shared/  双端共享的行为说明（token URL 规则、错误分类、状态机）
openspec/     需求与规划
```

理由：用户明确指定官方语言栈；壳层逻辑可由各端独立演进。共享部分收敛为"文档约定 + 各端镜像的领域模型"，不共享代码。

### D2. 加密存储：平台安全密钥保护密文

- iOS：连接配置库是 JSON 文档，序列化后以 AES-256-GCM 整体加密落盘；随机 256-bit 库密钥存入 Keychain（`WhenUnlockedThisDeviceOnly`，非同步），密文文件受 `NSFileProtectionComplete` 保护。卸载后 Keychain 项可能保留，应用通过不参与备份的安装标记识别重新安装并清理旧密钥。
- Android：非敏感 Profile 元数据存 Preferences DataStore；启动 token 以 Keystore 保护的 AES-256-GCM 密文信封保存，信封绑定 `profileId`、规范化 `baseUrl` 与参数名，明文不进入 Profile / StateFlow / 日志。旧 AES 库一次性迁移；迁移失败保留旧密文并显示非阻塞提示。

理由：整库方案覆盖 iOS 的多字段关系；Android 将 token 与元数据分离，避免 DataStore 中保存可跨配置复用的明文凭据。两者都满足"仅本机、仅本应用可解密"。

### D3. token URL 解析与组装：固定参数名 `token`（iOS）/ 可配置参数名信封（Android）

绑定页解析用户粘贴的启动 URL：取出凭据参数与其值，剩余部分规范化为基础 URL（保留 scheme、host、port、路径前缀如 `/ui/`、非凭据参数）。iOS 以 DSH 固定参数名 `token` 组装；Android 以密文信封中记录的参数名组装。DSH 入口交换成功后 303 跳转到清洁 `./`，"保留非凭据参数"只描述首请求行为，不承诺跳转后仍保留。

### D4. 校验与失效判定：统一错误分类，双端一致

TokenValidator 对 `{启动URL}` 发起 GET（超时 10s），按结果分类：`reachable`、`rejected`（入口 401）、`blocked`（403 栅栏/代理）、`notFound`、`untrustedTls`、`networkUnreachable`、`invalidUrl`。403 不是 token 失效；cookie 有效时即使启动 token 过期也应正常进入。Android V1 在 WebView 主 frame 401 时使用保存的 token 单次恢复，二次 401 停止自动恢复并提示更新凭据；iOS 仍按原会话模型在冷启动重放 token URL。

### D5. WebView 会话、导航与原生操作入口

- iOS：WKWebView + 系统 `WKWebsiteDataStore`/按 UUID 的持久化 store；`WKNavigationDelegate` 处理同源放行、跨源与非 http(s) 外链交系统 Safari；证书 challenge 仅在用户按 baseUrl 显式信任且指纹匹配时继续。工作区以 `NavigationStack` push 进入，返回键由系统提供；在 Duo 侧边工具栏形态下系统自动重排按钮。页面内操作（后退/前进/刷新/复制去敏地址/Safari/打开连接主页/清理登录态）收进系统「更多」菜单，不在视口绘制固定按钮。
- Android：WebView + `CookieManager`；优先 AndroidX WebKit `MULTI_PROFILE`，不支持时退回共享存储并对同主机多连接提示限制；外链由 `ACTION_VIEW` 打开；TLS 错误一律拒绝。工作台不叠加常驻原生工具栏；退出工作台前二次确认。
- 切换或删除配置时清理对应 WebView 数据；清理登录态是用户显式动作，不由普通返回触发。

### D6. 工程生成与基座

- iOS 用 XcodeGen（`project.yml`）生成 xcodeproj；最低 iOS 17，SwiftUI + NavigationStack；iOS 27.1+ 的铰链与 division region API 以可用性检查接入，低版本自动降级。
- Android 用官方 Compose 模板结构（Gradle Kotlin DSL、Version Catalog），minSdk 26、target/compile 36，MVVM（ViewModel + StateFlow）。
- Android 视觉分层：Material 3 Expressive（`MaterialExpressiveTheme`）负责原生管理层布局、排版、组件层级与 spring 动效；`io.github.kyant0:backdrop` 只负责渐变背景、玻璃材质与主操作/浮层的光学强调，且可通过设置关闭。玻璃外观包裹原生 Material 组件，保留无障碍、键盘焦点与禁用态。
- debug 构建使用独立 applicationId，避免仪器测试清理正式版数据。

### D7. 分享入口的实现

Android 通过 `ACTION_SEND` intent-filter 接收分享 URL，打开添加页预填。iOS 使用 Share Extension：用户在扩展内确认接收后，将启动 URL 加密写入 App Group 收件箱；下次打开主 App 时读取并删除收件项，预填添加页，保存仍需用户确认。真机签名链路（团队、App Group、Keychain group）是发布前置条件，未验证前不得宣称通过。

### D8. 原生设置与工作台操作

Android 设置页提供主题（系统/浅色/深色）、动态取色、液态玻璃开关、减少动画、截屏保护、脱敏诊断、全量清理、图标样式、摄像头/麦克风授权入口。每项只改原生层呈现或系统权限，不改变 DSH Web 内容、认证和连接行为。工作台退出采用二次确认，避免误触丢失当前页面状态。

### D9. 应用身份与图标

图标直接采用 DSH Icon Theme Kit 素材，不重绘字形。iOS 将 `icon-complete.svg` 栅格化为浅色 / 深色 / 着色三套 1024×1024 不透明 PNG，深浅由系统主屏幕图标样式选择。Android 通过两个 `activity-alias` 声明深/浅图标，设置中启用目标并禁用其他，`DONT_KILL_APP` 避免杀进程；组件名通过 `PackageManager` 解析，因 AGP 按 namespace 命名 alias 而 applicationId 可带后缀，禁止字符串拼接。切换状态由系统持久化。

### D10. iOS 添加连接页的宽高联合自适应

布局由当前窗口可用宽高与安全区决定，按高度优先顺序进入 `compactShort`（高 < 540pt）、`expandedTwoColumn`（宽 >= 680pt 且右栏 >= 340pt）或 `compactPortrait`。键盘出现时锁定当前布局，减少输入中重排；根 `GeometryReader` 实时测量，旋转/折叠后立即更新。iPhone Duo 半折叠使用 iOS 27.1+ `UIHinge.Status.partiallyOpen` 识别，并以 `UIView.reservedRegions(kind: .division)` 的 active region 中线作为分界线：左侧只放品牌图标，右侧放完整表单；不做 50% 硬编码，极窄窗口才对表单侧做最小宽度兜底。

### D11. 设备能力与 SAF 边界

Android 摄像头 / 麦克风权限在设置中显式请求，WebView 仅对已保存连接的可信 DSH Origin 放行采集权限。文件上传使用系统文档选择器，不申请全盘存储权限；认证 HTTP(S) 下载通过 SAF `CreateDocument`，逐跳校验 Origin 与挂载路径后才发送 Cookie，跨站重定向中止；`blob:` 等浏览器内部下载提供安全回退提示。iOS 不在本变更中增加等价原生文件/权限入口，避免扩大范围。

## Risks / Trade-offs

- [token 是 process credential，DSH 重启即刷新] → cookie 持久有效时多数重启无需重新绑定；Android 用 401 单次恢复兜底，iOS 按既有 token 重放模型运行；失效检测 + 重新绑定覆盖旧值。
- [自签名证书在各平台 API 语义不同] → iOS 仅按 baseUrl 记忆用户显式信任的指纹，Android V1 默认拒绝全部证书错误；不提供全局忽略开关。
- [URL/token 会出现在 WebView 网络栈与系统监控中] → App 日志、诊断、崩溃上报不打印完整启动 URL/token；暴露窗口仅限启动或恢复瞬间。
- [Liquid Glass 可能影响对比度] → Android 用设置开关回退到不透明 Material Surface；iOS 只在系统导航/操作层使用系统材质，不给 TextField 叠加玻璃。
- [Duo 铰链/窗口变化可能造成布局震荡] → 高度优先判定 + 键盘期间锁定布局 + 根 GeometryReader 实时更新；半折叠使用系统 division region 而非设备型号。
- [Share Extension 使 iOS 签名配置复杂] → XcodeGen 声明 App Group 与 Extension target；未做签名真机验证前保留该任务为未完成。
- [Android `MULTI_PROFILE` 依赖设备 WebView] → 不支持时退回共享存储并显示限制，不通过全局清 Cookie 伪装隔离。

## Migration Plan

全新项目，无数据迁移。首次发布即初始 schema（加密库/密文信封带版本字段预留升级）。历史 Android 0.2.0 → 0.3.0/0.4.0 的 DataStore 与旧 AES 库迁移已实测：保留配置、删除旧密文、迁移失败保留并提示。回滚策略：Git 分支按能力推进；双端安装包均通过本地安装 or 内部渠道，不涉及商店发布流程。

## Open Questions

（无 —— 影响规格或任务拆分的问题已在上述决策中收敛；未验证项列在验收记录，不作为可 defer 的设计问题。）
