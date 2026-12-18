# Tasks

## 1. 发行资产与更新状态

- [x] 1.1 固定 Android 和 macOS 发行渠道的资产命名、校验格式和来源匹配规则，兼容当前 CLI JSON。用已有发行样本与缺失、重复、错平台、预发行或失效资产 fixture 验证。
  - 完成：Android 以 REST API 真实 Release 元数据确认精确且唯一的 APK + 同名 `.sha256`（HTML 302 兜底不推导资产，只给发布页），并校验资产 URL 固定仓库路径与可信发布页（`ReleaseMetadataTest`/`ReleaseAssetsTest`/`ReleaseRedirectTest` 覆盖缺失/重复/错平台/预发行/伪造资产/非法 URL）；桌面 `self_install::select_macos_asset`/`parse_checksum_file`/重定向策略单测覆盖对应 fixture（macOS CLI 契约问题由桌面/CLI 分支另行修复，本分支未改 desktop/cli selfupdate）。
- [ ] 1.2 为两端实现独立的下载、校验和待安装状态，加入体积上限、总时限、受限重定向、取消、错误文案与临时文件清理。用慢响应、断线、磁盘满、错误摘要、跨域跳转和重复操作回归；核对网络请求与日志无工作区凭据。
  - 已实现两端受限下载、体积/时限、重定向白名单、取消、分类错误、临时文件/过期候选清理与待安装记录；Android 新增 `UpdateDownloaderTest`（假 HttpURLConnection：302/CDN、非法跳转与降级、Content-Length/流式上限、读取超时/总时限、取消、摘要错误、404/网络错误、临时文件清理、无 Cookie/Authorization）、`UpdateStatePolicyTest`/`UpdatePendingStoreTest`/`InstallResultReceiverTest` 与真实签名 APK fixture 测试；桌面侧由桌面/CLI 分支处理。磁盘满故障注入与真机/真实慢响应端到端未在本机执行，保留未勾。

## 2. Android GitHub APK 更新

- [x] 2.1 迁移安装来源权限到适用的发行变体，增加独立 FileProvider 路径及 APK 包名、签名、版本码、ABI、最低系统的预检。验证 debug/商店配置、错包名、签名不符、降级候选和不兼容设备均不会进入安装。
  - 完成：`REQUEST_INSTALL_PACKAGES` 与 `InstallResultReceiver` 仅声明在 `src/release/AndroidManifest.xml`；`-PdshUpdateChannel=store` 通过 sourceSets 切换到 `src/release-store/AndroidManifest.xml`，合并 manifest 不含权限/接收器/provider/APK 查询项，debug 合并 manifest 也不含；更新专用 FileProvider 已移除（`update-apk/` 只存最终文件、`update-tmp/` 存临时文件），`ApkPreflightTest` 覆盖包名、split、debug/testOnly、多签名/轮换谱系、ABI、minSdk、versionName、versionCode、跨渠道；`ReleaseMetadataTest`/真实签名 APK fixture（JVM 结构测试 + instrumented `ApkFixtureInstrumentedTest`）与本地 store/github/debug 合并 manifest 校验通过；CI 已断言 store/debug 清单。
- [ ] 2.2 接通 `PackageInstaller`、安装来源授权和状态回调，验证系统确认、拒绝、取消、设备管理员限制与进程被系统替换后的状态对账。只在受测的必要情况下启用 FileProvider Intent 兜底，并验证 URI 权限范围与回收。
  - 代码已实现并收敛：仅 `PackageInstaller.Session` 主路径，已移除无法可靠识别系统安装器的 `ACTION_VIEW`/FileProvider 兜底与 URI 授权；接收器校验 action + 双 session 绑定，确认 Intent 只允许系统安装器/权限控制器包；失败/取消持久化 `failed`/`cancelled` phase 与原因，reconcile 串行化/generation 防覆盖，取消可重试安装，悬挂会话 30 分钟后 abandon；`InstallResultPolicy`/`UpdateStatePolicyTest`/`InstallResultReceiverTest`/`UpdatePendingStoreTest` 覆盖状态机、并发恢复、session/Intent 绑定与 TTL/路径校验；系统确认/拒绝/策略阻止/进程替换的真机或模拟器端到端未在本机执行，保留未勾。
- [ ] 2.3 在最低支持 API 和一台当前 Android 真机用相同测试签名覆盖安装，验证原连接、凭据和偏好可读。补发行 APK 签名及版本码校验说明、安装取消和失败的用户指引。
  - 文档已补（`docs/app-updates.md`、`docs/RELEASING.md`：签名/versionCode 核对、取消/失败/授权/策略阻止指引）；本机无 Android 真机，覆盖安装实测未执行，保留未勾。

## 3. iOS/iPadOS 系统渠道

- [x] 3.1 按构建渠道生成更新动作。验证源码构建只提供发布说明与签名安装帮助，配置 App Store/TestFlight 的渠道只打开对应官方入口，版本和渠道不可用时提示准确。
  - 完成：`ReleaseUpdate` 增加 `ReleaseDistribution`/`ReleaseUpdateAction`、官方入口校验、商店安装凭据（`appStoreReceiptURL`）证据与不可用原因分类，并支持 tag `+构建号` 与 `CFBundleVersion` 比较；设置页按渠道显示发布说明+重新签名指引或官方入口，返回前台按实际安装版本/构建号重算；模拟器 `ReleaseUpdateTests` 覆盖源码/商店/TestFlight/缺凭据/非法 URL/未知渠道/版本与构建号对账。
- [ ] 3.2 文档记录重新签名的 Bundle ID、团队、App Group、Keychain 和扩展要求。有实际 Apple 渠道可用时以签名真机验证渠道跳转、安装后版本对账及扩展权限；现有源码渠道验证更新页与发布链接。
  - 文档已补（`docs/app-updates.md`：源签身份/扩展要求、渠道凭据 receipt 证据、构建号比较说明）；`ReleaseUpdateTests` 覆盖源码/商店/TestFlight/缺 receipt/非法 URL/未知渠道/版本+构建号对比，但真实 Apple 渠道与签名真机验证不可用，源码版设置页更新/发布链接未做 UI 自动化，保留未勾。

## 4. macOS 下载和安装交接

- [ ] 4.1 补齐发行端 Developer ID、Hardened Runtime、嵌套签名、公证及装订。核对签名身份、Gatekeeper、Universal 两架构、镜像内完整 .app 与最终文件的 SHA-256。用最早支持的 macOS 与当前 macOS 验证产物。
  - `desktop/package-macos.sh` 已实现 Developer ID/Hardened Runtime、由内向外签名、应用与 DMG 公证/装订、`spctl`/`stapler` 校验、DMG 内完整 .app 两架构与签名复核、单调 `CFBundleVersion` 与 `.sha256` 校验（`bash -n` 通过）。本机没有 Developer ID 证书/公证账号，真实签名、公证与跨 macOS 实测未执行，保留未勾。
- [ ] 4.2 实现已验证 DMG 的挂载、确认、加载器视图、Finder 交接和应用完整退出，补拖入 Applications 后推出的说明。实测取消、挂载失败、Finder 错误、非可写目录、拖动复制和安装后保留原连接。
  - 代码与可测逻辑已完成（受限下载/校验、确认与加载器视图、只读私有挂载、设备标识清理、镜像唯一 .app/签名/公证/架构/版本校验、Finder 交接成功后才退出、失败保留进程、单实例单交接），`desktop` 49 个单测通过，说明已补。真实签名/公证 DMG 的 hdiutil 挂载、Finder 拖入复制与退出后的 GUI 端到端未在本机实测，保留未勾。
- [ ] 4.3 用签名预发行包验证 Sparkle 2 桥接、更新签名与 appcast、单调构建号及先验包后确认的交互。通过已安装目录的自动替换、实际重启和版本确认测试才启用该路径，验证签名异常或不兼容位置回落到对应手工路径。
  - 已评估并实现启用条件门（`SparkleConfig`/`choose_install_path` 单测）；首期未内嵌 Sparkle 框架、无签名 appcast/EdDSA/公证预发行包，未启用自动路径，详见 `docs/sparkle-evaluation.md`。保留未勾。
- [ ] 4.4 验证替换过程中失败、首次启动失败和旧 ad hoc 安装迁移，记录原包恢复、旧签名安装资产与数据兼容的恢复步骤。其中菜单栏驻留与运行中 DSH 网关需单独验证进程行为。
  - 手工路径失败清理/重试/退出保留网关的代码与单测、恢复说明已做准备；Sparkle 未启用，真实签名预发行包替换失败、菜单栏驻留退出与运行中网关的 GUI 实测未执行，保留未勾。

## 5. 系统回归

- [ ] 5.1 使用同一份预发行候选逐端验证更新、手工回落、中文与英文错误提示，以及已有 DSH 工作区和令牌状态。复跑 CLI 自更新、桌面自动检查节流和 Linux 手工入口的测试。
  - 已复跑 CLI 全部单测/集成测试、桌面单测（含自动检查节流、Linux 手工渠道与错误文案）与 Android/iOS 单测；同一份预发行候选的逐端真机安装与中文/英文实机提示未执行，保留未勾。
