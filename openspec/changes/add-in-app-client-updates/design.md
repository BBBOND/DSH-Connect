# Design

## Context

- Android 的 `UpdateCenter`、`ReleaseRedirect` 和 `ReleaseAssets` 已能检查 GitHub 与识别发行资产。设置页仍调用 `openDownloadPage`。主 Manifest 已声明 `REQUEST_INSTALL_PACKAGES`，现有 FileProvider 只暴露普通工作区下载副本的缓存目录。更新 APK 应使用独立目录和授权路径。
- iOS 的 `ReleaseUpdate.swift` 从 GitHub 获取稳定版，设置页显示发布说明。仓库目前提供源码，签名还涉及主应用、Share Extension、Packet Tunnel、App Group 和 Keychain。
- 桌面 `self_update.rs` 使用 `dshctl self check --json`。CLI 输出版本、发布页和资产名，快捷探测分支可能推导名称，不能据此保证资产存在。`desktop/package-macos.sh` 已有 Universal DMG、Applications 链接与校验文件。当前公开发行包为 ad hoc，脚本也未完成公证。DMG 包含签名覆盖的 `dshctl`，CLI 已有 .app 内自替换拒绝规则。

## Goals / Non-Goals

- 统一应用本体更新的可观察状态和产物验证，保留各系统的确认与授权机制。
- 当前交付范围只提供可独立交付的 macOS 手工 Finder 路径；自动替换与重启（Sparkle 2）作为需要独立发行配置和实测的后续可选变更，不在本次启用。
- 应用本体更新与 DSH 运行时更新、独立 CLI 更新、连接内网页下载各自保有独立状态和凭据边界。Apple 地区性替代分发、MDM 对接、应用商店上架配置及 Linux 自动替换留给各自的分发项目。

## Decisions

### 1. 用现有版本检查发现版本，用实际资产决定安装能力

保留现有检查入口、稳定版选择与桌面节流。固定已解析的仓库、tag、平台、架构及渠道。查到新版本只提示，用户主动下载后才产生安装候选。Android 使用精确的 `DSH-Connect-<版本>-android-release.apk`。macOS 优先 Universal，只有现有部署明确支持的单架构发行才允许以精确命名回退。Android 与手工 DMG 路径都要求同名 `.sha256`。通过公开资产元数据确认配对文件存在，并验证最终响应。已有 CLI JSON 字段保持兼容，读取资产 URL 可用同仓库发布 API 或可信且可验证的构建清单。404 或缺少校验文件时只保留可信发布页。

用独立网络客户端逐跳校验 HTTPS、仓库路径和精确的 GitHub 资产下载主机，默认拒绝协议降级、无关主机、嵌入凭据与非预期端口。转发到资产 CDN 时不转发凭据，日志不记带签名查询串的 URL。按平台设置超时、响应体积上限和最大跳数，资产名及 SHA-256 解析规则与实际发行脚本核对。下载流入私有临时文件，实际字节数和摘要通过后封存并登记短期候选。使用可信 signer、包身份和版本做独立核验，同源校验文件只用于完整性判断。重试可从头下载，首期无需实现跨进程断点续传。

### 2. Android 由系统安装器覆盖，安装状态以包管理器为准

- GitHub Release 变体保留安装来源权限。未来若有 Play 变体，移除该权限和 APK 交接入口，走 Play 对应更新渠道。渠道由构建配置决定，并用签名或安装来源信息帮助识别不兼容的跨渠道操作。
- 下载任务应脱离单个设置 Composable，记录渠道、目标版本、候选文件和安装会话身份。UI 提供取消和重试。进程或后台策略中断后，回前台核验文件和授权再让用户继续。首次安装交接只在前台发起。
- 核对 APK 包名、单 APK 可安装形态、与发布版相符的签名或经审核的轮换谱系、ABI、minSdk、版本名称及严格递增的 `longVersionCode`。以系统实际安装验证为最终依据，预检不能代替系统。用签名的上一发行版真机覆盖测试，读取预先保存的连接库、凭据和偏好验证数据兼容。
- 按 `canRequestPackageInstalls` 判定每来源授权，使用 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 指向本包，返回后重查。主路径用 `PackageInstaller.Session` 流式提交，按安装 session 对账并在系统要求时弹确认。安装结果回调限定本应用接收及对应 session。只在确认有系统 APK 安装器处理时使用 `ACTION_VIEW` 与 APK MIME 类型兜底，由独立、未导出的 FileProvider 产生单个已验证 APK 的只读 `content://` 授权。普通文件下载路径不接受作为安装候选。
- 用户取消或系统报错时展示可重试原因。旧进程被系统终止时，通过新启动读取包版本和待安装记录对账，再清理过期候选、临时文件和 URI 授权。Android 消费者版遵循系统降级规则，支持方案以修复后的更高构建号为主。

依据：[Android PackageInstaller](https://developer.android.com/reference/android/content/pm/PackageInstaller)、[PackageManager 安装来源授权](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls())、[FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider)、[Android 签名](https://developer.android.com/studio/publish/app-signing)、[Google Play 安装权限政策](https://support.google.com/googleplay/android-developer/answer/12085295)。

### 3. iOS/iPadOS 只交接发行渠道

源码版保持 GitHub 发布说明，明确用户需使用现有团队、Bundle ID、entitlements 和共享容器配置重签安装，无法保证不同安装身份之间保留原数据。若未来提供 App Store 或 TestFlight 版，从该构建中固定配置官方入口，保持 GitHub 源码 tag 与该渠道实际可获取版本的区别。只在有渠道证据时显示安装动作，TestFlight 资格、版本过期与 App Store 区域可用性由平台判断。渲染说明页和打开链接均不传工作区凭据。地区性替代分发有各自的资格、签名和系统流程，MDM 是受管设备部署，两个方案均不属于普通应用自装 IPA。 [Apple App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)、[TestFlight](https://developer.apple.com/testflight/)、[Apple 替代分发说明](https://support.apple.com/en-us/118110)。

### 4. macOS 手工 Finder 安装路径（当前交付范围）

| 条件 | 实现路径 |
| --- | --- |
| 正常发行资产与已安装应用可备份 | 应用下载并校验已签名公证的 DMG 与 `.sha256`，在确认前备份当前 `.app` 并登记安装事务，确认后以私有挂载点只读挂载、完成包校验并打开 Finder；Finder 打开成功才退出进程，由用户拖入 Applications 并自行推出，新版启动后核对实际版本并清理事务。 |
| 缺少可信安装资产、校验失败或身份异常 | 保留发布说明或重试入口。校验失败的文件不得转成手工安装候选。 |
| 未来具备完整 Sparkle 2 条件 | 需另立变更实现 Swift 桥接、嵌入并签名框架、HTTPS appcast、EdDSA 更新签名、公证和替换/首次启动失败恢复实测；无法满足恢复验收时不启用。当前代码不保留未接线的 Sparkle 条件门死代码。 |

- 手工路径用系统工具的结构化结果获得本次挂载设备和目录，校验镜像内唯一预期 .app 的规范路径、Bundle ID、Developer ID Team/designated requirement、嵌套 `dshctl`、版本、架构和最低系统版本，并让系统信任评估生效。候选和嵌套 `dshctl` 必须由 Developer ID Application 签名、启用 Hardened Runtime 并通过公证装订；发行构建通过 `DSH_EXPECTED_TEAM_ID` 固定期望 Team，未固定时只允许同 Team 升级，ad-hoc 旧安装跨 Team 迁移 fail-closed 并提示手工安装。按设备标识/挂载点只清理本任务创建的挂载；没有未验证的降级策略。
- 发行构建通过编译期 `DSH_EXPECTED_TEAM_ID` 固定 Team；`desktop/package-macos.sh` 要求 Developer ID 构建同时提供该值并核对签名后 Team 与 designated requirement。跨版本继续使用单调 `CFBundleVersion`（`major*1_000_000 + minor*1_000 + patch`，并拒绝 minor/patch ≥ 1000 或预发布版本避免碰撞）。
- 交接前把当前已安装 `.app` 复制到私有 `updates/backup/DSH Connect.app` 并校验 Bundle ID/版本与签名（当前应用签名有效时），写入 `install-transaction.json`（目标版本/构建号、上一版本/构建号、备份路径、挂载设备/挂载点）；备份失败时停止交接。设置页提供在 Finder 中显示旧版备份与恢复说明。
- 新版启动时读取实际运行版本与事务目标核对：达到目标版本才显示已更新并清理待下载候选/事务；旧版备份保留到下一次升级覆盖或用户手动删除。未完成复制或新版异常时用户可重试打开安装器，或在 Finder 中显示备份并拖回 Applications 还原。清理过期候选与临时文件时若 DMG 仍被挂载则跳过删除，并清理未被挂载的空 `mount-*` 目录；外部命令均带超时，更新下载/交接用 `flock` 防止多实例并发。
- 应用退出采用现有窗口及进程退出路径，验证菜单栏驻留模式下真正退出，且已运行的 DSH 网关、连接资料与工作区文件保持可用；同一应用实例只允许一个安装交接，跨实例通过更新锁串行化。
- 应用通过 ureq 直接下载的 DMG 不会由浏览器附加 `com.apple.quarantine`，本流程不修改/删除任何 xattr；安全性由 SHA-256、Developer ID Team/designated requirement、Hardened Runtime、公证装订和 Gatekeeper 评估共同保证。`stapler` 等校验工具缺失时返回独立的工具缺失错误，不误报为未公证，且发布脚本在最终 DMG 挂载后复核挂载内 app 的 `stapler validate` 与 `spctl`。
- 旧 ad-hoc 安装不进行应用内跨 Team 自动迁移：用户首次手工安装 Developer ID 签名并公证的 DMG；新版可在启用了固定 Team 的发行构建中继续应用内手工更新。 [Apple 公证](https://developer.apple.com/documentation/security/notarizing-macos-software-before-distribution)、[Sparkle 集成](https://sparkle-project.org/documentation/)、[Sparkle 发布](https://sparkle-project.org/documentation/publishing/)。

## Risks / Trade-offs

- [同仓库资产和摘要可能同时被错配] → 独立使用平台签名身份和更新签名，验证标签、资产和已安装渠道的关联。
- [系统停止进程或用户离开应用] → 记录最少量的安装事务信息，以下次实际安装版本核对，区分下载、安装器已打开和安装成功。
- [安装包回退与数据回退不同步] → 安装不删除连接库。跨不可逆迁移时先保留可恢复副本，说明兼容范围；Android 走前向修复版本。
- [当前发行资质不足] → Android GitHub 渠道先用现有正式签名覆盖实测。iOS 源码渠道只交接说明。macOS 当前只启用手工 Finder 路径；Developer ID 签名/公证构建需配置 `DSH_EXPECTED_TEAM_ID`，未提供签名或公证条件时保留发布说明/手工入口，自动替换留待后续独立变更。
