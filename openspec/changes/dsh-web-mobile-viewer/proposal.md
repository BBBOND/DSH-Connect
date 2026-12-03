# Proposal

## Why

用户已将 DeepSeek Harness Web（`dsh --profile web`）部署在家庭服务器上，通过反向代理以 `https://dsh.example.com:8443` 访问。在 iPhone / Android 手机上目前只能用浏览器打开：每次启动都要从 DSH 终端输出里找回带 process token 的完整启动 URL，粘贴繁琐；Safari/Chrome 标签页也容易丢失会话 cookie，无法做到"点开即用"的稳定体验。需要一个原生 App 壳（iOS 用 SwiftUI、Android 用 Kotlin Compose），内嵌 WebView 承载 DSH Web，把链接与 token 首次绑定一次、本地加密存储，之后每次打开自动带上 token 直达 DSH Web。

## What Changes

- 新建一个移动端项目仓库，包含 iOS（SwiftUI + WKWebView）与 Android（Kotlin + Jetpack Compose + WebView）两个原生 App，共享同一套需求与视觉行为约定。
- 首次启动进入"绑定流程"：用户粘贴 DSH Web 的完整启动 URL（含 token 查询参数），App 校验可访问后保存链接与 token；Token 可留空，之后可补填并重新绑定。
- 链接与 token 使用平台官方安全机制加密保存：iOS 为 Keychain 保护密钥 + AES-GCM 加密落盘；Android 为 Android Keystore 支撑的密文信封，绑定 profileId、规范化 baseUrl 与参数名。保存失败不得覆盖或清空既有凭据。
- 支持添加多个 DSH Web 链接（多环境：家庭、远程隧道等），支持编辑、删除、重命名、重新粘贴 token。
- 支持为每台设备设置"默认启动链接"：冷启动直接加载默认链接对应的 DSH Web，无需手动选择。
- 启动策略按平台收敛：iOS 按既有会话模型重放 token URL；Android 先以稳定根 URL/Cookie 进入，主 frame 401 时用加密保存的 token 单次恢复，二次 401 停止自动恢复并提示更新凭据。303 跳到清洁地址是正常交换路径，不是失效信号。
- 支持从系统分享面板接收 DSH Web URL 快速添加（Android 分享后直接预填；iOS 分享扩展确认接收并加密暂存，下次打开主 App 时预填），并支持粘贴板检测提示。
- 应用身份：iOS 接入浅色 / 深色 / 着色三套 AppIcon，由系统图标样式选择；Android 采用 DSH 图标包，深/浅两套桌面图标可在设置中切换，通过 `activity-alias` 启停，状态持久化。
- 原生界面与设置：Android 采用 Material 3 Expressive 作为原生管理层规范，Liquid Glass 只做视觉材质与少量动效且可关闭；设置中提供主题、动态色、玻璃效果、减少动画、截屏保护、脱敏诊断；iOS 工作区保留系统导航返回，页面内操作收进「更多」菜单。
- 设备能力：Android 在设置中提供摄像头 / 麦克风授权入口，网页仅对已保存连接的可信 Origin 放行；文件上传 / 下载走 SAF，下载按同源与逐跳重定向校验；退出工作台前二次确认。
- 自适应布局：iOS 添加连接页按窗口宽高联合判定紧凑单栏、紧凑短屏、双栏三种形态；iPhone Duo 半折叠时按系统 `division region` 的真实铰链位置分栏，左侧品牌图标、右侧表单，输入状态在旋转 / 折叠中保持。

## Capabilities

### New Capabilities

- `connection-profiles`: 多链接配置的增删改查、命名、默认链接标记与按设备持久化。
- `secure-credential-storage`: 链接与 token 的本地加密存储与读取（平台安全存储 + 加密落盘）。
- `launch-flow`: 冷启动路由：无配置进入绑定流程，有配置直接加载默认链接对应的 DSH Web。
- `web-view-hosting`: WebView 承载 DSH Web 的行为：导航控制、外部链接处理、会话保持与刷新。
- `token-validation`: 绑定时的可达性校验与运行期 token 失效检测、重新绑定引导。
- `app-identity`: 双端应用图标资源、iOS 系统图标样式与 Android 应用内图标切换。
- `adaptive-layout`: 按窗口宽高、安全区与系统铰链信息选择原生布局，并在形态变化时保持编辑状态。
- `native-shell-preferences`: 原生层主题 / 动态色 / 玻璃 / 动效 / 隐私设置、工作台操作入口与退出确认。
- `device-capabilities`: 摄像头 / 麦克风运行时权限、SAF 文件选择与下载、可信 Origin 与 TLS 安全边界。

### Modified Capabilities

（无 —— 本项目为新建，尚无已归档能力。）

## Impact

- 全新仓库，无既有代码受影响。
- 新增 iOS 工程与 Android 工程，各自使用官方语言与 UI 框架（SwiftUI / Kotlin Compose），不引入跨平台运行时。
- iOS 新增 Share Extension、App Group 与 Keychain access group；Android 新增 `activity-alias`、运行时权限、SAF 与 WebView multi-profile 适配。
- 对 DSH Web 本身零改动：App 只消费带 token 的启动 URL；不要求 DSH 新增接口。
- 风险点：token 属于 process credential，加密存储与"仅本机"可解密是安全底线；反向代理后面的自签名证书场景在 Android V1 中一律拒绝，iOS 保留按 baseUrl 记忆的手动信任流程。
