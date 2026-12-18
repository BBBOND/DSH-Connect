# DSH Connect 桌面端

GPUI 桌面端通过同一个 dshctl 管理本机 DSH。窗口可启动、查看和停止服务，在应用内打开工作区，以及查询和切换 DSH 版本。关闭窗口后可通过状态栏菜单重新打开，退出桌面端后 CLI 启动的服务依然运行。

状态栏菜单的 **Open DSH Connect** 打开管理页，**Open workspace** 直接进入应用内工作区。服务未运行时会先启动，已有工作区窗口时会切回该窗口。

在状态栏菜单的 **远程连接** 中可以直接打开已保存的其他电脑的工作区。新增、更新或移除连接后，菜单会同步。

在 macOS 关闭最后一个窗口后，应用从 Dock 隐藏并保留状态栏图标。从状态栏重新打开管理页或工作区时，Dock 图标会恢复。要退出桌面端，可使用状态栏菜单的 **Quit DSH Connect**。

**Updates** 按 Stable、RC、Beta、Alpha 和 Other 渠道查看，每页显示 6 个版本。应用启动时读取上次检查结果，随后每 30 分钟检查一次。在此页可手动检查，选定版本后确认安装、升级或回退。**更新** 按钮会把当前渠道的最新版本先下载到 `dshctl` 的独立运行时目录（旧服务继续工作），装好校验后才短暂停止、切换并重启 DSH；新版本启动失败会自动回退到原版本。逐版本安装/回退仍需先停止 DSH。

在 **设置 → 界面语言** 可选择跟随系统、简体中文或 English。默认跟随系统，设置自动保存。工作区内嵌的 DSH Web 由其自身管理语言。

在 **设置 → 主题色** 可在锤子蓝、锤子红、暖棕、暮紫、松绿之间切换；选择写入本机配置，重启后保留。管理窗口使用透明标题栏，红绿灯悬浮在侧栏上方，内容延伸到窗口顶部；工作区保持原生标题栏，可用 **视图 → 刷新页面**（⌘R）刷新当前页面。

在 macOS 13 或更新版本的 **设置 → 登录时启动** 可以让 DSH Connect 随当前用户登录自动打开。开关使用系统登录项，macOS 要求授权时可在应用内打开系统设置完成确认。

在 **设置 → 对外开放** 可在本机监听 `127.0.0.1` 和所有 IPv4 网卡 `0.0.0.0` 之间切换。端口及外部地址沿用现有配置。服务运行中切换后，点击 **重启 DSH 以应用**。HTTP 网关监听所有 IPv4 网卡时自动列出本机局域网地址，反代域名仍可在工作区的 **外部地址** 中填写。

在 **设置 → 关于 DSH Connect** 可以检查桌面端自身是否有新版本。检查通过 `dshctl self check --json` 读取本仓库 GitHub Release 的最新版本：首次进入设置时自动检查，再次进入时距上次检查超过 30 分钟才会重新检查；手动点击 **检查更新** 会立即重新检查。发现新版本且包含精确匹配的 macOS 安装包与 `.sha256` 时，macOS 可在应用内点击下载：校验完成后弹出确认，确认后只读挂载 DMG、校验镜像内的应用身份/签名/公证/版本与架构，再打开 Finder 并退出当前进程，由用户把应用拖入 Applications 后推出磁盘映像。取消、挂载或校验失败时当前应用继续运行；校验失败的文件不会进入手工安装。缺少完整资产或当前为 Linux 时只显示可信发布页与手工安装说明。Sparkle 自动替换路径尚未启用，详见 [应用内更新与发行渠道](../docs/app-updates.md)。

```sh
cargo install --locked --path cli
cargo run --locked --release --manifest-path desktop/Cargo.toml
```

可用 `DSHCTL_BIN` 指定 dshctl 路径。桌面端启动 dshctl 网关，由它代理本机 DSH Web 并统一处理登录。**Open workspace** 和 **Copy workspace link** 复用同一个可撤销的桌面令牌。DSH 重启后，已配对设备仍可使用原链接，已登录的浏览器也可继续使用有效的网关会话。

桌面端沿用 CLI 的环境变量，例如 `DSHCTL_LISTEN` 和 `DSHCTL_PUBLIC_URL`。通过 CLI 成功配置的固定监听地址、访问地址和 TLS 设置，重启时也会由桌面端复用。已有网关可在桌面端刷新后打开。

Workspace 展示实际网关监听地址、内部 DSH Web 地址和外部访问地址。在 **External address → Edit** 填写客户端最终访问的 HTTP 或 HTTPS 地址，包括反向代理的域名及端口。保存后同一条地址可用于配对，清空输入可删除手动地址。

网关实际监听 `0.0.0.0` 且报告可选网络地址后，在服务卡片点击 **添加设备**。同一局域网可选择电脑的局域网 IP。手机可以扫码，另一台电脑可以用 **复制配对链接** 得到的链接添加。为每台设备单独生成配对码。用 `dshctl token list` 查询令牌 ID，用 `dshctl token revoke TOKEN_ID` 撤销。

在另一台电脑打开 **连接 → 添加连接**，粘贴配对链接并保存。点击 **打开工作区** 即可在桌面端访问远端服务。也可以添加不含令牌的 HTTP(S) 网关根地址。再次添加同一网关的新配对链接会更新令牌。移除连接会删除本机保存的链接。

也可以在服务端运行 `dshctl token create "桌面连接" --url "https://dsh.example.com:8443/"` 签发链接。使用 `dshctl status` 列出的、另一台电脑可以访问的地址。

配对链接含访问令牌，请只发给要授权的设备。桌面端将链接保存在仅当前用户可读写的本机配置文件中，连接列表只显示网关地址。

按 [CLI 网络接入说明](../cli/README.md) 配置 Tailscale Serve、VPN、端口映射或反向代理，完成后在桌面端刷新。

macOS 使用系统标题栏、菜单栏模板图标和 WKWebView，需要 Xcode 和命令行工具。Linux 使用桌面环境的窗口装饰、GTK 状态图标和 WebKitGTK，需要 GPUI 的图形系统依赖，以及 GTK 3、WebKitGTK 4.1、libayatana-appindicator 或 libappindicator、libxdo 的开发包。在 GNOME 上需要有可显示 AppIndicator 的面板扩展。

macOS 上可通过当前 Xcode 提供 bindgen 所需的 libclang。

```sh
LIBCLANG_PATH="$(dirname "$(xcrun --find clang)")/../lib" \
  cargo run --locked --release --manifest-path desktop/Cargo.toml
```

- [GPUI 构建依赖](https://docs.rs/gpui/0.2.2/gpui/)
- [原生 WebView 构建依赖](https://docs.rs/wry/0.54.2/wry/)
- [Linux 状态图标依赖](https://docs.rs/tray-icon/0.21.3/tray_icon/)
- [CLI、网络接入与扫码用法](../cli/README.md)

## macOS 安装包

在 Mac 上运行 `desktop/package-macos.sh`，会在 `dist/` 生成 `DSH-Connect-<版本>-macos-<架构>.dmg` 和 SHA-256 校验文件。默认 `DSH_MACOS_ARCH=universal`：同时构建 arm64 与 x86_64 再 `lipo` 合成通用 App，任何 Mac 都能直接运行；也可以用 `DSH_MACOS_ARCH=arm64` 或 `x86_64` 只出单一架构（体积更小）。构建前需要 `rustup target add aarch64-apple-darwin x86_64-apple-darwin`。可将 `DSH Connect.app` 拖入「应用程序」。安装包内置 dshctl，使用本机安装的 Node.js 和 DSH，默认读取 `~/.dsh` 与 `~/.dshctl`。

从改名前的版本升级时，先退出旧版并将旧 `.app` 移出「应用程序」，再拖入 `DSH Connect.app`。新版会沿用现有的网关、工作区和语言设置。

构建默认使用临时签名（仅本地调试/旧包）。发行需要设置 `DSH_CODE_SIGN_IDENTITY` 为 Developer ID Application 身份、`DSH_EXPECTED_TEAM_ID` 为固定 Apple Team ID，并提供 `DSH_NOTARY_PROFILE`（notarytool keychain profile）完成应用与 DMG 的公证和装订；脚本会校验签名后的 Team/designated requirement、DMG 内完整 `.app`、两架构、签名及装订，并生成、校验 `.sha256`。`CFBundleVersion` 由稳定 `X.Y.Z` 版本号按 `major*1_000_000 + minor*1_000 + patch` 单调生成（拒绝预发布及 minor/patch ≥ 1000）。应用内更新当前只走手动确认后在 Finder 中拖入 Applications 的路径，不自动替换/重启；交接前会把旧版 `DSH Connect.app` 备份到 `~/Library/Application Support/DSH Desktop/updates/backup/`，新版启动核对实际版本并清理事务，设置页可在 Finder 中显示旧版备份用于手动恢复。详见 [应用内更新与发行渠道](../docs/app-updates.md)。
