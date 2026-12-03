# DSH Connect iOS — Gate 0 工程审计基线

> 历史快照：本文件记录 2026-11-22 的 Gate 0 审计，不代表当前工作树版本、提交或测试结果。当前状态以 `docs/shared/acceptance.md` 的“最新统一验证”为准。

- 审计日期：2026-11-22
- 审计范围：现有 iOS 工程只读盘点；未修改任何业务代码、Bundle ID、Keychain、存储或网络逻辑
- 工具链：Xcode 27.2（27B52），XcodeGen 2.46，部署目标 iOS 17.0
- 当前分支/提交：`main` / `39e963a`；工作区仅有未跟踪的 `docs/dshapp/` 设计包
- 结论：工程可构建；自动化单测通过，UI 测试存在 1 条既有焦点不稳定用例；v2.1 首页/Duo/原生兼容仍有明确差距，需按 Gate 推进

## 1. App 入口与导航

| 项 | 事实 |
|---|---|
| 入口 | `ios/DSHApp/DSHAppApp.swift`：`WindowGroup { RootView() }` |
| 导航 | `RootView` 内 `NavigationStack(path:)`，`AppRoute = workspace / edit / settings` |
| 连接主页 | `ProfileListView`；空库时显示空状态 + 添加按钮 |
| 工作区 | `WebViewContainer` push 进入；系统返回 / 「更多」菜单 |
| 绑定/编辑 | `BindView`（v1.1 宽高联合布局）；保存后打开工作区 |
| 设置 | `SettingsView`（清理数据、关于） |
| 分享 | `ShareExtension` + `ShareInbox`，App Group 暂存 |

当前展示名为 **DSH Connect**。基线使用的 Target/Scheme `DSHApp`、Bundle ID `com.bbbond.dshapp` 与 Share Extension `com.bbbond.dshapp.share` 均继续使用。

## 2. Profile 与持久化

`ConnectionProfile`（`ios/DSHApp/Model/ConnectionVault.swift`）字段：

- `id: String`、`name`、`baseUrl`、`credentialParamName`（固定 `token`）
- `token: String?`
- `status: ok | invalid`
- `createdAt`、`updatedAt`
- `trustedCertFingerprint`、`trustedOrigin`
- `cookies: [StoredCookie]?`（加密快照）

`ConnectionVault`：`version=1`、`profiles`、`defaultProfileID`；`validate()` 强制版本 1、ID 唯一、默认存在、`baseUrl` 已规范化。

**缺失（v2.1 需要的展示数据）**：`connectionKind`（direct/Tailscale/VPN）、`lastOpenedAt`、`authHint`、`isDefault`（由 `defaultProfileID` 表达，非字段）。当前首页不能真实展示“连接方式 / 上次打开”，课程不能编造。

## 3. Token、Keychain、加密与 Cookie

- 解析：`ios/DSHApp/Token/TokenURL.swift` 固定参数名 `token`，拒绝 userinfo / 重复 token，剥离 fragment 与敏感 query，保留安全路径。
- 校验：`TokenValidator` 七类：reachable / rejected / blocked / notFound / untrustedTls / networkUnreachable / invalidUrl。
- 加密：`VaultCrypto` AES-256-GCM 整库加密；Keychain service `com.bbbond.dshapp.vault`，account `vault-key`，`WhenUnlockedThisDeviceOnly`、非同步。
- 文件：`Application Support/DSHPrivate/vault.bin`；安装标记同目录 `installed`；旧库 `dshapp_vault.bin` 迁移失败保留原密文。
- 分享密钥：service `com.bbbond.dshapp.share-key`，App Group `group.com.bbbond.dshapp`。
- Cookie：每个 `WebSession` 用 `.nonPersistent()` WK store；Cookie 由 `WKHTTPCookieStoreObserver` 增量写入加密库快照；冷启动回填。
- 风险：Cookie 快照与整库同一把 Keychain 密钥；切换连接会清旧/目标快照（`RootView.open`），失败路径目前 `try?` 忽略，可能带旧快照切换。

## 4. WKWebView 生命周期

- `WebSession` 每个 profile 一个实例；`WebViewContainer` 只渲染 `session.webView`，`WebSession` 持有 WKWebView 与 delegate。
- 启动：回填 Cookie 后组装 token URL 加载；刷新不重放 token；外链同源放行、跨源取消并按 `safeExternal` 交系统。
- 401：主 frame 401 标 `invalid` 并提示重新绑定；403 独立提示，不标失效。
- 退出：`release()` 保留站点数据（非持久 store + 加密快照）；显式「清理登录态」才 `clear()`。
- 切换：`RootView.open` 先持久化旧 Cookie、清旧+目标快照、`clear()` 旧 session，再新建；`switching` 期间丢弃并发打开请求。
- 折叠/旋转：主页布局变化不触碰 WebView；工作区视图重排不重建 session（同一 `WebSession` 引用）。

## 5. 网络与安全

- 仅使用系统网络栈；无自建 VPN、无 Tailscale SDK、无代理逻辑；连接方式只是元数据（当前模型甚至没有该字段）。**这是 2026-11-22 Gate 0 历史快照；当前实现已具备 Tailscale 官方 App、系统 VPN、应用内 WireGuard 隧道与路线探测，详见 README 的 VPN 章节。**
- ATS：`NSAllowsArbitraryLoads=false`、`NSAllowsLocalNetworking=true`、`NSAllowsArbitraryLoadsInWebContent=true`；仅本地网络例外。
- iOS TLS：`didReceive challenge` 支持用户核对 SHA-256 指纹后按 origin 持久化信任；未信任默认取消。
- 日志：未发现 token/完整 URL 打日志；诊断信息脱敏（设置页保持简单）。

## 6. iPhone Duo / 多窗口

- `ConnectionsHomeLayout.swift`：`UIView.reservedRegions(kind: .division/.occlusion)`（iOS 27.1+），只取 active region；GeometryReader 量当前窗口；当前实现为可用宽 < 520pt 或可用高 < 480pt → compact，普通 split 最小宽 520pt，820pt 仅为 regular 内容最大宽度；`DSH_TEST_FORCE_SPLIT` 仅 DEBUG 用于截图。
- `ProfileListView`：分栏左「已保存连接」整卡、右详情卡；选中项 `@SceneStorage`。
- `BindView`：`UIHingeInteraction` 识别 `partiallyOpen`，按 division region 中线分栏；外屏/内屏按宽高降级；键盘期间锁定模式。
- 未验证：外屏竖/横、半折叠的实际首页布局与折叠录屏。Duo 专用运行时当前黑屏；`devicehubctl` 已安装但当前执行终端缺少 Accessibility 权限。
- **风险**：`UIHingeInteraction` 分栏详情内嵌 TextField 在当前 Duo 模拟器无法获得键盘焦点；用原生 `NavigationSplitView` + 普通 TextField 可复现，暂未启用内联编辑，编辑仍整页 push。

## 7. 原生能力差距（对照 SOP P0/P1）

- 文件上传：无 `UIDocumentPicker` / `<input type=file>` 的 WKUIDelegate 处理。
- 文件下载：无 `WKDownloadDelegate` / SAF 等价保存流程。
- 摄像头/麦克风：无 `WKUIDelegate` 媒体采集权限处理，无 `NSCameraUsageDescription` / `NSMicrophoneUsageDescription`。
- 外部链接：已按同源/跨源分流系统打开；`mailto/tel` 等 scheme 未见显式测试。
- 弹窗/窗口：无自定义 `window.open` 处理；WKWebView 默认可能不完整。
- 这些是 v2.1/SOP 的原生兼容项，不是主页 UI 任务，需单列 Gate 6。

## 8. 构建与测试基线

- 构建：`xcodebuild -scheme DSHApp -destination "id=$TEST_SIMULATOR_UDID" build` 成功。
- 单元测试（Swift Testing）：**74/74 通过**。
- UI 测试：**13/14 通过**；失败为 `ManageFlowUITests.testAddEditDeleteWithConfirm` 在改名时 `nameField` 无法获得键盘焦点（模拟器键盘/焦点不稳定），与主页重构无直接关系；需在 Gate 3/7 修测试或改用更稳定的输入路径。
- 设备/模拟器：iPhone 17 Pro（iOS 27.0）用于紧凑形态；Duo 专用运行时黑屏，无法跑折叠/半折叠。
- 当前无 `feature/connections-home-v2` 功能分支；Gate 1 前应创建。

## 9. 与 v2.1 的主要差距

1. **品牌**：UI 和 `CFBundleDisplayName` 采用当前产品名。改名范围为展示文案和文档。
2. **默认卡**：当前普通卡片仅“默认”文字标记；缺少 v2.1 的独立默认卡层级、打开按钮/元数据布局（部分已具备，但信息不完整）。
3. **最近打开 / 连接方式 / 鉴权提示**：模型没有可靠字段，当前显示“未记录”；Gate 1 决定是否新增可选字段与 schema v2 迁移，或按 v2.1 允许隐藏。
4. **分栏详情**：已按参考稿改为左右整卡 + 详情信息行；但编辑仍是整页 push（内联编辑被焦点问题阻塞）。
5. **原生兼容**：文件上传/下载、摄像头/麦克风、window.open 未实现。
6. **搜索**：仅在 ≥8 连接时显示，未做完整 P1 行为/测试。
7. **测试覆盖**：主页 0/1/多连接、默认卡、分栏选中、菜单删除/设默认缺少独立 UI 用例；现有 ManageFlow 有一条不稳定用例。

## 10. 建议 Gate 计划（待批准）

- **Gate 1（契约/数据）**：确认是否新增 `connectionKind/lastOpenedAt/authHint`；若新增，设计 schema v2 可逆迁移与回滚；确认品牌只改展示层。产出数据契约与测试。
- **Gate 2（仓库/动作层）**：把首页排序、选中、打开/编辑/默认/删除/复制收敛到可测试的 ViewModel/Action 层；保持 `ProfileRepository` 事务语义；补单测。
- **Gate 3（紧凑主页）**：按 v2.1 完成默认卡 + 其他连接卡、0/1/多状态、菜单/删除/默认/复制；补 UI 测试并修复现有 flake。
- **Gate 4（分栏）**：完善宽屏左右整卡、选中保持、详情操作；评估内联编辑是否在真机可用，否则保持 push 并记录。
- **Gate 5（Duo）**：用 `devicehubctl`（需 Accessibility 授权）验收外屏竖/横、内屏竖/横、半折叠；补折叠/展开录屏；验证 WKWebView 不重建。
- **Gate 6（原生兼容）**：文件上传/下载、摄像头/麦克风、window.open、外链 scheme；全部以现有 DSH Web 行为为准。
- **Gate 7（测试/性能）**：TEST-MATRIX 全跑、无障碍、Dynamic Type、深色、录屏与截图矩阵。
- **Gate 8（发布）**：签名/Archive、回滚方案、最终报告。

## 11. 需要负责人确认

1. 是否新增 `connectionKind/lastOpenedAt/authHint` 字段（需 schema v2 迁移），还是保持现状并隐藏无数据行？
2. 品牌更新是否只涉及展示名和文案，并沿用现有 Target、Bundle ID、Keychain 和 App Group？
3. 是否批准创建 `feature/connections-home-v2` 分支并从 Gate 1 开始？
4. Duo 验收需要给执行终端授予 Accessibility 权限，或改为真机；否则外屏/半折叠截图与录屏只能标 BLOCKED。
5. 内联编辑焦点问题：Gate 4 允许保持整页 push，还是要求先在真机复测后决定？

## 12. 回滚边界

- 本轮未改代码，无回滚动作。
- 后续每个 Gate 独立提交；数据 schema 变更必须先备份加密库并提供降级路径；不改 Bundle/Keychain/App Group/存储标识。
## 13. Gate 1 决策（2026-11-22 负责人确认后）

- **不新增** `connectionKind/lastOpenedAt/authHint` 字段，不升 schema；现有加密库格式与迁移路径保持不动。
- 首页对应信息行显示「未记录 / HTTPS / 未进行实时在线检测」，不伪造最近打开或在线状态。
- 品牌更新只涉及展示名和文案。Bundle ID、Target/Scheme、Keychain service/account、App Group、URL scheme 和存储目录沿用现有值。
- 主 App 的 `CFBundleDisplayName` 和设置页使用 **DSH Connect**，分享扩展显示「保存到 DSH Connect」。
- 已创建 `feature/connections-home-v2` 分支。

## 14. Gate 3–5 当前实现（本轮已验证）

- 紧凑主页：0/1/3 连接、默认标记、菜单管理、删除确认、空态；iPhone 竖/横截图与 XXL 已采集。
- 宽屏分栏按 v2.1 参考稿：左「已保存连接」整卡列表，右详情卡（Logo/名称/蓝色地址/标签/打开·编辑·更多操作/信息行）；侧栏按窗口比例收缩，操作按钮可换行。
- Duo：`devicehubctl` 已可用；外屏竖/横、内屏竖/横、半折叠书本（浅/深）均实拍，展开↔半折叠录屏已归档。
- 测试：UI **14/14**、Swift Testing **74/74**；`ManageFlow` 的改名输入已改为不依赖键盘的编辑保存路径，消除模拟器焦点 flake。
- 仍缺：Gate 2 独立 ViewModel/Action 层（当前仍在 View 内）、原生文件/媒体/window.open、VoiceOver 完整走查、真实 DSH 服务、内联编辑（平台焦点阻塞）。
