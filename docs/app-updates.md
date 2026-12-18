# 客户端应用内更新与发行渠道

本文记录 Android、iOS 与桌面端（macOS / Linux）的应用本体更新规则、发行资产约定和手工恢复说明。版本检查只读取发布元数据；**只有用户主动点击下载后才会产生安装候选**，校验失败保留原版本与用户数据。

## 组件发布与版本发现（0.7.0 起）

从 0.7.0 起，DSH Connect 在同一仓库按组件分别发布 tag 与 GitHub Release，四个组件本次均为稳定版 `0.7.0`：

| 组件 | 0.7.0 Tag / Release | 版本/构建号 | 发布资产（均需同名 `.sha256`） |
| --- | --- | --- | --- |
| CLI | `cli-v0.7.0` | `0.7.0` | `DSH-Connect-0.7.0-cli-macos-universal.tar.gz`、`DSH-Connect-0.7.0-cli-linux-x86_64.tar.gz`、`DSH-Connect-0.7.0-cli-linux-aarch64.tar.gz` |
| Desktop | `desktop-v0.7.0` | `0.7.0`；macOS `CFBundleVersion=7000` | `DSH-Connect-0.7.0-macos-universal.dmg`、`DSH-Connect-0.7.0-linux-x86_64.tar.gz`、`DSH-Connect-0.7.0-linux-aarch64.tar.gz` |
| Android | `android-v0.7.0` | `versionName=0.7.0` / `versionCode=26` | `DSH-Connect-0.7.0-android-release.apk` |
| iOS（源码渠道） | `ios-v0.7.0` | `MARKETING_VERSION=0.7.0` / `CURRENT_PROJECT_VERSION=19` | 无二进制资产（不提供 IPA/预编译包） |
| 旧版迁移 | `v0.7.0`（最后创建） | `0.7.0` | 无二进制资产（仅迁移说明，见 `docs/releases/v0.7.0-migration.md`） |

### 更新发现规则

- 每个组件只查询固定仓库 `BBBOND/DSH-Connect` 的 GitHub Releases API（分页读取），按本组件 tag 前缀筛选：CLI `cli-v`、Desktop `desktop-v`、Android `android-v`、iOS `ios-v`。跳过 draft、prerelease、带 `-rc`/`-beta` 等预发布标识、错误前缀、版本不合法或缺失精确资产的 Release。
- 取本组件前缀稳定版中 SemVer 最大的版本；比较与显示使用去掉前缀的版本号，Release 页面与下载 URL 使用真实组件 tag（例如 `releases/tag/cli-v0.7.0`、`releases/download/desktop-v0.7.0/...`）。查询失败、分页不完整或资产缺失/重复时保持原版本并显示可重试错误或可信发布页，不降级、不从错 tag/错前缀猜测资产。
- **旧版迁移 Release `v0.7.0` 与白名单**：0.6.18 及以前客户端仍使用仓库 `releases/latest` / `vX.Y.Z` 路径，只接受旧 tag 白名单 `v0.7.0`（本次迁移卡）与 `v0.6.18`（最后历史稳定版）。四个组件 Release 完成后最后创建非 draft、非 prerelease 的 `v0.7.0` 迁移 Release；它**不携带二进制资产**，旧客户端看到迁移说明与发布页链接后由用户手工安装对应组件包。新版组件发现逻辑按前缀过滤，忽略 `v0.7.0` 迁移卡与其它组件 Release；0.7.0 之后不再发布新的 `v*` 资产 Release。
- CLI 的 `dshctl self check --json` 仍保留 `current`、`latest`、`available`、`release_url`、`assets` 字段；桌面端直接查询 `desktop-v` 组件 Release；Android 查询 `android-v`，`ReleaseRedirect` 仅作为旧版手工兼容入口；iOS 查询 `ios-v` 并保持源码渠道行为。

### 发行资产命名与校验

| 平台 | 资产文件名 | 校验文件 |
| --- | --- | --- |
| Android GitHub 版 | `DSH-Connect-<版本>-android-release.apk` | 同名 `.sha256` |
| macOS（优先） | `DSH-Connect-<版本>-macos-universal.dmg` | 同名 `.sha256` |
| macOS（仅当前架构回退） | `DSH-Connect-<版本>-macos-arm64.dmg` / `-macos-x86_64.dmg` | 同名 `.sha256` |
| Linux 桌面 | `DSH-Connect-<版本>-linux-<arch>.tar.gz`（无应用内资产，手工安装） | 同名 `.sha256` |
| CLI | `DSH-Connect-<版本>-cli-<平台>.tar.gz` | 同名 `.sha256` |
| iOS | 无二进制资产（源码 Release） | — |

规则：

- 版本取稳定版 semver（不含 `-rc`/`-beta` 等预发行标识）。预发行 tag、版本与 tag 不一致、资产名不含精确版本或文件名异常时，不进入应用内下载，只显示可信发布页。
- APK 与 DMG 都必须同时存在同名 `.sha256`。缺少校验文件、资产或校验文件重复（同名出现多次）、只有其他平台资产时，只提供可信发布页/手工安装指引。
- macOS 优先 Universal；只有 Universal 完全不存在时才回退到与当前进程架构一致的精确单架构名称（`arm64` 或 `x86_64`）。
- `.sha256` 格式为 `<64 位十六进制摘要>  <文件名>`（`shasum -a 256` 默认输出；也接受 `*<文件名>`），文件名必须精确匹配所选资产。
- 发布页必须是 `https://github.com/BBBOND/DSH-Connect/releases/tag/<组件 tag>`（无凭据、查询串或片段）；资产下载起始地址必须是 `https://github.com/BBBOND/DSH-Connect/releases/download/<组件 tag>/<精确资产名>`。
- 资产列表必须来自 GitHub Release 真实元数据（Android 以 REST API Releases 分页列表为主；旧版回退 HTML 302/`releases/latest` 只取白名单 tag 与发布页，不根据 tag 伪造 APK/`.sha256`，只提供发布页手工安装）。元数据中精确资产与同名校验文件必须各出现且仅出现一次，浏览器下载 URL 也必须匹配固定仓库与 tag 路径；缺失、重复、错平台、预发行或不匹配时只给发布页。
- 发布前用 `scripts/verify-release.py` 校验组件 tag、提交、源码版本/构建号、资产文件清单、架构/包内版本/SHA-256 与发布说明占位（用法见 [RELEASING.md](RELEASING.md) 与 `docs/releases/`）。

## 下载安全边界

Android 与桌面端共用同样的受限下载策略（各自实现）：

- 只允许 HTTPS；拒绝 HTTP 降级、带嵌入凭据的地址、非默认端口与片段。
- 每一跳重定向都重新校验。只允许 GitHub 主站上的精确资产路径，以及 GitHub 资产 CDN 白名单主机：`objects.githubusercontent.com`、`release-assets.githubusercontent.com`、`github-releases.githubusercontent.com`。CDN 可携带带签名的查询串，但不会写入日志、错误文案或状态文件。
- 独立网络客户端不携带 Cookie、工作区令牌、`Authorization` 或连接地址；不跟随系统浏览器/WebView 的登录态。
- 限制跳转次数、响应体积（APK/DMG 上限 256 MiB / 512 MiB，校验文件 4 KiB）与总耗时（Android 下载含校验文件共 10 分钟、连接 15 秒、单次读取 30 秒；桌面端校验文件 30 秒、DMG 下载 15 分钟）。
- 写入应用私有临时文件；内容摘要匹配后才封存为候选并登记待安装记录。取消、失败、断线、磁盘满、摘要不匹配都会清理临时文件；未完成的文件不能进入安装流程。
- 同一更新同时只允许一个下载或安装交接；重复点击不会重复下载。

## Android（GitHub Release 渠道）

### 构建渠道与权限

- 发行渠道由 Gradle `BuildConfig.UPDATE_CHANNEL` 固定，不从服务端或运行时配置改写：
  - release 默认 `github`：使用 `src/release/AndroidManifest.xml`，声明 `REQUEST_INSTALL_PACKAGES` 与未导出的 `InstallResultReceiver`。
  - 传 `-PdshUpdateChannel=store` 构建商店渠道配置：Gradle sourceSets 切换为 `src/release-store/AndroidManifest.xml`，合并后的 release Manifest 不含 `REQUEST_INSTALL_PACKAGES`、`InstallResultReceiver`、`.updates` provider 或 APK 查询项，也不提供应用内 APK 下载，交给应用商店更新。
  - debug 构建固定为 `debug`，主 Manifest 不包含安装权限、更新 provider 或接收器；debug 不进入应用内安装。
- 不再提供更新专用 FileProvider 或 `ACTION_VIEW` 兜底：无法在各类 OEM 上可靠地只识别系统安装器，因此移除跨应用 URI 授权入口，只使用系统 `PackageInstaller`。普通工作区下载仍使用原有 `${applicationId}.files` FileProvider。
- 已验证 APK 位于私有 `files/update-apk/`（仅最终文件）；临时下载位于独立私有 `files/update-tmp/`，不暴露给任何 FileProvider。待安装元数据与原因存在 SharedPreferences，关键状态用 `commit()` 持久化。

### 流程与校验

1. 设置页「关于 → 版本更新」检查到新版本且 release 提供精确 APK + 同名 `.sha256` 时，显示「下载并安装」；否则只显示发布页与手工说明。
2. 下载与校验在后台协程进行，状态脱离设置页 Composable：`Downloading(latestVersion, downloaded, total)`、`Verifying`、`ReadyToInstall`、`NeedPermission`、`Installing`、`Installed`、`Cancelled`、`Failed`。UI 提供进度、取消和重试。
3. 校验文件先下载并解析，再流式下载 APK 到私有临时文件，核对 SHA-256 后改名为 `update-apk/<资产名>`。
4. **安装前预检**（`ApkPreflight`）：包名必须等于已安装包名；拒绝 debuggable / testOnly APK；必须是单个 APK（拒绝 split APK）；签名必须与已安装应用完全相同，或候选带签名轮换谱系（`hasPastSigningCertificates` 且已安装签名与候选当前签名都在 `signingCertificateHistory` 中），多签名/额外签名不能绕过；ABI 兼容（纯 Java 或无匹配 ABI 时分别处理）；`minSdk <= 当前系统 API`；`versionName` 与发布版本一致；`longVersionCode` 严格大于已安装版本；GitHub 渠道拒绝覆盖从 `com.android.vending`（Play）安装的同包应用。预检不能替代系统安装器的最终校验。
5. 首次安装交接只在前台发起。`canRequestPackageInstalls()` 为 false 时持久化 `awaiting_permission` 并跳转 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 指向本包；返回设置页（`ON_RESUME`）时重新核验文件摘要、预检与授权，授权通过后由用户继续安装。
6. 仅使用 `PackageInstaller.Session` 以 `MODE_FULL_INSTALL` 流式写入并 `fsync` 后提交；结果通过显式 `PendingIntent` 发给仅 GitHub Release 清单声明的未导出 `InstallResultReceiver`，同时校验系统 session id 与本应用附带 session id 都与待安装记录一致（不匹配或非本接收器 action 直接忽略）。`STATUS_PENDING_USER_ACTION` 只允许打开系统安装器/权限控制器包（`android`、`com.android.packageinstaller`、`com.google.android.packageinstaller`、`com.android.permissioncontroller`、`com.google.android.permissioncontroller`）的确认界面，否则拒绝启动并记录失败；`STATUS_SUCCESS` 不立即声称成功，下一次启动或回到前台时用 `PackageManager` 读取的实际 `versionName`/`longVersionCode` 对账后才显示成功；中止/失败/被设备策略阻止分别持久化 `cancelled` 或 `failed` 原因（保留已验证文件供重试），`ON_RESUME` reconcile 不会把失败/取消回写为可安装。取消安装后可点「重试安装」；被策略阻止不可重试。
7. 已移除 `ACTION_VIEW` + FileProvider 兜底；`PackageInstaller` 创建会话失败时保留已验证文件并显示可重试的安装器错误。悬挂的会话超过 30 分钟或重试前会被 `abandonSession` 清理。
8. 进程被系统更新替换或后台中断后，新进程启动和回到前台都会按 `PendingUpdate` 记录对账（reconcile 串行化并用 generation 防止与下载/安装并发覆盖）：目标版本已安装则清理候选并显示成功；未安装则校验路径必须位于 `files/update-apk/` 且文件名与记录一致、重新核对摘要（缺失或损坏清理并失败）、预检与授权后允许继续；`failed`/`cancelled` phase 保留原失败/取消原因与重试安装入口。临时文件、过期候选（24 小时）会被清理。终态 Installed 或 Failed(retry=null) 不锁死后续新版本的下载入口。

### 发行 APK 签名与版本码

- 发布 APK 必须使用固定的 release 签名（`android/keystore.properties`，不提交仓库）。同一包名 `com.bbbond.dshapp` 覆盖升级依赖同一签名证书；签名或轮换谱系不匹配的 APK 会在预检被拒绝。
- 每次发布递增 `versionCode`（当前 25，下一次至少 26），`versionName` 与 Release tag 一致（如 `0.6.19`）。修复发版也使用更高 `versionCode`，Android 消费者版不允许降级覆盖。
- 发布前用 `apksigner verify --print-certs <apk>` 核对证书摘要，并与已安装应用 `adb shell pm dump com.bbbond.dshapp | grep -A3 signatures` 或旧版预检结果比对；确认 `aapt2 dump badging` 的包名、versionCode、versionName、minSdk 与 ABI 列表。
- 覆盖升级实测需在最低支持 API（26）和一台当前 Android 真机上，用相同测试签名安装上一版，再应用内下载并覆盖安装新版，验证原有连接库、加密凭据与偏好仍可读。旧进程被系统终止后重新启动应显示已更新并清理旧候选。
- 发布前检查合并清单：GitHub release 含安装权限与接收器；`-PdshUpdateChannel=store` 的 release 合并清单与 debug 合并清单都不含 `REQUEST_INSTALL_PACKAGES`、`InstallResultReceiver` 或 `.updates`（CI 已断言）。

### 常见失败与用户指引

- **未授权安装未知应用**：在系统授权页允许 DSH Connect 安装未知应用后返回；拒绝则保留原版本，可再次点安装重新进入授权页。
- **安装被取消或系统报错**：系统安装器取消不会改动已安装应用；返回应用后显示取消/失败原因，可在已校验文件仍有效时重试安装，无需卸载原应用。
- **校验失败、来源异常或签名不符**：停止交接并删除候选文件，原版本和数据保持不变；可重新检查更新或从发布页手工安装。
- **设备管理员策略阻止**：显示被策略阻止，无法重试安装，需由管理员调整策略。
- **存储空间不足**：清理空间后重新下载。

## iOS / iPadOS（按发行渠道交接）

iOS 不能由应用自行下载 IPA 并覆盖已安装应用。应用只根据构建配置显示可用渠道，**不提供任何 IPA 自安装动作**：

- `Info.plist` 的 `DSHUpdateChannel`（在 `ios/project.yml` 中由 `DSH_UPDATE_CHANNEL` 生成）：
  - `source`（默认，也是缺失值）：源码构建。显示发布说明页和重新签名安装指引。
  - `appstore`：配合 `DSHUpdateChannelURL`（`DSH_UPDATE_CHANNEL_URL`）指向官方 App Store 入口（仅接受 `https://apps.apple.com/...`，无凭据、非默认端口、片段），并要求构建/安装具备 App Store 凭据（`Bundle.main.appStoreReceiptURL` 非空）作为渠道证据。
  - `testflight`：配合官方 TestFlight 入口（仅接受 `https://testflight.apple.com/...`）并同样要求商店安装凭据。
  - 其他未知值：渠道不可用，只显示发布说明。
- 渠道不可用时区分原因并提示：缺少商店安装凭据（`missingStoreReceipt`）、URL 缺失/非法/非官方主机（`invalidURL`）或未知渠道配置（`unknownChannel`），均保留发布说明页，不会打开不可信地址。
- 更新发现通过 GitHub Releases API 分页筛选 `ios-v` 前缀稳定 Release（跳过 draft/prerelease/`-rc`/错误前缀；真实组件 tag 用于官方 Release 链接）；旧版兼容保留 `vX.Y.Z` tag 白名单 `v0.7.0`、`v0.6.18` 与历史 `+构建号` 比较。0.7.0 只走源码渠道（`ios-v0.7.0`，不提供 IPA）。
- 版本比较：先比较 `CFBundleShortVersionString` 与 release tag 的营销版本（三段数字，预发行 tag 不视为更新）；若 release tag 带 `+构建号`（例如 `v0.6.19+27`），同一营销版本下再比较当前 `CFBundleVersion`，只有更大的构建号才提示更新；不带构建号的同版本重建不会提示更新。应用在返回前台、重启后以实际安装的 `CFBundleShortVersionString`/`CFBundleVersion` 重新判断是否已更新。
- 通过 App Store / TestFlight 更新由系统核验资格与版本；版本检查、发布说明页与打开渠道链接均不携带工作区凭据（`ReleaseUpdate` 使用无 Cookie、无凭据的临时会话）。

### 源码版重新签名安装要求

源码构建更新需要在 Xcode 中重新签名并安装新版本，且必须与当前安装保持同一身份，否则不会保留原有连接数据与 Keychain 凭据（需要重新绑定）：

- **Apple Team**：与当前安装相同的开发团队；不同 Team 会改变 `AppIdentifierPrefix`，Keychain 访问组与共享容器将不匹配。
- **Bundle ID**：`com.bbbond.dshapp`（主应用）；扩展为 `com.bbbond.dshapp.share`（Share Extension）与 `com.bbbond.dshapp.packet-tunnel`（Packet Tunnel）。
- **App Group**：`group.com.bbbond.dshapp`，主应用与 Share Extension 都需要。
- **Keychain 访问组**：`$(AppIdentifierPrefix)com.bbbond.dshapp`、`$(AppIdentifierPrefix)com.bbbond.dshapp.shared`（`SHARED_KEYCHAIN_GROUP`）与 `$(AppIdentifierPrefix)com.bbbond.dshapp.vpn`（`VPN_KEYCHAIN_GROUP`），按 `App.entitlements`、`ShareExtension.entitlements`、`PacketTunnel.entitlements` 配置。
- **能力与扩展**：主应用需保留 Network Extension（`packet-tunnel-provider`）能力；Share Extension 与 Packet Tunnel 的 entitlements、签名和嵌入配置必须一起更新，并保持版本号一致。
- **安装方式**：保持同一签名身份时可直接覆盖安装（Xcode Run 或签名后的构建产物）；从另一身份重签需先备份并接受需要重新绑定连接。
- **有实际 Apple 渠道时**：还需以签名真机验证渠道跳转、安装后版本对账以及 Share Extension / PacketTunnel 权限；当前仓库只提供源码渠道，模拟器测试覆盖版本比较、渠道解析与动作选择。

## macOS 桌面端

### 下载、确认与 Finder 交接

1. 桌面端在自己的检查任务中直接通过 GitHub Releases API 分页查询 `desktop-v` 前缀的组件 Release（比较 `desktop` Cargo 版本，保留原始组件 tag 用于发布页/下载 URL）；不再依赖外部 `dshctl self check` 来发现桌面版本。只有严格更高稳定版本、可信组件发布页和匹配的 macOS 资产（`DSH-Connect-<版本>-macos-universal.dmg` 与同名 `.sha256`，或明确允许的单架构回退）时显示下载入口；Linux 显示手工安装说明。CLI 更新资产与桌面端资产分别属于各自组件 Release。
2. 点击「下载并安装」后：独立受限客户端下载 `.sha256` 与 DMG → 校验 SHA-256 → 在应用私有目录（`~/Library/Application Support/DSH Desktop/updates/`）登记待安装记录并进入确认状态。状态包括进度、取消、校验完成确认、加载安装器、交接成功、已更新、取消与分类失败。
3. 下载/校验完成时如果用户已切到其他页面，内容区顶部会显示「安装包已下载并通过校验」入口，可一键回到设置页确认安装；确认仍是设置页内联卡片，不会自动安装或替换。
4. 用户在确认界面点「立即安装」后进入「正在加载安装器」视图：
   - 获取更新目录的 `flock` 锁，防止多个桌面实例并发下载/清理/安装交接。
   - 重新核对 DMG 文件 SHA-256，并记录文件身份（dev/ino/len/mtime），挂载后再核对一次以缩小替换窗口。
   - 在挂载/打开 Finder 前备份当前已安装的 `DSH Connect.app` 到 `updates/backup/DSH Connect.app`（`ditto` 保留内容/权限；校验 Bundle ID/版本与当前应用一致；当前应用签名有效时也校验备份的 `codesign --verify --deep --strict`）。备份失败则停止交接，当前应用不变。
   - 以 `hdiutil attach -readonly -nobrowse -noautoopen -plist -mountpoint <私有挂载点>` 只读挂载，解析结构化 plist 结果获得本次挂载的设备与目录，不按名称猜测或卸载其他挂载。
   - 校验镜像内唯一预期 `DSH Connect.app`（规范路径位于挂载根目录且只有一个 `.app`）、`Contents/Info.plist` 为普通文件（不跟随符号链接）、`CFBundleIdentifier`、`CFBundleShortVersionString` 与发布版本一致、`CFBundleVersion` 严格大于当前安装（无法读取当前 build 时 fail-closed）、`LSMinimumSystemVersion` 不高于当前 macOS、主可执行文件为 `dsh-desktop`、`Contents/MacOS` 仅包含 `dsh-desktop` 与 `dshctl` 两个普通可执行文件且架构与资产匹配（Universal 同时含 arm64 与 x86_64，单架构只含对应架构）。
   - `codesign --verify --deep --strict`；`codesign -dv` 必须为 Developer ID Application 签名、启用 Hardened Runtime、authority 中的团队与 `TeamIdentifier` 一致。发行构建通过编译期 `DSH_EXPECTED_TEAM_ID` 固定期望 Team：候选、当前已安装应用（若已有 Team）与嵌套 `dshctl` 的 Team 都必须等于该值；未固定 Team 时只允许当前同 Team 升级，ad-hoc 旧安装跨 Team 迁移 fail-closed 并提示手工安装。应用与嵌套 `dshctl` 的 designated requirement（`codesign -d -r-`）都必须含 `anchor apple generic`、应用 Bundle ID（应用自身）和固定 Team 的 `subject.OU`。
   - `spctl -a -vv -t exec` 必须为 `Notarized Developer ID`；调用 `/usr/bin/stapler`（缺失时回退 `xcrun stapler`）校验应用与 DMG 的装订票据；工具缺失归类为“缺少校验工具（需安装 Xcode Command Line Tools）”，不会误报为未公证。不修改/删除 xattr；内部 ureq 下载不会附加浏览器 quarantine 属性，安全性由 SHA-256、签名/Team/designated requirement、Hardened Runtime、公证装订与 Gatekeeper 共同保证。
   - 写入 `updates/install-transaction.json`（目标版本/构建号、上一版本/构建号、备份路径、挂载设备/挂载点、交接时间）后再以 `open -a Finder <挂载点>` 打开 Finder 安装窗口；只有 Finder 打开成功才设置交接成功并退出桌面进程，失败时清理事务并按设备标识卸载本次挂载。挂载保持可用，用户把应用拖入 Applications 并在复制完成后自行推出磁盘映像。
   - 外部系统命令（`hdiutil`/`codesign`/`plutil`/`lipo`/`spctl`/`open`/`stapler`）有超时（30s；备份 `ditto` 180s），超时/工具缺失/失败都有分类提示，避免 UI 永久停在加载状态。
   - 用户取消、备份失败、挂载失败、校验失败或 Finder 无法打开时，当前应用继续运行；失败时只卸载本次解析出的挂载设备并删除私有挂载目录，显示可重试错误或可信发布页。
   - 交接后退出使用 GPUI 正常退出路径（包含菜单栏驻留模式），不会执行 `dshctl stop`，已运行的 DSH 网关、连接资料与工作区文件保持可用。同一应用实例同时只允许一个安装交接，跨实例通过更新目录 `flock` 串行化。
5. 取消下载或丢弃已校验候选会删除候选文件与待安装记录；超过 24 小时的待安装候选和临时文件在启动/下次更新时清理，但清理只允许删除 updates 目录内通过文件名/父目录校验的文件，跳过仍被 `hdiutil` 挂载的 DMG，并清理未挂载的空 `mount-*` 目录。启动时 `reconcile_startup` 读取安装事务与当前实际版本：达到目标版本才显示「已更新并成功启动」并清理待安装候选与事务；未达到时保留候选与旧版备份供重试。旧版备份保留到下一次升级覆盖或用户手动删除，设置页提供「在 Finder 中显示旧版备份」。

### macOS 发布包（Developer ID、公证与构建号）

`desktop/package-macos.sh` 保持 Universal 默认与 `DSH_MACOS_ARCH=arm64|x86_64` 单架构选项，并补齐：

- `CFBundleVersion` 单调递增：`major * 1_000_000 + minor * 1_000 + patch`（例如 0.6.18 → 6018），不再固定为 1；脚本拒绝预发布版本以及 `minor`/`patch >= 1000`，避免 `0.6.1000` 与 `0.7.0` 或 `0.6.18-rc.1` 与 `0.6.18` 碰撞。
- 先用 Developer ID 签名 `Contents/MacOS/dshctl` 与整个 `.app`（`--options runtime --timestamp` 启用 Hardened Runtime，由内向外嵌套签名），再 `codesign --verify --deep --strict`。
- 发行环境变量：
  - `DSH_CODE_SIGN_IDENTITY="Developer ID Application: …"`（不设置为 ad hoc，仅本地调试/旧包）。
  - `DSH_EXPECTED_TEAM_ID=<10 位 Apple Team ID>`：Developer ID 构建必须设置，脚本把它作为编译期环境变量传给 `cargo build`，并在签名后核对应用实际 `TeamIdentifier` 与 designated requirement 的 `subject.OU` 均等于该值。
  - `DSH_NOTARY_PROFILE=<notarytool keychain profile>`；脚本先压缩 `.app` 提交公证并 staple/validate 应用与 `spctl` 评估，再生成 DMG 提交公证、staple、validate 与 `spctl --type open` 评估。Developer ID 签名但未提供 profile 且未设置 `DSH_SKIP_NOTARIZATION=1` 时脚本直接失败。
- 最终核对：DMG 内完整 `.app` 存在、两架构二进制齐全、签名有效；公证构建还对挂载内 `.app` 执行 `stapler validate` 与 `spctl --assess --type execute`（与运行时检查一致）；生成 `.sha256` 后立即 `shasum -a 256 -c` 校验。
- 当前公开仓库的已发布安装包仍是 ad hoc 签名、未公证；这类候选会被应用内校验拒绝并保留发布说明入口。旧 ad hoc 安装首次迁移需由用户手工安装一次 Developer ID 签名并公证的 DMG，之后应用内手工交接路径才可用。

### Sparkle 2 评估（当前未启用）

首期未内嵌 Sparkle 2 框架、没有签名 appcast 与 EdDSA 公钥，也没有可验证的 Developer ID 公证预发行包，因此应用始终走上面的手工 DMG + Finder 路径，代码中不再保留未接线的 Sparkle 条件门死代码。详细启用条件与待验证项见 [Sparkle 2 评估](sparkle-evaluation.md)。

### 失败恢复

- 下载/校验失败：删除候选与临时文件，保留当前应用与数据，可重试下载或打开发布页。
- 备份失败/挂载/身份/签名/Gatekeeper/工具缺失/Finder 失败：当前应用继续运行；挂载失败时按设备标识卸载本次挂载；身份/签名/公证失败会删除不可信候选，只能从可信发布页重新获取；备份失败时不进入挂载/交接。
- 交接成功后不自动删除挂载，用户完成拖入 Applications 后自行推出；新版启动后核对事务目标版本。旧版备份保存在 `~/Library/Application Support/DSH Desktop/updates/backup/DSH Connect.app`，设置页「在 Finder 中显示旧版备份」可定位。
- **手动恢复上一版本步骤**：退出（或强制退出）异常的新版应用 → 在设置页点击「在 Finder 中显示旧版备份」，或在 Finder 中打开上述备份路径 → 把 `DSH Connect.app` 拖入 `/Applications` 并选择替换 → 打开旧版确认可用；若备份不可用，从 GitHub Release 发布页重新下载旧版本 DMG 并校验 `.sha256` 后手工安装。连接库、凭据与工作区文件位于应用数据目录，不随应用包替换删除，但降级后新版本写入的不兼容数据可能无法被旧版读取。
- 若已交接但用户尚未完成拖入复制：重启旧版时仍会看到待安装候选与备份，可再次点「立即安装」重新打开 Finder 或放弃候选。
- 发布与实测（任务 4.1、4.3、4.4）需要真实 Developer ID 证书、公证账号与签名预发行包：在本机缺少这些发行凭据时只能验证脚本语法与纯逻辑单测，签名、公证、Gatekeeper 覆盖升级、菜单栏驻留退出与运行中网关回归需在发行环境完成。

## Linux 桌面端

保持手工安装：设置页只显示可信发布页与手工说明（下载 `DSH-Connect-<版本>-linux-<arch>.tar.gz`，校验 `.sha256` 后替换 `dsh-desktop`/`dshctl`），不提供应用内下载或替换。DSH 运行时更新与独立 CLI `dshctl self update` 继续使用各自入口。

## 0.7.0 已知限制与未验证项

- **Docker**：0.7.0 只调研并保留本地 `Dockerfile`/`compose.yaml`/文档，不发布 GHCR 或其它镜像制品；真实 Linux amd64/arm64 构建、Compose 端口/卷/健康检查与容器内 DSH 启动未在本机 Docker 环境验证。
- **Android 真机**：未在最低 API 26 或当前真机执行同签名覆盖安装、安装授权拒绝/取消、策略阻止、进程替换对账；instrumented fixture 测试只编译未在设备运行。
- **macOS 发行**：Developer ID 证书、Hardened Runtime、公证/装订、Gatekeeper、真实 DMG 挂载+Finder 拖入、旧版备份恢复与菜单栏驻留退出未在发行环境验证；没有发行凭据时只能生成临时签名/本地调试包。
- **iOS / Apple 渠道**：未在真实 App Store/TestFlight 签名设备验证渠道跳转、收据证据、安装后版本对账与扩展权限；0.7.0 只提供源码渠道，无预编译 IPA。
- **旧版迁移**：`v0.7.0` 只作为旧客户端白名单迁移卡且不含二进制资产；旧客户端需要用户按发布页手工安装组件包，不会自动跨组件升级。

## 回归验证命令

```sh
cargo test --locked --manifest-path cli/Cargo.toml
LIBCLANG_PATH="$(dirname "$(xcrun --find clang)")/../lib" \
  cargo test --locked --manifest-path desktop/Cargo.toml
android/gradlew -p android :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin
android/gradlew -p android -PdshUpdateChannel=store :app:generateReleaseBuildConfig :app:processReleaseManifest
```

桌面测试命令使用当前 Xcode 的 `libclang`。在 macOS 上运行 iOS 测试时，先用 `xcrun simctl list devices available` 选择本机可用的 iPhone 模拟器，替换下方的 `<SIMULATOR_UDID>`。

```sh
(cd ios && xcodegen generate && xcodebuild -project DSHApp.xcodeproj -scheme DSHApp \
  -destination 'platform=iOS Simulator,id=<SIMULATOR_UDID>' -only-testing:DSHAppTests test)
```

真机覆盖升级、Developer ID 公证产物、真实 DSH Docker 运行等需要对应设备或发行凭据的验收项，在 `openspec/changes/*/tasks.md` 中保留未勾并注明原因。
