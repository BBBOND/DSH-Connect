# Android V1 设计符合性记录

来源设计：`DSH_Android_Design.md`（V1.0，2026-11-18）。本记录只描述 Android 客户端；iOS 不在本次重写范围。

## 1. 结论

Android V1 已按设计文档的主边界重做，并按用户后续明确要求覆盖“启动令牌不持久化”：连接元数据与非敏感偏好进入 Preferences DataStore；启动令牌以 Keystore AES-GCM 密文信封保存；WebView 是沉浸式全屏，不叠加常驻原生工具栏；TLS 错误一律拒绝；文件上传/下载走 SAF；支持 Renderer 恢复、窗口自适应、主题/动态色/减少动画/截屏保护与脱敏诊断。

本机可验证范围内，JVM 测试与 MI 6 真机仪器测试全部通过。折叠屏、Tailscale 官方 App、系统 VPN、应用内 WireGuard 隧道、Android 16/17、真实 DSH 认证/WS/流式生成等需要外部设备或凭据的场景，未执行就不能算通过，列在 §5。

## 2. 设计条目与落地位置

| 设计条目 | 实现 | 证据/边界 |
|---|---|---|
| §1 零侵入 WebView | 不修改 DSH DOM/CSS/JS，不注入 Bridge，不代理聊天协议 | WebView 只负责容器；`shouldInterceptRequest` 未用于改写页面 |
| §2.3 页面结构 | 连接列表、添加/编辑、全屏工作台、错误浮层、设置 | 旧“选择页”合并进列表；空库直接显示列表空态 |
| §3 生命周期 | 单活动 WebView、Activity `configChanges`、Compose 外持有实例 | 旋转不重载用例通过；折叠未实测 |
| §4.1 Profile Schema | `ConnectionProfile` 增加 connectionMode/authPreference/webProfileId/favorite/lastOpenedAt/customUserAgent/openExternalLinksInBrowser/desktopSite/allowPrivateHttp | 见 `model/ConnectionVault.kt` |
| §4.2 DataStore | Preferences DataStore 存元数据；token 只存 Keystore 加密信封（`encryptedCredential`），Profile/StateFlow 仍无明文 | 当前 138 单测含加密/重建解密/无明文/地址变更丢弃/失败不覆盖 |
| §4.3 URL 规范化 | 去 fragment、剥离 token/access_token/code/password/session 等；保留路径/尾斜杠；拒绝 userInfo/非法端口 | `token/UrlNormalizer.kt`、`TokenUrlTest` |
| §4.4 操作语义 | 编辑 Origin/路径变化提示重新认证；删除按隔离能力处理；清登录状态分模式 | shared 模式不全局清 Cookie，避免误伤同主机连接 |
| §5 三种连接方式 | 直连/Tailscale 官方 App/系统 VPN/应用内 WireGuard 隧道作为路径选择与错误提示；建立或验证当前 VPN 后才打开工作台，路线探测在 `VpnRoute`/`VpnWorkspaceGate` | 真实隧道/真实 DSH 未实测，不能记为 PASS |
| §6.1/6.2 认证 | 令牌加密保存；首次用临时入口，之后 baseUrl/Cookie，主框架 401 才恢复一次；网页登录原样保留 | `TransientEntries`、加密信封 Origin 绑定、401 单次重试与历史清理设备用例 |
| §6.3 Cookie | 默认 Cookie、DOM Storage、数据库；第三方 Cookie 关闭；flush on pause | Cookie 由 Chromium 管理，不复制到 DataStore |
| §6.4 多 Profile | 能力检测 `MULTI_PROFILE`；WebView 创建后、任何设置/加载前 `setProfile`；不支持时回退共享并提示 | 真机/测试含强制回退用例；实际内核能力以设置页“连接隔离”显示 |
| §7.1 基本配置 | JS/DOM Storage 开；file/content 访问最小化；Mixed Content 拒绝；调试不输出 Cookie | TLS 不忽略；外部 scheme 按白名单处理 |
| §7.2 Renderer | `onRenderProcessGone` 清理并展示恢复；用户确认后创建新 WebView | 测试钩子走同一恢复路径；真实杀进程未执行 |
| §7.3 上传 | `ACTION_OPEN_DOCUMENT`，多个文件、取消恰好回调一次、只接受 `content://` | 取消路径设备测试通过；成功/多选未实测 |
| §7.3 下载 | SAF `CREATE_DOCUMENT`；逐跳精确同源校验；跨源立即中止；Blob/data 内容经同源消息桥保存，原始地址不转交外部应用；不提交 HTTP 密码凭据，401 直接失败 | 回归测试覆盖文件名边界、消息来源、缓存隔离、Cookie 下载与密码挑战拒绝；设备执行记录见下文 |
| §7.4 导航 | 精确 Origin + 挂载路径；同源跳出挂载仅用户手势；外部 http(s) 仅手势交系统；`javascript/file/intent` 拒绝 | `NavigationPolicy`/`TrustScope` 单测与设备用例 |
| §8 自适应 | 连接列表按窗口宽度 1/2/3 列；WindowInfoTracker 折叠信息避让；WebView 连续 resize | 旋转设备通过；折叠/平板/分屏未实测 |
| §9 原生设计 | Material 3 Expressive + 动态色；Liquid Glass 仅在管理层且可关闭；工作台无工具栏 | 列表/设置/绑定页；WebView 只有错误/离线/隔离提示浮层 |
| §11 安全 | 启动令牌不落盘；TLS 一律拒绝；SAF 最小权限；诊断不含 URL/Token/Cookie/连接名；可选 FLAG_SECURE | token/DataStore/日志断言；TLS 默认拒绝设备测试 |
| §12.3 可观测性 | 设置页诊断：Android/WebView/网络/隔离能力/连接数，一键复制脱敏文本 | Settings 设备测试断言不含敏感字段 |
| §13 测试 | JVM 138、设备 86（2026-12-02 当前工作树）；WebView 桩服务覆盖握手/Cookie/导航/错误/下载/上传取消/旋转/Renderer/加密令牌恢复/退出二次确认 | 见 §3；未测项见 §5 |

## 3. 最新统一验证（2026-12-02 当前工作树）

- 设备：MI 6，Android API 35（Lineage），System WebView `156.0.8078.47`；未使用模拟器。
- JVM：`./gradlew :app:testDebugUnitTest` → **138/138 通过**。
- 设备：`ANDROID_SERIAL="$TEST_ANDROID_SERIAL" ./gradlew :app:connectedDebugAndroidTest` → **86/86 通过，0 失败/0 跳过**。
- 构建：`:app:assembleRelease` 成功；`:app:lintDebug` 0 error。
- 覆盖分布：LaunchFlow 5、NavigationSmoke 1、ProfileManagement 9、WebViewHosting 11、WebViewInvalidation 5、SessionManagement 4、Settings 2、Clipboard 1、ShareIntent 1、SslTrust 2、VaultRecovery 4、VaultCrypto 5、Download 4。

### 旧版本迁移实测

把 0.2.0 release 覆盖安装为 0.3.0/0.4.0 后：

- DataStore 中只有一条 `NAS` 配置，`baseUrl=https://dsh.example.com:8443/`，`defaultProfileId` 保留；
- 旧 `dshapp_vault.bin` 已被清除，`legacy_vault_imported=true`；
- 持久化 JSON 中无 token/Cookie/密码；
- 打开连接进入真实 DSH 域名，但旧版本剥离的 token 已不存在，DSH 返回 “dsh web authentication required; reopen the URL printed by dsh web.”。这说明迁移保留配置、未重放旧令牌；0.4.0 起重新填写一次后会加密保存并复用。真实认证/WS/流式生成因此未在本轮完成。

## 4. 关键取舍

1. **Token 加密持久化（用户明确覆盖设计 §6.1）**：token 用 Android Keystore 保护的 AES-GCM 加密后存入 DataStore，绑定 profileId、规范化 baseUrl、参数名；Profile/StateFlow/日志不出现明文。打开时先 baseUrl/Cookie，主框架 401 才用保存令牌恢复一次；服务端撤销/更换后仍需更新新值。0.3.0 之前剥离的 token 无法恢复。
2. **TLS 无 pin/无“继续”**：删除了旧 `SslTrustPolicy` 与证书指纹信任 UI；自签证书只能由设备级 CA 信任，应用内不提供绕过。
3. **工作台无原生工具栏**：正常页面没有原生刷新/管理按钮；系统返回先走网页历史，历史起点回列表。刷新只在错误/离线面板提供，符合 §9.1。
4. **共享回退不模拟隔离**：不支持 `MULTI_PROFILE` 时不按 Origin 清 Cookie 来假装隔离；删除连接只删配置，避免误伤同主机其他连接。单连接清登录状态会明确告知无法精确清理。
5. **下载同源任意路径**：设计 §7.3 要求认证下载，§7.4 的挂载路径主要约束页面导航。DSH 附件/API 常在 `/ui/` 外，因此下载保留“精确同源”硬边界、逐跳校验和不转发 Cookie，但不限制路径前缀。

## 5. 未验证/已知限制

- 折叠屏外/内屏、半折叠、8–12 英寸平板、分屏拖拽：未实测；仅有旋转和窗口宽度自适应。
- Android 16/17、API 26–34、真实旧版 WebView 内核：未实测；老内核回退通过测试钩子模拟，不等同真实内核。
- Tailscale 官方 App、系统 VPN、应用内 WireGuard 隧道与路线探测、断网切换/DNS 失败：真实隧道/真实 DSH 仍未验证；已有证据仅为失败分类单测与离线提示。
- 真实 DSH 服务端认证、Cookie 有效期、代理子路径、WebSocket/流式生成：未通过本轮真实服务验证（原 NAS 会话失效）。
- 文件上传成功/多选、SAF 保存 UI/通知：尚未完整验收。Blob 下载不再提供外部浏览器兜底；安全消息通道不支持时提示升级 WebView。
- 真正杀 Renderer 进程、手势导航/预测性返回、TalkBack/字体放大/对比度/性能基线：未执行。
- Android 17 `ACCESS_LOCAL_NETWORK` 运行时权限：目标 SDK 36 未涉及，设备也不具备。
- 明文 HTTP：`network_security_config` 的 `base-config` 当前为 `cleartextTrafficPermitted=true`，并非仅允许 localhost/127.0.0.1/10.0.2.2。应用层 `CleartextGate`/`UrlNormalizer` 负责边界：HTTPS 放行；回环 HTTP 视为设备内部地址；其他 HTTP 必须逐连接勾选 `allowPrivateHttp`，授权后允许任意合法主机，不限制 IP 段或域名后缀（2026-12-08 调整）；WebView 中的明文请求还须与已选连接精确同源。系统级放行会产生 lint `InsecureBaseConfiguration` warning；这是已知安全边界，不能写成“局域网 HTTP 不能加载”或据桩测试宣称真实局域网链路已验证。
- `MULTI_PROFILE` 的实际可用性依赖设备 WebView 内核；设置页显示实际策略。共享回退下同主机多连接无法保证账号隔离。
- 不支持 HTTP Basic/Digest 等原生用户名、密码认证。WebView 的认证回调缺少挑战 URL、scheme、port 与主框架标记，无法证明挑战的精确 Origin，因此一律取消；不弹出密码框、不保存密码、不调用 `HttpAuthHandler.proceed`。原生下载也不提交 HTTP 密码凭据或重试密码认证。DSH Token/Cookie 与网页表单登录保留；密码挑战不触发保存令牌的恢复。
- 手动拖拽排序未实现；列表按“收藏 → 最近访问 → 名称”稳定排序。
- 0.3.0 之前版本剥离过 token；升级 0.4.0 后需要重新填写一次，0.4.0 起加密保存并复用。
- 将 0.2.0 升级到 0.3.0 时，若内核支持独立 Profile，旧共享 Cookie 不会迁移，可能需要重新认证一次；这是隔离策略的预期代价，未做 Cookie 复制。

## 6. 2026-12-05 下载与认证修复

本次修复限定 Android，最终边界如下：

- **HTTP 认证**：`onReceivedHttpAuthRequest` 一律取消。删除原生用户名/密码弹窗、凭据仓库和下载密码重试，不再根据页面地址猜测挑战来源。主框架遇到 Basic/Digest 等挑战显示“不支持此登录方式”，不回放保存的 DSH 启动令牌；普通 401 与 Bearer 挑战仍保留既有的单次 Token 恢复。正常 Cookie 会话、网页表单登录与 Cookie 下载保持原有路径。
- **Blob 能力**：同时要求 `WEB_MESSAGE_LISTENER` 和 `DOCUMENT_START_SCRIPT`，任一能力缺失或注册失败均不安装下载桥。删除 `onPageFinished` 晚注入路径，在开始加载时即同步不支持状态，保持应用内提示，不转交外部应用。
- **并发下载**：解码尚未完成、或前一个文件还在等待保存时，后一个下载明确提示繁忙，不静默丢弃或覆盖前一个文件，也不建立无上限队列。
- **文件名与缓存隔离**：超长文件名/扩展名按总长度截断并保护 Unicode 代理对；每次打开都创建独立缓存目录，旧 URI 不能读取后来同名文件的内容。
- **文件缓存**：24 小时是下次准备副本时使用的过期阈值，不是自动销毁时间。通过 Intent 授予的只读 URI 权限通常随接收方 Activity 栈结束而失效，与缓存阈值不同。保持兼容的按需清理，不在退出工作台或刚发出“打开”Intent 后立即删除文件，避免中断查看器。

依据：[Android HTTP Auth 回调定义](https://developer.android.com/reference/android/webkit/WebViewClient#onReceivedHttpAuthRequest(android.webkit.WebView,%20android.webkit.HttpAuthHandler,%20java.lang.String,%20java.lang.String))、[Chromium 回调实现](https://raw.githubusercontent.com/chromium/chromium/main/android_webview/browser/aw_http_auth_handler.cc)、[FileProvider 临时授权说明](https://developer.android.com/reference/androidx/core/content/FileProvider)。

| 检查 | 结果 |
| --- | --- |
| JVM 单元测试 | 214/214 通过，0 失败、0 跳过；删除了已移除密码认证能力的旧用例，补充挑战类型和错误提示用例 |
| MI 6 / Android API 35 相关设备回归 | 47 个独立用例最终通过；覆盖 HTTP 认证 4、下载 8、下载桥 6、工作台 Blob 1、缓存 1、保存令牌 9、会话失效 5、导航 2、WebView 容器 11 |
| Debug 构建 | `assembleDebug`、`assembleDebugAndroidTest` 通过 |
| Android Lint | 0 错误，32 条既有警告 |

设备完整一轮 47 项中有 46 项通过；新增 Bearer 用例因未等待 Compose 页面就绪而超时，补齐等待后 HTTP 认证 4/4 复测通过，生产代码未因此调整。认证用例验证 Basic/Digest 与手动重试均不显示密码框、不发送 Authorization、不回放保存令牌，而 Bearer 挑战仍能恢复 DSH Token 一次。

设备用例使用回环桩服务器和独立 Debug 包，不代表真实 DSH、真实旧内核或完整 SAF 保存/外部文件查看流程已验收。
