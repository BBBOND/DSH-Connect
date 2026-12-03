# 验收记录

当前状态：Android V1 按 `DSH_Android_Design.md` 重做并通过本机 JVM/真机套件；真实 DSH 认证、折叠屏、Tailscale 官方 App、系统 VPN、应用内 WireGuard 隧道、Android 16/17 等外部环境验收仍未完成。未执行的验收不因桩服务通过而勾选。完整设计与实现对照见 [Android V1 设计符合性记录](android-v1-conformance.md)。

## 环境与证据边界

- Android：MI 6 真机（Android API 35 / Lineage，System WebView `156.0.8078.47`）；Gradle 8.14、AGP 8.13.0、Kotlin 2.2.20，最低 API 26，编译/目标 API 36。未使用模拟器。
- Android debug 包名 `com.bbbond.dshapp.debug`，与正式版 `com.bbbond.dshapp` 隔离；设备测试只清理/播种 debug 包，不触碰 release 数据。
- iOS：Xcode 27.2 / iPhone 17（iOS 27.2）模拟器，2026-12-02 当前工作树；最低 iOS 17。签名真机的系统分享、WireGuard 隧道与 Packet Tunnel 仍未验收。
- Android 设备测试使用本机回环桩服务（HTTP/HTTPS/自签证书），不是实际 DSH 服务；不能据此宣称真实 DSH 对话、API、WebSocket、文件预览/下载已验收。

## 最新统一验证（2026-12-02，当前工作树）

- Android JVM：**138/138 通过**，0 失败/0 错误/0 跳过。
- Android 设备：**86/86 通过**，0 失败/0 跳过（MI 6，Android API 35，全量 `connectedDebugAndroidTest`）。
- iOS 全量（单测 + UI，2026-12-02 收尾）：**136 通过 / 0 失败 / 5 跳过**（iPhone 17 / iOS 27.2 模拟器；5 条为 Duo 内屏分支）。
- CLI：`cargo test --locked --manifest-path cli/Cargo.toml` → **4/4 通过**。
- 桌面端：`LIBCLANG_PATH=<Xcode Toolchain>/usr/lib cargo test --locked --manifest-path desktop/Cargo.toml` → **12/12 通过**。
- Android lint：0 error（历史报告 34 warning；本轮未重新生成 lint 报告）。
- 收尾修复：iOS 纵向折痕表单落在折痕较宽一侧；Android/iOS VPN 失败路径等待隧道完全断开后再结束清理；根目录采用 MIT `LICENSE` 并补充第三方声明。
- 构建/设备限制：iOS 构建需先 `xcodegen generate`、Go 与 Xcode toolchain；签名真机、Packet Tunnel、真实 WireGuard/Tailscale、真实 DSH 服务与折叠屏未验证。

## 结果（历史记录）

以下是 V1 阶段的当次结果，保留作为历史快照，不代表当前工作树的测试数量。

- Android JVM：**92/92 通过**，0 失败/0 错误/0 跳过（含 13 条加密令牌存储测试）。
- Android 设备：**70/70 通过**，0 失败/0 跳过（含加密令牌冷启动、401 单次恢复、历史清理、二次 401 停止、图标样式切换与组件解析）。
- Android release：`0.6.0`（versionCode 7）签名构建成功；`lintDebug` 0 error。
- iOS：沿用既有 38 单测 + 14 UI 记录，本轮未重跑。

```sh
cd android
ANDROID_SERIAL="$TEST_ANDROID_SERIAL" ./gradlew :app:connectedDebugAndroidTest :app:testDebugUnitTest :app:assembleRelease
```

## Android 覆盖范围

| 范围 | 真机/JVM 证据 |
|---|---|
| 空库列表、默认直达、无默认列表、系统返回退出工作台 | LaunchFlow / NavigationSmoke |
| 多连接、收藏、默认、最近访问、删除/清理边界 | ProfileManagement / SessionManagement |
| DataStore、旧 AES 迁移、失败不覆盖、默认回读、Token 加密落库且无明文 | VaultRecovery / VaultCrypto / SavedToken / JVM storage 测试 |
| URL 规范化、敏感参数/fragment 剥离、Origin/挂载路径、HTTP 策略 | JVM URL/Navigation 测试与绑定页设备用例 |
| WebView 全屏、重复首载修复、401/403/404/5xx/网络、TLS 拒绝、离线提示 | WebViewHosting / WebViewInvalidation / SslTrust |
| Cookie 复用、跨主机切换、共享回退提示、MULTI_PROFILE 强制回退 | WebViewHosting / SessionManagement |
| 文件选择取消、旋转不重载、Renderer 恢复、外部链接/跨源跳转 | WebViewHosting / SessionManagement |
| SAF 下载、跨源重定向拒绝、附件 `/api` 同源允许 | Download 设备测试 + DownloadPolicy JVM |
| 设置主题/动态色/玻璃/减少动画/截屏保护/脱敏诊断/全量清理 | Settings |
| 分享 Intent 预填、剪贴板只在显式按钮读取 | ShareIntent / Clipboard |

## 旧版本迁移实测

0.2.0 release 覆盖安装 0.3.0/0.4.0 后：

- DataStore 存在一条 `NAS` 配置，`baseUrl=https://dsh.example.com:8443/`，默认标记保留；
- 旧 `dshapp_vault.bin` 已删除，`legacy_vault_imported=true`；
- 持久化内容无 token/Cookie/密码；
- 打开后真实 DSH 域名返回 `dsh web authentication required; reopen the URL printed by dsh web.`：旧版本已剥离的 token 不能恢复；0.4.0 起重新填写一次后会以 Keystore 密文保存并复用。真实 DSH 页面/WS/流式生成仍不能在本次宣称通过。

## iOS 导航与 Duo 适配

工作区此前是直接替换 `NavigationStack` 的根内容，导航栈里只有一个页面——**系统没有可返回的位置**，所以 Duo 折叠形态下看不到返回键。现按设计范式重构：

- 连接主页为栈根，工作区/编辑/设置都是 push 出来的目的地，返回键由系统提供；
- 页面内操作收进系统「更多」菜单（后退/前进/刷新/复制地址/用 Safari 打开/连接主页/清理登录态），不在视口里绘制固定按钮（设计 §2.3 C）；
- 退出工作区不再清除站点数据，只释放会话；清理登录态改为菜单里的显式动作。

iPhone Duo（iOS 27.2 模拟器）实测：侧边形态下返回 `‹` 与「更多」`⋯` 由系统排成**右侧竖向侧边工具栏**，标题随之隐藏；竖屏顶部形态保留标题。判定逻辑 `ToolbarLayout.isSideToolbar` 有单测覆盖（竖屏保留、横屏隐藏、右侧安全区被占用时同样按侧边处理）。

验证：`DSHAppTests` 41 单测通过；`DSHAppUITests` **14/14 通过**（含工作区历史/刷新/退出、会话快照恢复、编辑后重建会话、外链凭据过滤）。

## iOS 顶部工具栏

导航栏操作统一为右上角图标（原先是左上「返回」+ 右上「刷新」「连接」三个文字按钮）：

- `chevron.backward` / `arrow.clockwise` / `list.bullet`，三个按钮在 iOS 26/27 上由系统渲染成一个玻璃胶囊；
- 连接管理、重新绑定、分享导入三个 sheet 的关闭按钮也改成 `xmark`；
- 保留 `webBack` / `webRefresh` / `manageConnections` 标识与中文无障碍标签。

验证：`DSHAppUITests/WebViewUITests` 在 iPhone Air（iOS 27.0）模拟器 **10/10 通过**，含按标识点击返回/刷新/连接的用例；真机截图确认为右侧图标组。

## iOS 图标

iOS 工程此前没有任何 AppIcon（桌面显示系统占位图）。现已按素材包的 `icon-complete.svg` 栅格化并接入：

- 浅色 / 深色（iOS 18 深色图标样式）/ 着色三套 1024×1024 不透明 PNG，`ASSETCATALOG_COMPILER_APPICON_NAME=AppIcon`；
- 编译产物 `AppIcon60x60@2x.png` 与 `Assets.car` 中的 `UIAppearanceDark`、`ISAppearanceTintable` 变体均已确认生成；
- 在 iPhone 16 Pro 模拟器（iOS 18.5）安装后，主屏图标渲染正常，与 Android 同源字体和配色。

限制：iOS 没有应用内切换图标的机制，深浅由系统主屏幕的图标样式决定；本次未做 iOS 真机签名安装，也未改动 iOS 界面（仍是原 SwiftUI 设计）。

## Android 图标样式切换

设置 → 图标样式可在深色 / 浅色两套图标间手动切换，立即生效：

- `MainActivity` 不再挂 LAUNCHER 入口，改由 `.LauncherDark` / `.LauncherLight` 两个 `activity-alias` 声明，运行时用 `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)` 启停；
- `LauncherIcon.resolve()` 通过系统解析组件名（AGP 按 namespace 命名 alias，applicationId 带 `.debug`，字符串拼接会得到不存在的组件），设备测试覆盖两个 alias 都能解析且始终只有一个启用；
- 组件启停状态由系统持久化；个别启动器需要稍等或重启桌面才刷新图标。

## Android 交付包

- 文件：`dist/DSHApp-0.6.0-iconstyle-release.apk`
- SHA-256：`36dca4292b1efae7c2510b66439a9b7115957ac9ea296c2c171139d5c35ead20`
- 签名：本机 keystore，`apksigner verify` 通过；证书 SHA-256 `9e713599634e746393533a227a577b3b6b9c02b6f8783f6081afa10867b97884`。
- `android/keystore.properties` 被 Git 忽略，仓库只有模板与配置脚本。

## 未验证/已知限制

1. 折叠屏外/内屏、半折叠、平板、分屏拖拽；只跑了 MI 6 旋转。
2. Android 16/17、API 26–34、真实旧版 WebView 内核；老内核回退为测试钩子模拟。
3. Tailscale 官方 App、系统 VPN、应用内 WireGuard 隧道与路线探测、断网切换、真实 DNS 失败；真实隧道/真实 DSH 未验证，现有证据仅为分类单测/离线提示。
4. 真实 DSH 认证、Cookie 有效期、代理子路径、WebSocket、流式生成；原 NAS 会话已失效。
5. 上传成功/多选、SAF 保存通知/文件可打开性、blob 回退端到端。
6. 真实杀 Renderer、手势导航/预测返回、TalkBack/字体放大/对比度/性能基线。
7. Android 17 局域网运行时权限；目标 SDK 36，设备不具备。
8. 局域网明文 HTTP：`network_security_config` 的 `base-config` 当前为 `cleartextTrafficPermitted=true`，不是仅允许回环；应用层 `CleartextGate`/`UrlNormalizer` 限制公网 HTTP、要求私有目标与逐连接同意，WebView 明文请求还需精确同源。该配置会产生 lint `InsecureBaseConfiguration` warning；真实局域网链路不能由桩测试宣称已验证。
9. 共享 WebView 回退下同主机多连接不保证账号隔离；`MULTI_PROFILE` 实际能力以设置页显示为准。
10. HTTP Basic Auth 仅进程内会话，不跨启动保存；手动拖拽排序未实现。
11. 0.3.0 及更早版本剥离的 token 已被删除，升级 0.4.0 后需重新填写一次；0.4.0 起加密保存并复用。
12. 摄像头/麦克风已在设置页提供授权入口，WebView 仅对可信 DSH Origin 放行；网页真实采集（拍照/语音）未用真实 DSH 服务验证。退出工作台的二次确认在 MI 6 通过 UI 实测。

## iOS 历史证据（未受本轮影响）

- 38 单测 + 14 UI 曾在 Xcode 27.2 / iPhone Air 模拟器通过；ShareExtension、App Group、Keychain 与系统分享 E2E 仍未用签名真机验证。
- iOS 启动 Token、证书信任与 Android V1 策略分开；不要把 Android 的“Token 加密持久化/TLS 无 pin”结论直接套到 iOS。
