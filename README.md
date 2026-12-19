<div align="center">
  <img src="docs/media/dsh-app-icon.png" alt="DSH Connect" width="96">
</div>

<h1 align="center">DSH Connect</h1>

<p align="center">简体中文 | <a href="README.en.md">English</a></p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/rust.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/rust.yml/badge.svg?branch=main" alt="Rust (CLI &amp; Desktop) CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/android.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/android.yml/badge.svg?branch=main" alt="Android CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/ios.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/ios.yml/badge.svg?branch=main" alt="iOS CI"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/actions/workflows/gateway-image.yml"><img src="https://github.com/BBBOND/DSH-Connect/actions/workflows/gateway-image.yml/badge.svg?branch=main" alt="Gateway image CI"></a>
</p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/releases/latest"><img src="https://img.shields.io/github/v/release/BBBOND/DSH-Connect?display_name=tag&amp;label=latest%20release" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/BBBOND/DSH-Connect" alt="License"></a>
  <img src="https://img.shields.io/badge/platforms-Android%20%7C%20iOS%20%7C%20macOS%20%7C%20Linux-blue" alt="Platforms: Android | iOS | macOS | Linux">
  <a href="https://github.com/BBBOND/DSH-Connect/pkgs/container/dsh-connect-gateway"><img src="https://img.shields.io/badge/GHCR-ghcr.io%2Fbbbond%2Fdsh--connect--gateway%200.7.0-blue?logo=github" alt="GHCR: ghcr.io/bbbond/dsh-connect-gateway 0.7.0"></a>
</p>

<p align="center">
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.7.0"><img src="https://img.shields.io/badge/CLI-0.7.0-blue" alt="CLI 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.7.0"><img src="https://img.shields.io/badge/Desktop-0.7.0-blue" alt="Desktop 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/android-v0.7.0"><img src="https://img.shields.io/badge/Android-0.7.0-blue" alt="Android 0.7.0"></a>
  <a href="https://github.com/BBBOND/DSH-Connect/releases/tag/ios-v0.7.0"><img src="https://img.shields.io/badge/iOS-0.7.0-blue" alt="iOS 0.7.0"></a>
</p>

把电脑上的 DeepSeek Harness 工作区带到手机上。用原生界面管理连接，通过链接或扫码接入，在应用内打开 DSH Web。

iOS 使用 SwiftUI + WKWebView，操作层采用 Liquid Glass（iOS 26+）；Android 使用 Kotlin + Jetpack Compose + WebView，连接列表、默认卡片和胶囊按钮与 iOS 保持一致的内容层级。

Linux 和 macOS 可用 [Rust CLI](cli/README.md) 启动本机 DSH Web、签发设备令牌和二维码，也可通过 [GPUI 桌面端](desktop/README.md) 启停服务、打开工作区和管理 DSH 版本。Docker / Compose 固定版本镜像见 [Docker 部署说明](docs/docker.md)。

| 组件 | 用途 |
| --- | --- |
| iOS、Android | 保存已有 DSH Web 连接，用链接或扫码添加设备，在应用内打开工作区 |
| macOS、Linux 桌面端 | 管理本机服务和远程连接，从状态栏打开工作区 |
| `dshctl` | 在 macOS、Linux 启动网关，管理设备令牌、监听地址和网络接入 |

## 现在可以做什么

- **长按添加，直接扫码**：iOS、Android 首页的空态「添加连接」和右上角加号都支持长按；识别有效启动码后保存配置，留在首页，不自动打开工作台或设为默认。Android 扫码跟随系统方向与旋转锁定。
- **管理多个工作区**：默认连接独立置顶，一键「打开工作区」；其他连接用横向 `⋯` 菜单编辑、收藏、复制地址或清理登录状态。超长名称单行省略，收藏标记独立保留；有连接时不再重复显示底部添加按钮。
- **让网页多一点空间**：iOS 工作台不显示标题，右侧竖排「更多 / 返回」闲置后收成贴边短条，轻点或向左拖动唤出，长按短条可上下调整位置。Android 保持全屏网页与系统返回操作。
- **按习惯调整外观**：支持浅色、深色与主题色；iOS 保存操作使用系统玻璃按钮，Android 使用轻高光胶囊按钮和分组内容卡片。
- **保留连接，保护凭据**：启动令牌加密保存在本机；上传、下载在应用内与系统文件界面之间完成，下载地址和网页登录态不交给外部浏览器。

## 视频演示

[![DSH Connect：新版连接列表、长按扫码与 iOS 贴边玻璃控件](docs/media/dsh-connect-cover.png)](docs/media/dsh-connect-1080p60.mp4)

[45 秒完整版](docs/media/dsh-connect-1080p60.mp4) · [15 秒社交媒体短版](docs/media/dsh-connect-short-1080p60.mp4) · [HTML 时间线](docs/promo/index.html)

4:3 · 1440×1080 · 60fps，附原创配乐与中英字幕。视频使用 HTML/CSS/SVG 重建当前界面并逐帧导出；地址、输入内容和配对图案均为演示数据。制作方法与发布文案见 [宣传素材说明](docs/promo/README.md)。

## 下载安装

从 0.7.0 起按组件分别发布 GitHub Release（四个组件均为 `0.7.0` 稳定版）：CLI 用 `cli-v0.7.0`、桌面端用 `desktop-v0.7.0`、Android 用 `android-v0.7.0`、iOS 源码用 `ios-v0.7.0`，另保留 `v0.7.0` 迁移 Release 供旧版客户端看到人工迁移说明（不含二进制资产）。所有组件包仍使用 `DSH-Connect-<版本>-<平台>-<架构>` 命名，发布说明模板见 [docs/releases/](docs/releases/)：

| 组件 / 平台 | 架构 | Release / 安装包 | 说明 |
| --- | --- | --- | --- |
| Android 8.0+ | arm64-v8a、armeabi-v7a、x86、x86_64 | `android-v0.7.0`：`-android-release.apk` | 单个通用包已含四套 ABI；minSdk 26 / targetSdk 36，同一签名可覆盖升级 |
| macOS 11+ | Universal（arm64 + x86_64） | `desktop-v0.7.0`：`-macos-universal.dmg` | 内含 `DSH Connect.app` 与 `dshctl`，Apple Silicon 与 Intel 通用。当前公开仓库环境未验证 Developer ID/公证，临时签名包首次打开需在访达中右键「打开」 |
| Linux | x86_64 | `desktop-v0.7.0`：`-linux-x86_64.tar.gz` | 内含 `dsh-desktop` 与 `dshctl`，依赖 GTK 3、WebKitGTK 4.1、AppIndicator 与 xdotool |
| Linux | aarch64 | `desktop-v0.7.0`：`-linux-aarch64.tar.gz` | 同上，用于 ARM 服务器、Asahi/树莓派类 ARM Linux 桌面 |
| macOS / Linux | Universal、x86_64、aarch64 | `cli-v0.7.0`：`-cli-<平台>.tar.gz` | 只要命令行工具时用这个：包内只有 `dshctl`、`LICENSE` 与第三方声明，不依赖 GTK/WebKit |
| iOS 17+ | arm64 | `ios-v0.7.0`：仅源码发布 | 不提供 IPA/预编译包；需要 Apple 开发者签名（含分享扩展与 Packet Tunnel 能力），请按下方「构建」自行编译 |

每个二进制安装包旁都有同名 `.sha256` 校验文件。桌面端安装包使用暂存签名，不包含开发者 ID 签名与公证（0.7.0 发行前仍需在带证书/公证凭据的环境完成签名与公证验证）。

应用内可以检查更新：桌面端在「设置 → 关于 DSH Connect」，Android 在「设置 → 关于 → 版本更新」，命令行用 `dshctl self check`。从 0.7.0 起各端通过 GitHub Releases API 分页筛选本组件前缀（`cli-v` / `desktop-v` / `android-v` / `ios-v`）的最新稳定 Release，跳过其它组件、预发布与 draft；旧版客户端只接受 `v0.7.0`、`v0.6.18` 旧 tag 白名单，看到 `v0.7.0` 迁移说明后按链接到组件 Release 手工安装。Android GitHub 发行版与 macOS 桌面端在用户主动点击下载后，会在应用内下载并校验（SHA-256、包名/身份/签名/版本等），再交给系统安装器（Android）或只读挂载 DMG 打开 Finder 拖入 Applications（macOS）；校验失败或缺少完整资产时保留原版本并只提供发布页。Linux 桌面继续手工安装。iOS 在「设置 → 关于 → 检查更新」查看新版本：0.7.0 为源码渠道，显示发布说明与重新签名指引，配置了 App Store / TestFlight 的构建打开对应官方入口，不自行安装 IPA。`dshctl self update` 仍会下载对应平台包、校验 SHA-256 后原地替换 CLI 二进制。详见 [应用内更新与发行渠道](docs/app-updates.md) 与 [分组件发布说明](docs/RELEASING.md)。

当桌面端运行带远程更新接口的新版 `dshctl` 网关时，Android / iOS 首页会在对应连接有 DSH 更新时，于该行「更多」按钮右上角显示蓝色小点，菜单里出现「更新桌面端 DSH 至 x.y.z」。确认后手机会通过设备令牌触发那台电脑的网关，在旧服务运行时预装当前渠道最新版，再短暂停网关、切换并启动，失败会自动回滚；手机跨网关重启继续跟踪进度。旧版网关、普通 DSH Web 地址或没有配对令牌的连接不显示更新入口；手机不能选择任意版本或降级，也不远程更新 DSH Connect 桌面 App 本身。网关每 30 分钟检查一次更新，接口与任务文件细节见 [CLI 说明](cli/README.md#远程-dsh-更新)。

桌面端目前只实现 macOS（Cocoa / WKWebView）与 Linux（GTK / WebKitGTK）两套后端，暂不支持 Windows。

**0.7.0 已知限制**：Docker 镜像仅完成本地 Dockerfile/Compose/文档与调研，**不发布 GHCR 或其它镜像**；真实 Docker 多架构构建、Android 真机覆盖安装、macOS Developer ID 签名/公证、Apple 商店/TestFlight 真机渠道尚未在相应环境验证；iOS 0.7.0 只提供源码渠道。

## 运行效果

以下移动端配图与宣传片共用 HTML 界面组件，按当前原生布局与配色重建；桌面端为测试环境运行截图。连接均使用 `example.com` 示例域名，不含真实地址、令牌或有效配对二维码。

### iOS

iPhone 连接主页、玻璃保存按钮与无标题工作台（控件展开状态）：

<p>
  <img src="docs/media/current-ui/ios-home.png" width="250" alt="iOS 连接主页：默认卡片与分组列表">
  <img src="docs/media/current-ui/ios-form.png" width="250" alt="iOS 编辑连接：底部 Liquid Glass 保存按钮">
  <img src="docs/media/current-ui/ios-workspace.png" width="250" alt="iOS 工作台：右侧更多与返回玻璃控件">
</p>

iPad 双栏展示连接列表、默认连接详情和管理操作：

<p>
  <img src="docs/media/current-ui/ipad.png" width="720" alt="iPad 双栏连接管理界面示意">
</p>

### Android

与 iOS 对齐的连接列表、固定底部保存按钮，以及新的主题分段和色板：

<p>
  <img src="docs/media/current-ui/android-home.png" width="250" alt="Android 连接主页：默认连接置顶、横向更多菜单">
  <img src="docs/media/current-ui/android-form.png" width="250" alt="Android 添加连接：底部固定保存并打开">
  <img src="docs/media/current-ui/android-settings.png" width="250" alt="Android 设置：主题分段与两行主题色色板">
</p>

### 桌面端

`dsh-desktop` 使用 Smartisan 风格的管理界面，管理本机 DSH 服务并查看版本：

<p>
  <img src="docs/screenshots/desktop-settings.png" width="420" alt="桌面端设置">
  <img src="docs/screenshots/desktop-updates.png" width="420" alt="桌面端版本管理">
</p>

DSH Connect 使用 DeepSeek Harness 提供的工作区和运行时。已有 DSH Web 服务时，客户端可以直接连接。需要管理本机服务时，先安装可在 `PATH` 中找到的 `dsh`，再按 [CLI 快速开始](cli/README.md) 启动网关。桌面端支持在同一局域网、Tailscale、VPN 或反向代理环境使用，具体取决于目标地址的可达性和网关配置。

- [桌面端安装与使用](desktop/README.md)
- [隐私与数据存放](docs/PRIVACY.md)
- [开源前检查、构建与发布](docs/RELEASING.md)
- [0.7.0 分组件发布说明模板](docs/releases/)
- [应用内更新与发行渠道](docs/app-updates.md)
- [Docker / Compose 部署](docs/docker.md)
- [报告安全问题](SECURITY.md)

## 使用

1. 首次打开是连接列表空态。短按中央「添加连接」或右上角加号进入表单；长按这两个入口直接扫码，识别成功后保存配置并留在首页。已有连接时，只保留顶部添加入口；Android 折叠屏双栏将该入口放在侧栏顶部。
2. 手动添加时输入名称与 DSH Web 地址，也可以粘贴终端打印的完整启动 URL，或在表单里扫码后点击底部「保存并打开」。应用会拆出启动令牌并加密保存，保存的 `baseUrl` 不含 token、fragment 或敏感查询参数；编辑已有连接时按钮显示「保存修改」。
3. 选择直连、Tailscale 或 WireGuard。Tailscale 复用官方客户端，WireGuard 可导入配置启动隧道，也可检查并使用已连接的系统 VPN。HTTP 明文连接仍须符合平台的网络安全策略。
4. 点击连接行或默认卡片的「打开工作区」进入 DSH Web。Android 系统返回先退回网页历史，历史起点返回连接列表；iOS 使用右侧浮动「更多」操作网页，用下方返回按钮回连接主页。
5. 通过连接行尾的 `⋯` 可编辑、收藏、设为默认、清除该连接的登录状态或删除；Android 也可长按连接行打开管理菜单。设置页可切换深/浅色、选择主题色、减少动画、截屏保护并查看脱敏诊断。
6. 启动令牌在 Android 使用 Keystore 保护的加密信封，在 iOS 使用 Keychain 保护的加密存储。后续打开先走稳定入口 URL/Cookie；主框架 401 时自动用已保存令牌恢复一次，仍失败才提示更新或重新认证。服务端撤销/更换令牌后仍需填一次新值。

地址应与终端打印的公开启动地址一致，保留端口和路径前缀。服务挂在域名根路径时不要自行添加 `/ui/`。

移动端可在连接菜单选择「添加到分屏」，也可从 iOS 工作区「更多」或 Android 返回确认面板进入「分屏工作区」。点击左侧空槽，当前网页会缩进该槽，右侧回到连接主页。顶部可滚动查看首页的全部已保存连接。选择直连连接即可在主窗打开。点已有预览可调回原页面，若主窗已有网页，两页会交换位置。分屏支持一个主窗和三个预览窗，VPN 门禁连接仍通过单窗打开。

Android 重复扫描同一地址与相同令牌时保留原有配置；不同令牌会创建独立配置。扫码不会替你确认明文 HTTP：任意 HTTP 地址都可以保存，打开前仍需在编辑页开启“允许此连接使用明文 HTTP”。开启后不再限制 IP 段或域名后缀，包括公网 IPv4、IPv6 和任意合法域名。iOS 工作台贴边短条的位置会在调整后记住。

## 语言

移动端支持简体中文和英文，默认跟随系统语言：

- **Android：** 在「设置 → 语言」选择「跟随系统 / 简体中文 / English」。Android 13+ 也可在系统的应用语言设置中切换，两处设置保持同步。
- **iOS：** 在「设置 → 语言 → 更改应用语言」进入 iOS 的应用设置，选择简体中文或 English；由系统保存并应用语言选择。

语言设置只影响原生界面。连接名称、地址、远程 DSH 网页及服务端返回的内容保留原样。翻译资源和维护方式见[国际化说明](docs/LOCALIZATION.md)。

## 构建

### iOS

需要 Xcode、XcodeGen 和 Go；最低部署目标为 iOS 17。工程内固定了 WireGuardKit 源码，首次构建会下载对应的 Go 模块。

```sh
brew install xcodegen go
cd ios
xcodegen generate
open DSHApp.xcodeproj
```

在 Xcode 中选择模拟器运行；真机需要在主 App 和 ShareExtension 的 Signing & Capabilities 中选择自己的开发团队，并配置同一 App Group 和专用 Keychain group。工程使用可重复生成的 XcodeGen 配置，不提交生成的工程。

```sh
xcodebuild -project DSHApp.xcodeproj -scheme DSHApp \
  -destination 'platform=iOS Simulator,name=iPhone Air' test
```

按本机可用模拟器修改 destination。未签名的 device archive 只用于编译验证，不能当作可安装 IPA。

iOS 分享流程：在系统分享面板选择「保存到 DSH Connect」，扩展确认接收并加密暂存；下次打开主 App 时预填添加页，仍需确认保存。完整链路需要正确的团队签名与共享容器权限。

### iOS 导航与工作区

连接主页是 `NavigationStack` 的根，工作区/编辑/设置都以 push 进入。编辑和设置保留系统导航栏；工作区隐藏标题与导航栏，右上角竖排显示原生玻璃控件：上方「更多」，下方「返回连接主页」。

工作区的「更多」弹出菜单提供后退、前进、刷新、复制当前地址（已去敏）、用 Safari 打开、连接主页和清理此连接的登录状态。控件闲置约 4 秒后收成右侧短条，点击或从短条向左拖动可唤出；菜单打开、手指按住或 VoiceOver 使用时暂停收起。

浮动控件遵循屏幕安全区，展开与收起不改变网页尺寸、不重载页面。iOS 26 及以上使用系统 Liquid Glass；旧系统和减少透明度模式使用适配的回退表面。

### iOS 连接主页

连接和自适应行为沿用 `DSH_iOS_Connections_Design_Spec_v2.0.md`，当前视觉与交互见 [Liquid Glass 界面说明](docs/ui-design/ios-liquid-glass-smartisan/README.md)：

- 0 连接显示空状态与「添加连接」；1 个连接只显示一张卡；多连接默认连接置顶，其余保持稳定顺序。
- 普通窗口展示默认卡片与分组列表，点击连接行或默认卡「打开工作区」进入工作区；行尾横向 `⋯` 提供打开、编辑、默认切换、收藏、复制去敏地址、清除登录状态与删除确认。名称单行省略，完整名称保留在辅助功能朗读中。
- 普通窗口按可用几何判定：可用宽 < 520pt 或可用高 < 480pt 进入紧凑单列；普通 split 最小可用宽 520pt；820pt 是 regular 内容最大宽度，不是双栏门槛。系统报告垂直 `division region` 时按真实折痕位置分栏，不按窗口宽度均分。
- 地址展示与复制都会移除 userinfo、query 与 fragment；未探测的连接不显示在线/已登录状态。
- 打开、编辑、删除、默认设置仍走既有 `ProfileRepository` 与 `WebSession`，不改变 Token、Cookie、WebView 或认证行为。

### iOS 应用图标

图标与 Android 同源（`DSH_Icon_Theme_Kit_v1.0` 的 `icon-complete.svg`），按 iOS 规范栅格化为 1024×1024 不透明 PNG，放在 `ios/DSHApp/Resources/Assets.xcassets/AppIcon.appiconset`：

- `AppIcon-1024.png`：Official Light（浅底 + 深字 + `#4176E6` 箭头）
- `AppIcon-1024-dark.png`：Terminal Dark（深蓝底 + 白字 + `#7AAAFF`），iOS 18 起由系统在「深色图标」样式下自动使用
- `AppIcon-1024-tinted.png`：灰度图，供 iOS 18 着色图标样式

当前 iOS 版本未提供应用内切换图标：深浅由系统「主屏幕 → 编辑 → 自定义」的图标样式决定；Android 可在 App 内选择。

### Android

需要 JDK 17+ 和 Android SDK（platform 36、build-tools 36.0.0）。通过 `ANDROID_HOME` 或本机 `android/local.properties` 指定 SDK 路径。

```sh
cd android
./gradlew :app:assembleDebug :app:assembleRelease :app:testDebugUnitTest
```

Android 客户端保留 `DSH_Android_Design.md` 的 V1 功能边界，连接列表、编辑与设置使用 `ui/smartisan` 组件层，并按 [当前 Android / iOS 对齐说明](design/smartisan/android-ios-alignment.md) 调整布局：默认连接独立卡片、44dp 品牌方牌、单行标题、横向更多菜单与胶囊保存按钮。支持浅/深色、5 种固定主题色和 Android 12+ 系统取色；DSH WebView 不叠加原生工具栏或底部导航，只保留系统状态栏和返回能力。

多连接隔离优先使用 AndroidX WebKit `MULTI_PROFILE`（需在首次加载前绑定）；不支持该能力的 WebView 退回共享存储，并对同主机多连接明确提示限制，不用全局清 Cookie 模拟隔离。连接元数据与 UI 偏好存放在 Preferences DataStore；启动令牌只在 DataStore 中保存 Keystore 加密后的密文信封（绑定 profileId、规范化 baseUrl、参数名），明文不进入 Profile/StateFlow/日志。旧 AES 库会一次性迁移；0.3.0 之前被剥离的 token 无法恢复，升级后需要重新填写一次。

文件上传使用系统文档选择器（SAF），不申请全盘存储权限；认证 HTTP(S) 下载使用 SAF CreateDocument，逐跳校验精确 Origin 后才发送 Cookie，跨站重定向直接中止。Blob 文件经限定来源的消息桥在应用内保存，同源 iframe 也可使用；消息通道或 document-start 脚本不可用时提示升级，不提供页面加载完成后的晚注入兜底，也不转交外部浏览器或外部 WebView。系统保存界面只接收文件内容，用户主动打开文件时仅授权独立缓存副本的只读 URI。TLS 错误一律拒绝，不提供“信任并继续”。

debug 构建包名为 `com.bbbond.dshapp.debug`，与正式版隔离。仪器测试会重置测试目标包内的连接库和 WebView 数据，因此不会触碰正式版 `com.bbbond.dshapp`。

release 签名从本机 `android/keystore.properties` 读取（已 gitignore），格式见 `android/keystore.properties.example`。首次配置可直接运行交互式脚本（密码不回显，仅写入本机文件）：

```sh
bash scripts/setup-android-signing.sh "/绝对路径/你的.keystore"
```

未配置签名时 `assembleRelease` 产出 unsigned APK；配置后可用 `apksigner verify --print-certs` 校验签名指纹。

始终使用仓库 wrapper（Gradle 8.14），AGP 8.13.x 不兼容系统 Gradle 9.6+。debug APK 可用于本地安装；release 包还需要自己的发布签名配置。

```sh
ANDROID_SERIAL=emulator-5554 ./gradlew :app:connectedDebugAndroidTest
```

设备测试会创建和清理测试 App 内的样例连接。用 `adb devices` 查看可用的模拟器或测试真机，并将示例中的 `ANDROID_SERIAL` 替换为对应设备。Android 分享 `text/plain` 启动地址到 App 后直接预填添加页。

## 存储与连接

- Android：非敏感 Profile 字段（不含 Token/Cookie/密码）在 Preferences DataStore；WebView Cookie、LocalStorage、IndexedDB 由 Chromium 按 WebView Profile 管理。
- Android：启动令牌使用 Keystore 加密并以密文保存在 DataStore。重启后先打开稳定的 `baseUrl`，主框架返回 401 时尝试用已保存的令牌恢复一次。旧 AES 库迁移成功后才删除，失败则保留并提示。
- TLS 默认按系统信任验证；任何证书错误都拒绝连接，不提供忽略/继续入口，也不持久化“信任指纹”。Android NSC 的 `base-config` 当前为 `cleartextTrafficPermitted=true`，应用层由 `CleartextGate`/`UrlNormalizer` 划界：HTTPS 放行；回环 HTTP 视为设备内部地址；其他 HTTP 须逐连接勾选同意，开启后允许任意合法主机，不限制 IP 段或域名后缀；WebView 明文请求还须与连接精确同源。系统级放行会产生 lint `InsecureBaseConfiguration` warning，需作为已知安全边界保留。添加 HTTP 连接时，在编辑页明确开启该连接的明文 HTTP 开关。旧配置键 `allowPrivateHttp` 保持兼容，现在表示允许任意 HTTP 主机。iOS 系统层允许原生和 WebKit 明文传输，应用层在导航、校验与下载前检查此授权；HTTPS 证书仍按系统信任校验。
- 文件上传/下载走 SAF；下载只允许与连接精确同源，逐跳校验重定向，跨源立即中止且不转发 Cookie。日志和诊断不记录 URL 查询参数、Token、Cookie 或网页内容。
- “打开文件”的缓存副本以 24 小时为过期阈值，在下次准备缓存时清理，并非到期自动销毁。文件的临时只读 URI 授权由 Android 管理，通常随接收方 Activity 栈结束而失效，与缓存阈值不同；不会在退出工作台时删除仍可能被查看器读取的副本。
- iOS 使用 Keychain/AES 整库加密与独立内存 WebKit 会话，加密 Cookie 快照提供冷启动恢复；LocalStorage/IndexedDB 不跨会话持久化。打开连接先使用稳定地址和 Cookie，主框架 401 时最多恢复一次保存令牌。证书错误直接拒绝，历史应用内指纹信任不再生效。
- iOS 普通 HTTP(S) 下载使用 WKDownload，逐跳校验精确 Origin；Blob 消息按 WebKit 提供的 frame Origin 校验。同源 iframe 可下载，跨源或不透明来源被拒绝。系统保存界面只接收文件内容，下载地址和登录态不交给外部浏览器。临时文件使用独立目录与设备文件保护，保存或取消后清理。
- 分享链接和启动 token 不写应用日志，不通过外部链接向第三方站点转发。

## 应用图标

图标直接采用 `DSH_Icon_Theme_Kit_v1.0` 素材包，未重绘字形：

- `res/drawable-nodpi/`：`dsh_{dark,light}_background.png`、`dsh_{dark,light}_foreground.png`、`dsh_foreground_monochrome.png`（1024×1024，原包资源）
- `res/mipmap-anydpi-v26/ic_launcher_dark.xml` / `ic_launcher_light.xml`：两套主题的自适应图标，均带 Android 13+ 主题化 `monochrome` 层

### 在应用内切换图标

设置 → **图标样式** 可手动选择深色 / 浅色，立即生效。

实现方式是 `activity-alias`：`MainActivity` 不再自己挂 LAUNCHER 入口，改由 `.LauncherDark` 与 `.LauncherLight` 两个 alias 各自声明图标，运行时用 `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)` 启停，让启动器只看到一个入口。`LauncherIcon.resolve()` 通过系统解析真实组件名——AGP 会按 **namespace** 重写 alias 的 `android:name`，而 applicationId 带 `.debug` 后缀，直接拼字符串会拼出不存在的组件。

组件启停状态由系统持久化，重启与升级后保持；切换后个别启动器需要稍等或重启桌面才刷新图标。

**一处必要的适配**：素材包的前景按 108dp 画布给到约 62% 横向占比，按圆形遮罩的 66dp 安全区换算，右下角下划线右端会越界（MI 6 实测被裁）。原始 PNG 未改动，只在 `dsh_*_foreground_masked.xml` 里包一层 `inset 5%` 把前景等比收到 90%，实测蓝色图形距圆形边界仍有约 12% 半径的余量。

素材包说明：这是以 DSH 配色为参考的非官方 App 图标提案，不是 DeepSeek 官方商标授权；发布前仍应核对目标 DSH 版本与品牌使用规则。

## iOS VPN

- Tailscale 首次使用时，在官方客户端登录并完成 VPN 授权。用「快捷指令」创建包含 Tailscale「连接」动作的快捷指令，命名为 `DSH Tailscale Connect`，也可以在 DSH Connect 填写其他名称。选择 Tailscale 连接后，点「连接 Tailscale」，运行完快捷指令再返回 DSH Connect。
- WireGuard 可从「文件」导入 `.conf`。配置保存到设备专用钥匙串，连接由 DSH Connect 的 Packet Tunnel 扩展建立。iOS 按 AllowedIPs 路由设备流量，离开工作台时 DSH Connect 请求停止自己启动的隧道。
- 真机构建给主 App、分享扩展和 PacketTunnel 选择同一个开发团队。主 App 与 PacketTunnel 的签名需要 Network Extensions 的 Packet Tunnel 能力，并共享 `$(AppIdentifierPrefix)com.bbbond.dshapp.vpn` 钥匙串组。
- VPN 工作台先检查到服务器地址和端口的隧道路径，再创建 WKWebView。探测不发送令牌或 Cookie，网页继续使用原有的 TLS 与鉴权规则。

## Android VPN

- Tailscale 需要安装官方客户端并在其中登录和授权。支持连接快捷操作的版本可由 DSH Connect 发起连接；其他版本打开客户端完成连接后，在 DSH Connect 验证当前 VPN。
- VPN 支持从系统文件选择器导入一份 WireGuard `.conf`。配置使用 Android Keystore 加密保存；内置隧道只用于 DSH Connect，离开工作台后释放。
- 打开 VPN 连接时，应用先用当前 VPN 检查目标路由和 DSH Web 是否能响应。探测不发送启动令牌或 Cookie。登录、TLS 和 HTTP 策略仍由原有流程处理。
- Android 同时只能运行一条系统 VPN。切换客户端前，界面会说明对现有 VPN 的影响。
- 真实隧道与真实 DSH 路径尚未在本仓库验证；以上描述的是当前实现，不代表验收通过。

## Android V1 已知限制

- 已验证设备：MI 6 / Android API 35 / System WebView 156；折叠屏、平板、分屏、Tailscale、系统 VPN、Android 16/17 未具备环境验证。
- 是否支持 `MULTI_PROFILE` 取决于设备 WebView 内核；不支持时退回共享存储，同主机多连接不保证账号隔离。设置页显示实际策略。
- Android 不支持 HTTP Basic/Digest 等原生用户名、密码认证：WebView 收到认证挑战一律取消，不弹出密码框，也不保存或提交这类凭据；原生下载遇到此挑战直接失败。DSH 的 Token/Cookie 登录与普通网页登录继续保留；HTTP 密码挑战不会触发已保存启动令牌的恢复。需要反向代理密码认证的服务器会显示不支持提示。
- 手动拖拽排序未实现（按收藏/最近访问/名称排序）。
- 0.3.0 之前版本为避免持久化凭据而剥离了 token；升级到 0.4.0 后这些旧 token 无法恢复，需要重新填写一次。之后会加密保存并复用。
- 0.2.0 升级到 0.3.0 时，若启用独立 WebView Profile，旧共享 Cookie 不会迁移，可能需要重新认证一次。

完整实现对照、迁移实测与未验证清单见 [Android V1 设计符合性记录](docs/shared/android-v1-conformance.md)；双端验收记录见 [验收记录](docs/shared/acceptance.md)。
