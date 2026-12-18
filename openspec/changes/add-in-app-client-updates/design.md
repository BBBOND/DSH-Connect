# Design

## Context

- Android 的 `UpdateCenter`、`ReleaseRedirect` 和 `ReleaseAssets` 已能检查 GitHub 与识别发行资产。设置页仍调用 `openDownloadPage`。主 Manifest 已声明 `REQUEST_INSTALL_PACKAGES`，现有 FileProvider 只暴露普通工作区下载副本的缓存目录。更新 APK 应使用独立目录和授权路径。
- iOS 的 `ReleaseUpdate.swift` 从 GitHub 获取稳定版，设置页显示发布说明。仓库目前提供源码，签名还涉及主应用、Share Extension、Packet Tunnel、App Group 和 Keychain。
- 桌面 `self_update.rs` 使用 `dshctl self check --json`。CLI 输出版本、发布页和资产名，快捷探测分支可能推导名称，不能据此保证资产存在。`desktop/package-macos.sh` 已有 Universal DMG、Applications 链接与校验文件。当前公开发行包为 ad hoc，脚本也未完成公证。DMG 包含签名覆盖的 `dshctl`，CLI 已有 .app 内自替换拒绝规则。

## Goals / Non-Goals

- 统一应用本体更新的可观察状态和产物验证，保留各系统的确认与授权机制。
- 手工 macOS 路径可以独立交付，自动路径由发行配置和安装位置决定。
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

### 4. macOS 两条安装路径

| 条件 | 实现路径 |
| --- | --- |
| 具备可信自动更新配置，应用位于经验证可更新的位置 | 优先 Sparkle 2。让 Sparkle 接管该路径的下载安装，使用 HTTPS appcast、EdDSA 资产签名、Developer ID Application 签名与公证并校验应用身份。保留先下载、验证完再确认的交互，需要先验证 Sparkle 驱动能实现该顺序。确认后显示安装状态，安装器等旧 App 退出后替换并尝试启动新版。 |
| 自动路径未启用、当前位置不可安全替换或框架不支持 | 应用负责下载已签名公证的 DMG 与校验文件。用户确认后显示加载安装器页，以插入私有挂载点的方式只读挂载，在交给 Finder 前完成包校验。Finder 打开成功才关闭应用进程，用户拖入 Applications，复制完成后自行推出。 |
| 缺少可信安装资产或校验发现身份异常 | 保留发布说明或重试入口。校验失败的文件不得转成手工安装候选。 |

- 手工路径用系统工具的结构化结果获得本次挂载设备和目录，校验镜像内唯一预期 .app 的规范路径、Bundle ID、Developer ID Team/要求、嵌套可执行文件、版本、架构和最低系统版本，并让系统信任评估生效。保留 quarantine，按设备标识只清理本任务创建的挂载。用户已开始复制时交给 Finder 管理推出。忽略权限失败、删除 quarantine 或就地改写 .app 内容都不能作为降级策略。
- 首期选择受维护的安装框架，避免在 GPUI 自写特权替换器。验证 Sparkle 版本支持最低 macOS、arm64/x86_64 和当前打包方式，计划使用签名的 Swift 桥接层与 GPUI 协调，嵌入层与内部 CLI 一同签名。跨版本使用单调递增的 `CFBundleVersion`，修正当前固定值。使用独立于应用启动的安装状态核验，在新版本真实启动后再清理待办。目标不可写时提供 Finder 操作，交由系统要求授权。
- 应用退出采用现有窗口及进程退出路径，特别验证菜单栏驻留模式下真正退出，且已运行的 DSH 网关、连接资料与工作区文件保持可用。验证后再确定是否支持更新时有多个应用实例或多个安装位置。同一应用实例只允许一个安装交接。
- 旧 ad hoc 安装通过首次手工安装可信签名公证版迁移。签名候选先运行 Gatekeeper 与覆盖升级实测，再启用框架自动路径。升级失败须可以恢复旧版。自动路径的替换失败保留原包或恢复资产，新版首次启动失败提供有签名的上一版和人工恢复步骤，并核对数据迁移是否可逆。若 Sparkle 的实测行为无法满足恢复验收，该配置只开放手工路径。 [Apple 公证](https://developer.apple.com/documentation/security/notarizing-macos-software-before-distribution)、[Sparkle 集成](https://sparkle-project.org/documentation/)、[Sparkle 发布](https://sparkle-project.org/documentation/publishing/)。

## Risks / Trade-offs

- [同仓库资产和摘要可能同时被错配] → 独立使用平台签名身份和更新签名，验证标签、资产和已安装渠道的关联。
- [系统停止进程或用户离开应用] → 记录最少量的安装事务信息，以下次实际安装版本核对，区分下载、安装器已打开和安装成功。
- [安装包回退与数据回退不同步] → 安装不删除连接库。跨不可逆迁移时先保留可恢复副本，说明兼容范围；Android 走前向修复版本。
- [当前发行资质不足] → Android GitHub 渠道先用现有正式签名覆盖实测。iOS 源码渠道只交接说明。macOS 在备齐 Developer ID、公证及自动更新签名之前保留可信发布说明入口。
