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

限制：该版本未提供应用内切换图标，深浅由系统主屏幕的图标样式决定；本次未做 iOS 真机签名安装，也未改动 iOS 界面（仍是原 SwiftUI 设计）。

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
8. 当时的局域网明文 HTTP 策略（2026-12-08 已调整，见文末）：`network_security_config` 的 `base-config` 当前为 `cleartextTrafficPermitted=true`，不是仅允许回环；应用层 `CleartextGate`/`UrlNormalizer` 限制公网 HTTP、要求私有目标与逐连接同意，WebView 明文请求还需精确同源。该配置会产生 lint `InsecureBaseConfiguration` warning；真实局域网链路不能由桩测试宣称已验证。
9. 共享 WebView 回退下同主机多连接不保证账号隔离；`MULTI_PROFILE` 实际能力以设置页显示为准。
10. HTTP Basic Auth 仅进程内会话，不跨启动保存；手动拖拽排序未实现。
11. 0.3.0 及更早版本剥离的 token 已被删除，升级 0.4.0 后需重新填写一次；0.4.0 起加密保存并复用。
12. 摄像头/麦克风已在设置页提供授权入口，WebView 仅对可信 DSH Origin 放行；网页真实采集（拍照/语音）未用真实 DSH 服务验证。退出工作台的二次确认在 MI 6 通过 UI 实测。

## iOS 历史证据（未受本轮影响）

- 38 单测 + 14 UI 曾在 Xcode 27.2 / iPhone Air 模拟器通过；ShareExtension、App Group、Keychain 与系统分享 E2E 仍未用签名真机验证。
- iOS 启动 Token、证书信任与 Android V1 策略分开；不要把 Android 的“Token 加密持久化/TLS 无 pin”结论直接套到 iOS。


## 2026-12-06 iOS 功能对齐（本轮验收完成）

本节描述当前工作区实现，覆盖上文历史记录中的 iOS 指纹信任及每次启动重放令牌策略。

- 普通 HTTP(S) 与 Blob 下载在应用内处理。下载属性先拦截，避免跨源 `download` 被当作普通外链；原生下载逐跳校验精确 Origin。Blob 消息校验 WebKit 提供的 frame Origin，同源 iframe 可用，不透明来源拒绝。
- 文件使用独立临时目录与设备文件保护；导出、取消和释放会话后清理。普通外链按每个连接的开关与敏感参数清洗规则处理。
- 稳定地址与加密 Cookie 快照优先；同源主框架 401 最多用保存令牌恢复一次，密码挑战不恢复令牌。切换连接不再清空两边的 Cookie 快照。
- TLS 错误直接拒绝，旧指纹信任不再生效。HTTP 只允许回环地址或逐连接确认的私有目标，WebKit 内容规则同时限制明文子资源。
- 新增收藏、最近访问排序、桌面网页、外链开关与列表/详情清登录态；旧数据用可选字段兼容，不改持久标识。
- 新增主题色、应用内减少动画、后台预览遮盖、摄像头/麦克风授权入口、脱敏诊断和更新检查。iOS 的后台预览遮盖不阻止系统截屏；图标外观遵循系统主屏幕设置。
- 网页进程终止时提供重新加载；网页上传继续使用 WebKit 系统文件选择能力。

已取得的证据（iPhone 13 Pro，iOS 27.3）：

- 132 项单元测试通过，覆盖 URL/网络策略、迁移、下载命名与解码、更新检查等。更新请求使用受控响应验证，未把真实 GitHub API 调用记作验收通过。
- 分批真机回归累计 26 项相关用例通过：11 项 WebView、2 项会话清理、6 项 Liquid Glass、3 项连接管理/设置、4 项下载。它们来自多轮定向回归，不代表完整 UI 测试集单轮全通过。测试仅清理独立的 `DSH Parity Test` 数据。
- 完整主 App、分享扩展与 Packet Tunnel 的未签名设备架构构建通过。
- 独立直连调试包 0.6.15 已签名构建、覆盖安装并通过设备命令启动，未删除已有预览 App 数据。桌面显示名已由 `DSH UI Preview` 修正为 `DSH Connect`，设备安装信息核对一致；保留原隔离标识以沿用数据。正式工程仍保留 VPN 能力。

最后两项已完成真机复测：编辑桌面网页/外链选项后，返回触发草稿保护，“继续编辑”保留值，保存并重启后仍保留；主页面 Blob 和同源 iframe 均出现系统文件导出界面，取消后回到原网页。4 项下载用例最终同轮全部通过，包括带 Cookie 的 HTTP 下载、跨 Origin 重定向拒绝、跨 Origin 下载属性拦截，以及 Blob/iframe 导出。导出界面已验证，真实写入用户所选目录与其他文件提供者不在本轮设备验收范围。

Blob 的最后一次失败来自测试页面：内联事件中的 `URL` 解析到了 `document.URL`，调用 `createObjectURL` 抛出 TypeError；改为 `window.URL.createObjectURL` 后主页面和 iframe 均通过，无需放宽原生 Origin 校验。编辑测试修正了滚动方向与屏幕外控件零坐标的假设。设备期间出现过系统“无法验证 App”阻塞，用户完成验证后恢复测试。执行使用普通 `xctestrun`；已安装产物模式未成功执行，不作为验收证据。

真实 VPN 隧道、系统分享与网页音视频采集不在本轮已通过的设备验收范围。独立预览包仅提供直连调试，完整 VPN 签名仍需支持 Network Extensions 的开发团队。

## 2026-12-06 iOS 工作台贴边控制栏

- 工作台隐藏导航栏和标题，右上角竖排两个原生玻璃按钮：上方更多、下方返回连接主页。网页历史后退仍在更多菜单中。返回主页保留当前网页；重复返回不会继续弹出导航栈。
- 控件闲置 4 秒后收成右侧短条，轻点或从短条局部向左拖动可唤出。竖向拖动不会触发唤出；点击短条只展开控件。展开、收起和旋转不会主动重载网页，显隐不改变网页视口尺寸。
- 更多菜单打开、手指按住或 VoiceOver 使用时暂停隐藏；菜单关闭、应用回到前台后重新计时。系统文件选择器覆盖页面时延后隐藏。减少透明度和减少动画有相应回退。
- 独立直连体验包 `DSH Connect` 0.6.16 已覆盖安装，沿用原隔离标识与连接数据，主 App 与分享扩展版本号一致。

本轮 iPhone 13 Pro（iOS 27.3）证据：135 项单元测试通过；22 项相关真机用例分轮最终通过，包含 4 项新增控件交互、11 项 WebView、2 项会话清理、4 项下载与 1 项编辑保存。新增交互覆盖顺序/位置/触控尺寸、定时贴边、点击与左拖唤出、竖拖不误唤出、菜单停留、重复返回、键盘输入、草稿/滚动位置、横屏，以及返回主页后重新打开同一连接。

`WebControlsState.swift` 行覆盖率 100%，`FloatingWebControls.swift` 为 92.8%。旧回归辅助函数已改为先等贴边再唤出，避免 XCTest 定位延迟与 4 秒计时竞争；清理全部数据测试增加滚动，确保懒加载的统计行实际出现。初轮文本注入未得到完整字符串，草稿测试改用数字键盘，并在显隐前先断言输入成功。最终清理测试确认统计归零、无自动重登，冷启动不能带回旧 Cookie。

本轮不包含 iPad/Duo 真机、旧版 iOS 和 VoiceOver 开启后的专项交互验收；上述辅助功能策略有状态测试和编译覆盖。布局截图使用本地回环测试页，见 [原生控件效果](../ui-design/ios-liquid-glass-smartisan/README.md#工作台贴边控制栏)。

## 2026-12-06 首页空状态添加按钮

本轮最终范围仅为无连接记录时的中央「添加连接」：加入 `＋` 图标，复用 `DSHPrimaryActionStyle` 的系统玻璃胶囊、主题色与回退。右上角工具栏和共享按钮样式已恢复为本轮开始前的原代码；与上一份源码快照比较，界面代码仅剩空状态 actions 区域的变化。

最终实现构建与签名检查通过。在 iPhone 13 Pro（iOS 27.3）复用 `BindFlowUITests.testDuplicateTokenURLRejected`，从空状态中央按钮进入添加页、重复 Token URL 校验均通过，同时保存空状态截图供视觉核对。体验包 `DSH Connect` 0.6.17 已覆盖更新，沿用原隔离标识和用户数据。

## 2026-12-06 长按扫码与工作台手柄位置

首页中央添加按钮与右上角加号均增加约半秒长按扫码，保留两处外观、普通点击及编辑草稿保护。识别有效启动 URL 后停留首页，地址脱敏、Token 分离并加密保存；不发起校验请求，不自动打开或改变默认连接。相同地址与 Token 复用旧配置，不覆盖偏好和会话；不同 Token 创建独立配置。当时公网 HTTP 拒绝，局域网 HTTP 不因扫码自动授予明文访问许可；地址分类限制已在 2026-12-08 的调整中移除，扫码不自动授权的规则保留。

工作台控件默认下移至可移动范围的 20%。贴边短条长按后可上下拖动，松手仍贴边并保存高度比例；展开按钮沿用该高度，旋转及小窗口限制在可见范围。轻点、快速左拖仍唤出，快速竖拖不唤出；VoiceOver 增加上下移动操作。原生手势识别仅覆盖 44×72pt 短条触控区。

在 iPhone 13 Pro（iOS 27.3）上分轮通过 145 项单元测试与 9 项 UI 用例：

- 扫码 4 项：两个入口的短按、长按与取消，直接保存、重复扫码复用、无效码不创建、重启后保留且不自动打开。UI 用例使用 DEBUG 注入结果，复用实际关闭扫描页及仓库导入路径。
- 控件 5 项：原有顺序、尺寸、闲置收起、轻点与左拖、菜单暂停计时、返回，网页输入/滚动/草稿/横屏，以及新增拖动、重启记忆与顶部边界限制。长按移动不唤出、不重载或调整网页尺寸。
- `ScannedConnection.swift`、`WebControlsPlacement.swift`、`WebHandleTouchSurface.swift` 行覆盖率为 100%，当前浮层为 91%。
- Debug 与 Release 构建、最终包签名完整性检查通过。Release 二进制中无三个新增测试环境开关。`DSH Connect` 0.6.18 已覆盖安装，保持原体验包标识和连接数据。

初轮发现扫描页回调标识与首次呈现状态不同步，改为独立 item 标识后扫码用例通过；SwiftUI 组合手势拦截轻点，改用局部 UIKit 识别器后控件回归通过。一次运行被系统开发者证书信任挡住，普通启动恢复后复测通过。

本轮没有完成摄像头实扫、相机权限拒绝/不可用、VoiceOver、iPad/Duo 与旧版系统的专项真机验收。扫码自动化验证的是识别结果进入应用后的保存流程，不代表已完成真实镜头识别端到端测试。

## 2026-12-06 扫码登录失败排查与重试修复

用户报告扫码后出现「无法登录」及 `Open a DSH URL issued for this device`。已核对 `cli/src/proxy.rs`：该文案来自网关未通过设备 Token / Cookie 认证的 401 分支，不是手机型号或硬件身份校验失败。新扫码连接的净化入口先收到 401、随后同源补 Token 的正常路径，按网关根路径、相对 `./` 重定向、`dshctl_session`、`SameSite=Strict` 与持久 Cookie 规则在真机通过，包含冷启动恢复；这不能证明用户现场首次失败的具体原因。

独立复现并修复两处客户端重试缺陷：认证已失败时，返回首页再打开同一连接仍复用旧 401 页面；刷新失败页也沿用已经耗尽的自动恢复次数。现在重开失败连接会重建会话，明确刷新失败页会开始新一次尝试，每次仍最多自动补 Token 一次。正常页面保留草稿，普通刷新不重复交换 Token；没有放宽同源、TLS 或 HTTP 密码挑战边界。

回归还发现历史菜单读取 `WKWebView.canGoBack/canGoForward` 的值不会主动触发 SwiftUI 更新，导致实际已有历史时按钮仍禁用。加入 WebKit KVO 到可观察状态的同步，停止会话时移除观察，历史后退回归通过。

在 iPhone 13 Pro（iOS 27.3）分轮通过 145 项单元测试与 19 项交互：7 项扫码（包含新增严格 Cookie 登录、失败后重开、失败后刷新）、11 项 WebView，以及输入/网页按钮/滚动/横屏/草稿保持。初轮历史用例失败后单独复跑仍失败，修复状态观察后通过。一次草稿用例中测试输入框自动放大，网页按钮点击未命中，单独复跑通过；测试页输入字号固定为 16px 以减少坐标变化，调整后的用例也已通过。

本轮修改的 `RootView.open`、`WebSession.refresh`、`WebSession.updateNavigationState` 方法行覆盖率均为 100%（不代表所在完整文件或应用总覆盖率）。Debug / Release 构建通过。用户现场首次认证失败仍未复现；若有效二维码在新打开尝试中仍失败，需要结合现场 Token、入口路径、网关实例与 Cookie 过程继续诊断，不能把本轮重试修复描述为已确认解决所有首次登录失败。

最终直连体验包 `DSH Connect` 0.6.19 已沿用原标识覆盖安装并启动，原连接数据保留。

## 2026-12-06 HTTP Cookie 冷启动根因修复

用户补充确认：HTTP 地址首次扫码登录成功，关闭 App 后重开才出现网页的「无法登录 / Open a DSH URL…」，并非 iOS 开发证书弹窗。此次定位到前述问题的冷启动根因：`StoredCookie.cookie` 恢复时为普通 Cookie 写入 `.secure: "FALSE"`，Foundation 将 Secure 属性的存在本身视为 true。独立运行原始源码确认 `false → true`，新增真机单元测试及非回环 HTTP 冷启动用例在旧实现上同时失败；UI 用例精确复现首次成功、第一次冷启动失败。

修复为只有原 Cookie 的 `secure == true` 时才写入 Secure 属性，保留 HTTPOnly、域、路径与有效期。旧版可能已将错误的 Secure 标志再次写入加密快照：恢复非回环 HTTP 连接时，跳过与该主机匹配且不能用于 HTTP 的 Secure Cookie，让保存的 Token 在原有同源、单次恢复边界内建立新会话；不会将 Secure 凭据降级发送到 HTTP，也不改写 HTTPS Cookie 的安全属性。配置与 Token 不需要迁移或清空。

此前回归只使用 `127.0.0.1`，其回环行为未暴露真实局域网 HTTP 的 Secure Cookie 问题。新增用例通过 iPhone Wi-Fi 地址访问同机测试网关，明确启用测试配置的私有 HTTP 许可；首次登录后拒绝新的 Token 交换，连续三次终止和重开 App，确保通过的是加密 Cookie 恢复，而非额外 Token 交换掩盖恢复错误。另有用例种入旧错误快照，验证自动恢复后再次冷启动仍可用，且旧 Secure Cookie 从未降级发出。

最终在 iPhone 13 Pro（iOS 27.3）通过 147 项单元测试与 7 项相关 UI 回归，包含上述两个新增私有 HTTP 用例、普通 Cookie 冷启动、连接间 Cookie 隔离、扫码严格 Cookie 登录及两项登录态清理。`StoredCookie.swift` 行覆盖率 100%，Debug / Release 编译及最终包签名完整性检查通过。`DSH Connect` 0.6.20 已覆盖安装并启动，原配置和 Token 保留。


## 2026-12-08：HTTP 授权覆盖任意主机

按连接显式开启明文 HTTP 后，iOS 与 Android 均允许任意合法主机，不再按 IP 段或域名后缀筛选。未授权的非回环 HTTP 仍受阻；历史 `allowPrivateHttp` 字段和值保持兼容。扫码支持保存公网 HTTP 配置，但不会自动授予权限。此前章节描述的“公网 HTTP 始终拒绝”为历史策略，不再适用。

应用内校验、WebView 和下载使用一致的授权语义。HTTP 子资源与下载仍要求精确同源，跨端口、跨协议、跨主机的凭据和下载边界继续生效；HTTPS 证书错误仍拒绝。iOS 同时更新原生请求与 WebKit 的 ATS 能力，避免仅网页放行而原生校验失败。

本次验证：Android JVM 224/224 通过，Debug / Release 构建通过；MI 6 隔离 debug 包完整定向回归 30/30，通过最终代码的 4/4 关键复测，覆盖公网 HTTP 的显式授权保存、扫码不自动授权、实际局域网访问、会话与下载。iPhone 13 Pro 运行单元测试 151/151 通过，独立直连调试包编译及签名校验通过。新增 iOS 公网 HTTP 扫码界面用例已编译，但两次尝试均在测试驱动启用自动化模式时超时，未执行到用例步骤，不计为通过。

## 2026-12-18 发布前加固（分屏、地址隐私与远程更新）

本轮按代码审查报告修复 3 个 High / 12 个 Medium / 6 个 Low 问题，覆盖 Rust 网关 worker/watchdog/回滚/超时与锁、Android 远程更新状态机与分屏生命周期、iOS 远程更新状态机与分屏无障碍/内存降级，以及地址隐私小眼睛复位。OpenSpec 对应 `add-remote-dsh-update`、`add-workspace-split-view`、`add-connection-address-privacy` 已补记加固任务并通过 strict validate。

验证结果（当前工作树）：

- Rust CLI：`cargo test --locked --offline --manifest-path cli/Cargo.toml` → **46 passed**。
- 桌面端：`cargo test --locked --offline --manifest-path desktop/Cargo.toml` → **29 passed**。
- 网关端到端：`python3 -B cli/tests/update_gateway.py cli/target/debug/dshctl` → **通过**（含 worker watchdog、锁竞争、显式 runtime 回滚与 npm 进程组超时）。
- Android JVM：`:app:testDebugUnitTest` → **326 tests，0 failed / 0 errors / 0 skipped**；`:app:assembleRelease` 构建成功；`:app:compileDebugAndroidTestKotlin` 编译成功。
- iOS：模拟器 `CD38F238-9484-49BD-8987-A15A559AB88D` 上 `DSHAppTests` → **221 tests in 20 suites passed**。
- 本地化检查：`scripts/check-localizations.py` → 通过。
- iOS UI：`WorkspaceSplitUITests` 4 个用例最终均至少通过一次，但首次全跑有 `testCornerSwipe…` 与 `testSwipeOut…` 超时，单独重跑通过；该套 SwiftUI 合成点击/拖动仍有非确定性，不把一次全绿作为稳定验收证据。

证据边界与未完成项：

- Android 设备本轮未连接，未重跑 `androidTest` 仪器用例；Activity 级轮询、状态栏颜色、真实进程回收恢复只做了编译/JVM 单测，需有设备后补设备回归。
- iOS VoiceOver 未在开启 VoiceOver 的实体设备上验证；无障碍隔离由实现与单测覆盖。iOS 内存降级在单元测试验证了暂停/恢复状态，但未做真实物理设备内存警告注入。
- 分屏任务 `5.2` 仍未完成：iPad Pro 11 与主流 Android 四窗的 **仪器化内存/渲染/切换帧率数据** 未采集，因此 `add-workspace-split-view` 保持未归档/未 100% 状态；上一轮仅完成功能与视觉走查，不把它记为性能验收。
- 本轮未执行最终版本号变更、未重新发布安装包；仅用最新源码重建并覆盖安装了 iPad 直连预览包做启动冒烟，原连接数据保留。
