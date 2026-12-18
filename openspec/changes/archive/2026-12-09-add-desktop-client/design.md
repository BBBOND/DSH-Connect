# Design

## Context

桌面端是一个 Rust + GPUI 0.2.2 的壳层应用：macOS 用 WKWebView（wry 0.54.2），Linux 用 WebKitGTK，状态栏图标用 tray-icon 0.21。它不实现 DSH 协议，也不直接管理 DSH 进程；所有服务状态与动作都通过 `dshctl` 子进程完成，DSH Web 只在工作区 WebView 中加载。

已经交付并需要补录的行为来自以下代码：

- `desktop/src/main.rs`：应用入口、窗口、菜单、托盘、`dshctl` 调用、`Work`/`Change` 状态机。
- `desktop/src/dashboard.rs`：工作区、连接、更新、设置四个页面。
- `desktop/src/workspace.rs`、`input_guard.js`：工作区 WebView、同源导航、输入守卫。
- `desktop/src/pairing.rs`、`remote_connections.rs`、`gateway_address.rs`：设备配对、远程连接、地址编辑。
- `desktop/src/tray.rs`、`appearance.rs`、`smartisan.rs`、`locale.rs`、`login_startup.rs`。
- `desktop/src/updates.rs`、`self_update.rs`：DSH 版本源与桌面端自更新。
- `desktop/tests/input_guard.test.mjs`、`desktop/README.md`、`desktop/package-macos.sh`、`design/smartisan/desktop-gpui.md`。

本变更的产物是规格补录，不是功能开发。macOS 是主要交付与验证平台；Linux 代码路径（GTK 托盘、WebKitGTK、打包工作流）存在，但本记录没有对 Linux 运行时做新的实测，相关差异在决策与风险中标注。

## Goals / Non-Goals

**Goals:**

- 把已交付的桌面端壳层行为写成可验证的契约，明确状态、边界与平台差异。
- 保持单一控制面：服务动作只经 `dshctl`，DSH Web 只在工作区 WebView 中打开。
- 把安全边界写清楚：精确同源、拒绝新窗口、不忽略 TLS 错误、根地址校验、私有连接存储。
- 覆盖 macOS 与 Linux 共享的行为，并单独说明只在 macOS 提供的行为（Dock、原生菜单、登录项）。
- 每条任务都能追溯到具体测试、命令或代码位置，避免把未验证的行为写成已验证。

**Non-Goals:**

- 不新增功能，不改变运行行为，不调整 CLI 或 DSH Web。
- 不支持 Windows（README 明确只有 macOS 与 Linux 两套后端）。
- 不做应用内自更新：桌面端只检查并打开下载页，`dshctl self update` 仍是 CLI 能力。
- 不重新定义 DSH 版本比较与发布资产规则；本变更只记录桌面端入口与使用方式。
- 不在本变更中补齐 Linux 运行时验收或登录项真机复测；这些是证据缺口，不是规格空白。
- 不把输入守卫的完整字符矩阵写进本能力；字符范围由已有的桌面输入能力记录，本能力只约束「只取消事件、不改页面」。

## Decisions

### D1. `dshctl` 是唯一服务控制面

管理页的每个动作都映射到一条 CLI 命令，桌面端不维护第二份服务状态：

| 界面动作 | 命令 |
| --- | --- |
| 刷新状态 | `dshctl status --json`、`dshctl dsh version`、`dshctl gateway address`、`dshctl gateway listen` |
| 启动 / 停止 / 重启 | `dshctl start`、`dshctl stop`、先 `stop` 再 `start` |
| 监听地址 | `dshctl gateway listen all` / `dshctl gateway listen local` |
| 外部访问地址 | `dshctl gateway address URL`；清除时 `dshctl gateway address --clear` |
| 工作区链接 | `dshctl token desktop --json` |
| 设备配对 | `dshctl token create "Device pairing" --url ADDRESS --json` |
| DSH 版本 | `dshctl dsh versions`、`dshctl dsh install VERSION` |
| 桌面端自更新 | `dshctl self check --json` |

`cli()` 先读 `DSHCTL_BIN`，否则使用与桌面端可执行文件同目录的 `dshctl`（安装包内置），最后才落到 `PATH`。macOS 上会补充 npm、Volta、fnm 与 Homebrew 的常见目录，并在子进程 `pre_exec` 中解除 SIGCHLD 屏蔽，因为 GPUI 工作线程默认屏蔽该信号，而 `dshctl` 内的 Tokio 需要用它观察子进程退出。CLI 非零退出时，错误取 stderr 前 400 字符显示，不伪造成功状态。

`snapshot()` 每次把 `status`、`dsh version`、`gateway address`、`gateway listen` 聚合为一个 `Change::State`，因此一次刷新中的界面状态来自同一时刻，而不是四个独立请求的拼接。

### D2. 管理窗口与工作区窗口分离

管理窗口 830×650，最小 660×480；macOS 上使用透明标题栏：没有系统标题文字和灰条，红绿灯悬浮在侧栏上方，内容延伸到窗口顶部，侧栏顶部留 36px。工作区窗口 1050×760，使用原生标题栏，标题为「DSH Connect 工作区」，远程连接时追加网关 origin；Linux 使用桌面环境的窗口装饰。工作区不提供自绘拖动层，窗口拖动、缩放与红绿灯交给 AppKit/GTK。

窗口生命周期按以下规则：

- macOS 关闭最后一个窗口时，GPUI 先报告窗口移除、AppKit 稍后才完成关闭，因此用 `cx.defer` + `cx.spawn` 延后把激活策略切到 `Accessory`，隐藏 Dock 图标但保留状态栏图标。再次打开管理页或工作区时切回 `Regular` 并恢复 Dock 图标。
- 关闭窗口只移除窗口，不停止 DSH；退出应用只由菜单「退出 DSH Connect」或状态栏退出触发。
- `on_reopen` 在应用被重新激活时打开管理窗口；已有管理窗口时聚焦而不是新建。
- 从状态栏打开工作区时先执行 `dshctl start`，再签发 `token desktop`；服务已在运行也无副作用，因为 `start` 是幂等的。
- Linux 上 GPUI 在最后一个窗口关闭时退出事件循环，因此状态栏图标由独立 GTK 进程持有，按需用 `--window`、`--open-workspace` 或 `--workspace` 启动子进程；工作区窗口用由 origin 和连接 ID 计算出的 GApplication ID 复用。

### D3. 工作区承载：独立窗口、精确同源、拒绝新窗口

`WorkspaceKey` 由 origin 与可选的已保存连接 ID 组成。同一个 origin 的受管工作区只复用同一个窗口；远程连接即使 origin 相同，不同连接也各自一窗，标题用 origin 区分。Linux 的 GApplication ID 由 origin 与非敏感连接 ID 哈希得到，第二次激活只呈现已有窗口，不重新加载。

启动地址校验：长度不超过 8192 字节；必须是 `http` 或 `https`；必须有 host；不得含 userInfo 与 fragment；query 允许携带 `token`。导航处理器只放行精确同源（scheme、host、port 全部相同，且无 userInfo）的 HTTP(S) 地址；`blob:`、跨源与带凭据的地址一律拒绝。新窗口请求统一 `NewWindowResponse::Deny`，不把外部链接交给系统浏览器。

工作区 WebView 使用 `with_incognito(true)`（非持久数据存储），关闭窗口即丢弃该窗口的网站数据；受管工作区每次重新打开都重新调用 `dshctl token desktop` 获取新链接。macOS 上「视图 → 刷新页面」（⌘R）只调用 `webview.reload()`，不注入页面脚本、不重建会话。

TLS 由 WebView 默认处理：代码没有注册证书 challenge 回调，也没有「忽略证书错误」的开关或配置，因此证书失败会按 WKWebView/WebKitGTK 的默认行为中止导航。`package-macos.sh` 的 ATS 例外（`NSAllowsLocalNetworking`、`NSAllowsArbitraryLoadsInWebContent`）只影响明文 HTTP 加载，不改变证书校验。

### D4. 输入守卫只拦截事件，不修补页面

macOS 的输入路径会把 AppKit 函数键码当成可打印文本插入编辑器。守卫在 `with_initialization_script` 阶段注入，先于页面脚本注册 `keydown`、`keypress`、`beforeinput`、`paste` 的捕获监听；命中 `U+F700–U+F747`、C0（保留 Tab/LF/CR）、C1 与 `U+007F` 时调用 `preventDefault` 并停止传播。

实现刻意不做「事后清理」：不读写 DOM，不修改 `value`、文本节点或选区，不补发合成事件。混合内容整段取消，`isComposing` 或不可取消事件放行。范围常量只在 Rust 定义，生成正则字符类后替换 `input_guard.js` 的占位符，避免两处漂移。行为矩阵与完整字符范围由已有的桌面输入守卫能力记录；本能力只把「不改页面」作为壳层契约。

### D5. 设备配对：服务端签发的单设备令牌 + 局域网地址过滤

配对只对「其他设备可访问」的地址开放，条件有两层：

- 网关实际监听 `0.0.0.0` 且端口非 0（`supports_listener`）；`[::]` 不算满足条件，因为当前实现只支持 IPv4 通配监听。
- 服务上报的 URL 过滤后至少有一个可被其他设备访问的地址。过滤排除 loopback、`localhost` 与 `*.localhost`、通配符域名、未指定/组播/广播 IP；允许局域网 IPv4/IPv6、Tailscale 域名与 HTTPS 域名。

用户选定地址后，桌面端调用 `dshctl token create "Device pairing" --url ADDRESS --json` 签发一台设备的令牌，用返回的 URL 生成二维码，并提供「复制配对链接」。二维码生成失败时会调用 `dshctl token revoke ID` 撤销刚签发的令牌，避免留下没有界面的凭据。

对外开放尚未生效时，面板不会生成二维码：如果已保存 `0.0.0.0` 但服务仍在旧地址监听，提示「重启 DSH 使对外开放生效后，即可添加设备」；如果根本没有开启，提示去设置开启并重启。服务停止或地址不再有效时，配对状态会回到选择地址或隐藏。

### D6. 远程连接：根地址校验、私有存储、令牌与展示地址分离

`remote_connections::parse` 是唯一入口，规则如下：

- 长度不超过 8192 字节；拒绝反斜杠、控制字符、空白与非法百分号编码。
- scheme 必须是 `http`/`https`；authority 非空且不含 `@`；路径只能是空或 `/`；拒绝 fragment。
- 端口不得为 0；域名不得含 `*`；IP 不得是未指定、组播或广播地址。
- query 只能为空，或恰好一个非空 `token` 参数；不允许第二个参数、空令牌或带控制字符的令牌。

解析后得到两个值：`address`（去掉 token 的展示地址）与 `access_url`（带 token 的实际链接）。列表与状态栏只显示 `address`，令牌不出现在界面。再次添加同一网关的新配对链接会更新该条目的 `access_url`，并生成新的连接 ID；同一链接或仅地址的重复添加不改变任何内容。

存储位于配置目录的 `remote-connections/`：目录 0700、文件 0600，打开时使用 `O_NOFOLLOW`，拒绝符号链接与权限不符；写入使用临时文件 + `persist`，并对文件与目录 `sync_all`；`connections.lock` 串行化并发写入；整体上限 8 MiB。读取时重新校验每个条目的链接、ID 与地址唯一性，任何一条损坏都会返回错误而不是静默丢弃。

### D7. 语言、主题与登录项

语言偏好是 `System`、`Chinese`、`English` 三值，持久化到 `language.json`；`System` 在 macOS 读 `NSLocale.preferredLanguages`，在 Linux 读 `LC_ALL`/`LC_MESSAGES`/`LANGUAGE`/`LANG`，无法识别时回退英文。切换语言会重建 macOS 原生菜单、状态栏文案与工作区窗口标题；DSH Web 内部语言仍由 DSH Web 自己管理。

主题色是 5 个枚举值（锤子蓝、锤子红、暖棕、暮紫、松绿），选择写入 `accent.json`，启动时读取；浅色/深色调色板按窗口外观选择，强调色参与主按钮、选中行、分段控件、勾选与链接。Smartisan token 集中在 `smartisan.rs`：行高 44、按钮 36、文字按钮 30、卡片圆角 10、按钮圆角 8；布尔状态统一用 48×28 开关。

登录时启动只在 macOS 13+、且以已安装 `.app` 运行时可用：通过运行时查找 `SMAppService` 的 `mainAppService`，状态映射为 Enabled/Disabled/RequiresApproval/Unavailable；系统要求批准时显示「打开系统设置」入口；不可用时显示说明，不把开关画成已启用。开发态 `cargo run` 没有可注册的 bundle，因此该开关会显示不可用。

### D8. 自更新：只检查、只打开下载页

桌面端版本取自 `CARGO_PKG_VERSION`，检查委托 `dshctl self check --json`。解析器只接受文档化的 JSON 契约；`available` 为真时还要求 `latest` 可解析、`release_url` 是非空 HTTPS 地址且不含凭据。`Report::outcome` 只有在 `available` 为真且远端版本严格高于当前版本时才返回「有新版本」，因此过期或自相矛盾的响应不会诱导降级。

检查失败分为三类来源：`Command`（无法启动或 `dshctl` 非零退出）、`Reported`（CLI 返回 `{"error":"…"}`）、`Output`（响应不符合契约）。界面统一显示「检查更新失败，请重试。」并附带具体原因；不安全或非 HTTPS 的下载页按 `Output` 失败处理，不提供下载按钮。

节流：进入设置页时按 30 分钟窗口自动检查，手动按钮始终立即检查；成功检查的时间与结果保存在进程级 `AppUpdate` 全局中，关闭再打开设置页不会重复启动子进程。发现新版本只显示版本号与「打开下载页」，通过 `/usr/bin/open`（Linux 为 `xdg-open`）交给系统浏览器；桌面端不下载、不解包、不替换 `.app`。

DSH 本身的更新列表是另一条链路：启动时读取上次 `dsh versions` 缓存，之后每 30 分钟检查；更新页按 5 个渠道分页展示，每页 6 个版本，安装只在服务停止时可用。

### D9. 安全边界以「拒绝」为默认

- 工作区：只加载精确同源 HTTP(S)，拒绝 userInfo、fragment、超长地址、跨源与 `blob:` 导航，拒绝所有新窗口请求。
- TLS：不注册证书例外，不提供忽略开关；证书失败由 WebView 中止。
- 地址：外部访问地址与远程连接都要求根地址；远程连接额外限制令牌参数与保留 IP。
- 存储：连接目录 0700、文件 0600、拒绝符号链接；令牌以明文存放在该文件中，依赖文件权限而不是加密。
- 自更新：下载页只接受无凭据的 HTTPS 地址，打开前再次校验。
- 配对：二维码与复制链接都包含令牌，界面不把令牌写入连接列表；令牌撤销仍由 `dshctl token revoke` 完成。

### D10. 构建与分发沿用现有打包脚本

macOS 用 `desktop/package-macos.sh`：默认同时构建 arm64 与 x86_64 并用 `lipo` 合成 universal 二进制，校验两个架构，读取最低 macOS 版本，生成带 `CFBundleIdentifier`、`NSLocalNetworkUsageDescription` 与 ATS 配置的 `.app`，再用临时签名或 `DSH_CODE_SIGN_IDENTITY` 签名，输出 DMG 与 SHA-256。安装包把 `dshctl` 放在与 `dsh-desktop` 相同的 `Contents/MacOS` 目录，因此 D1 的同目录查找生效。Linux 由 `.github/workflows/desktop-linux.yml` 在两种架构上原生构建 tar.gz；本记录不重复其验收。

## Risks / Trade-offs

- [补录与代码漂移] 规格是对当前实现的逆向记录，后续重构可能只改代码不改规格。→ 以 `cargo test`、输入守卫行为测试和代码审查为证据；规格变更必须同步任务与测试。
- [令牌明文落盘] 远程连接把带令牌的 `access_url` 存在 0600 JSON 中，磁盘被同用户读取、备份或同步工具带走时令牌会泄露。→ 依赖目录 0700 + 文件 0600 + 拒绝符号链接；不在界面显示令牌；需要更强保护时应改成钥匙串/加密存储，而不是放宽权限。
- [精确同源会拦住正常外链] 工作区内点击外部文档链接不会打开浏览器，用户会感觉「点了没反应」。→ 这是当前安全取舍；若需要外链，应显式增加受控的「在浏览器打开」入口，而不是放宽导航。
- [关闭窗口的 Dock 时序] GPUI 与 AppKit 的窗口移除顺序不同，策略切换需要延后执行；如果未来 GPUI 改变事件顺序，可能出现 Dock 图标残留或提前消失。→ 现有实现用 `cx.defer` + 空窗口二次检查兜底，仍需在 macOS 真机回归。
- [登录项只在已安装应用可用] `cargo run` 与未签名构建无法可靠注册登录项；`RequiresApproval` 需要用户去系统设置确认。→ 界面区分不可用与待批准，不伪造状态；真机安装包路径未在本记录复测。
- [自更新不自动安装] 用户仍需手动下载并拖入「应用程序」；这是为了避免运行时替换 `.app` 破坏签名与权限。→ 明确写在关于区块与 README，不提供「立即安装」假入口。
- [Linux 托盘依赖桌面环境] GNOME 需要 AppIndicator 扩展，独立 GTK 托盘进程与 GPUI 窗口通过命令行参数协作；本记录未做 Linux 运行时实测。→ 在 README 记录依赖，规格只承诺共享的菜单语义。
- [输入法组合期间可能残留方块] 守卫在 `isComposing` 时放行，组合结束后不保证还有可取消事件。→ 已记录为输入守卫的已知风险；不在本能力中扩大承诺。
- [二维码生成失败会留下令牌] 实现已撤销刚签发的令牌，但撤销本身失败时仍可能残留。→ 令牌列表可用 `dshctl token list` 审计并手动撤销。

## Migration Plan

本变更是纯文档补录，无代码、配置或数据迁移。已交付的配置目录保持不变：macOS 继续使用 `~/Library/Application Support/DSH Desktop`（应用改名后仍沿用旧目录），Linux 使用 `$XDG_CONFIG_HOME/dsh-desktop` 或 `~/.config/dsh-desktop`；`language.json`、`accent.json` 与 `remote-connections/` 的格式不变。

如果规格与代码不一致，以当前代码与测试为事实来源，并在下一次变更中修正规格；不在本变更中顺手改代码。完成校验后可执行 `openspec archive add-desktop-client` 把 `desktop-shell` 同步到 `openspec/specs/`；归档不在本任务范围内。

## Open Questions

- Linux 状态栏是否要从独立 GTK 进程改为 GPUI 原生托盘，以去掉 `--window` / `--open-workspace` 的子进程协议？
- 桌面端是否需要提供受控的「在系统浏览器打开外链」入口，以缓解精确同源带来的可用性问题？
- 是否要把远程连接令牌从 0600 明文 JSON 迁移到系统钥匙串或加密存储？
- 是否需要在原生层（Wry/tao 或 AppKit）修复函数键码输入路径，而不是继续依赖事件层守卫？
- 自更新是否要扩展为应用内下载与安装？这需要签名、公证、原子替换与失败回滚设计，超出当前范围。
