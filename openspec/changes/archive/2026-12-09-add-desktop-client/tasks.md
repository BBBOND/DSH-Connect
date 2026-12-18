# Tasks

## 1. 服务管理、监听与外部地址

- [x] 1.1 通过 `dshctl` 启停本机服务并刷新状态。验证：`desktop/src/main.rs` 的 `execute(Work::Start|Stop)` 调用 `dshctl start`/`stop`，`snapshot()` 聚合 `status --json`、`dsh version`、`gateway address`、`gateway listen`；在临时状态目录实测 `dshctl status --json` 返回 `null`（停止态），`dshctl gateway listen` 返回 `127.0.0.1:8048`
- [x] 1.2 监听地址在 `127.0.0.1` / `0.0.0.0` 间切换，运行中显示重启提示。验证：`Work::SetExposure` 调用 `dshctl gateway listen all|local`；临时状态目录实测 `gateway listen all` → `"0.0.0.0:8048"`、`gateway listen` → 同值、`gateway listen local` → `"127.0.0.1:8048"`；`external_access_settings` 用 `saved_listener != service.listen` 计算 `pending`，重启按钮调用 `Work::RestartGateway`（先 stop 再 start），无自动重启路径
- [x] 1.3 外部访问地址显示、编辑与清除。验证：`gateway_address::tests::only_accepts_root_urls_without_login_credentials` 覆盖空值、补 `/`、拒绝 `token` 查询、路径、userInfo 与 `file://`；`Work::SetAddress` 调用 `dshctl gateway address URL` / `--clear`；临时状态目录实测设置 `https://dsh.example.com:8443/` 后读回同值，`--clear` 后返回 `null`
- [x] 1.4 DSH 版本渠道、安装与回退。验证：`updates::tests::registry_versions_sort_numerically_and_stay_in_their_channel` 覆盖数值排序与五个渠道；`updates_page` 每页 6 个、`can_install = busy.is_none() && service.is_none()`、安装需二次确认并调用 `Work::Install` → `dshctl dsh install VERSION`；安装流程未实际更换本机 DSH 版本，只做代码与命令行契约核对

## 2. 托盘、窗口与退出

- [x] 2.1 状态栏/托盘菜单：打开管理页、打开工作区、远程连接、退出。验证：`tray::Tray::new` 构建四个菜单项，`Tray::next` 分发 `Open`/`OpenWorkspace`/`OpenConnection`/`Quit`；`main.rs::macos_tray` 连接这些动作；远程连接保存/删除后通过 `update_macos_tray_connections` 与 `set_connections` 同步子菜单
- [x] 2.2 macOS 关闭最后窗口后保留状态栏并隐藏 Dock，重新打开恢复。验证：代码审查 `on_window_closed` 在窗口为空时经 `cx.defer` 调用 `set_macos_dock_visible(false)`，`window()` 与状态栏打开路径调用 `set_macos_dock_visible(true)`；`desktop/README.md` 描述同一行为；未在本轮重新执行关闭/重开窗口的真机手测
- [x] 2.3 从状态栏打开工作区时先启动服务，已有窗口聚焦复用。验证：`main.rs::open_workspace_from_tray` 调用 `start_workspace()`（`dshctl start` 后 `token desktop`）；`Application::on_reopen` 与 `window()` 聚焦已有管理窗口；`workspace::mac::focus` 按 `WorkspaceKey` 聚焦已有工作区
- [x] 2.4 关闭窗口与退出语义。验证：`CloseWindow` 绑定 `cmd-w`/`ctrl-w`，只 `remove_window`；`QuitDesktop` 绑定 `cmd-q` 并调用 `cx.quit()`；退出路径不调用 `dshctl stop`；`desktop/README.md` 说明关闭窗口后可由状态栏重开、退出桌面端后 CLI 启动的服务仍运行

## 3. 工作区

- [x] 3.1 启动地址校验与精确同源导航。验证：`workspace::tests::keeps_authenticated_navigation_on_the_gateway` 断言同源/不同端口/userInfo/跨 scheme/`blob:` 与 `file://` 的处理；`launch_url` 限制 8192 字节、HTTP(S)、host、无 userInfo/fragment；`builder` 的导航处理器只放行 `same_origin`
- [x] 3.2 工作区窗口复用按 origin + 连接 ID。验证：`workspace::tests::remote_workspace_reuses_only_the_same_saved_connection_and_origin` 覆盖同一连接复用、不同连接、不同 origin 与 Linux GApplication ID；标题包含远程 origin
- [x] 3.3 拒绝新窗口、⌘R 刷新、非持久数据存储。验证：代码审查 `WebViewBuilder::with_new_window_req_handler(|_, _| NewWindowResponse::Deny)`、`with_incognito(true)`；`RefreshWorkspace` 绑定 `cmd-r` 并调用 `webview.reload()`；macOS 原生菜单「视图 → 刷新页面」指向同一动作；该刷新路径未做自动化 UI 测试
- [x] 3.4 输入守卫只取消事件、不修改页面。验证：`node desktop/tests/input_guard.test.mjs` 输出 `input guard OK: 4 listeners, 5 ranges`（覆盖四个捕获监听器、连续坏字符、混合内容、`dataTransfer`、composition、不可取消事件与边界码位）；`workspace::tests::guard_script_never_touches_page_state` 禁止 `document.`、`execCommand`、`dispatchEvent`、`innerHTML`、`textContent`、`.value`、`getSelection` 等调用；`guard_script_covers_the_same_ranges` 校验脚本与 Rust 常量一致

## 4. 设备配对

- [x] 4.1 可配对地址过滤。验证：`pairing::tests::excludes_loopback_and_invalid_network_addresses` 覆盖 loopback、`localhost`、`*.localhost`、IPv6 loopback、通配符域名、`0.0.0.0`、非 HTTP(S) 与带 token 的地址；`network_addresses` 只从 `service.urls` 过滤后取地址
- [x] 4.2 对外开放前置条件。验证：`pairing::tests::phone_pairing_requires_an_actual_ipv4_wildcard_listener` 断言只有 `0.0.0.0:port`（端口非 0）支持配对，`[::]` 与 loopback 不支持；`pairing_panel` 在监听未生效或未开启时显示开启/重启提示且不生成二维码
- [x] 4.3 单设备令牌、二维码、复制与失败撤销。验证：代码审查 `Work::PairPhone` 调用 `dshctl token create "Device pairing" --url ADDRESS --json`，用返回 URL 生成二维码；二维码生成失败时调用 `dshctl token revoke ID`；`copy-pairing-link` 写入 `code.link`；该路径未做自动化测试
- [x] 4.4 多地址选择与状态重置。验证：代码审查 `PreparePairing` 在只有一个可配对地址时自动调用 `PairPhone`，多地址进入选择列表；`Home::run` 在服务停止或当前地址不再被支持时把配对状态重置为隐藏/重新选择；未做自动化 UI 测试

## 5. 远程连接

- [x] 5.1 连接地址解析与校验。验证：`remote_connections::tests::link_validation_keeps_tokens_out_of_the_display_address` 覆盖大小写/默认端口规范化、仅显示 `address`、拒绝路径、`..`、userInfo、fragment、重复/额外 query、非法百分号编码、空 token、空白/控制字符、通配符、`0.0.0.0`、`[::]`、组播、广播、0 端口、无 scheme、`file://`；`gateway_address::tests::only_accepts_root_urls_without_login_credentials` 覆盖外部地址的根地址规则
- [x] 5.2 添加、更新与删除。验证：`remote_connections::tests::saves_updates_and_removes_by_origin_without_reusing_a_stale_workspace` 断言重复添加同链接不变、仅地址不覆盖令牌、同网关新令牌生成新 ID、按 ID 删除与删空后 `load` 为空
- [x] 5.3 私有存储与并发。验证：`requires_private_permissions_and_rejects_symlinks` 断言目录 0700、文件 0600，权限改为 0640 后读取失败，文件/目录符号链接被拒绝；`concurrent_writes_preserve_both_origins` 断言两个并发写入都保留；写入路径使用临时文件 + `persist`、`sync_all` 与 `connections.lock`
- [x] 5.4 连接列表与状态栏同步。验证：代码审查 `connections_page` 只渲染 `connection.address()`，打开调用 `workspace::open_remote(access_url, id)`，移除需要 `confirm`；`set_connections`/`update_macos_tray_connections` 在保存和删除后更新状态栏；连接列表不渲染令牌

## 6. 语言、主题、登录项与视觉

- [x] 6.1 界面语言。验证：`locale::tests::matches_language_tags_and_uses_system_by_default` 断言默认 `System`、`zh_CN.UTF-8`/`zh-Hans-CN` → 中文、`EN-US` → 英文、`ja-JP` → 无匹配；`Preference::save` 原子写入 `language.json`；`select_language` 触发 `set_macos_menus`、`MenuLanguage` 与 `workspace::set_language`
- [x] 6.2 5 种主题色与持久化。验证：`appearance::Accent::ALL` 定义蓝/红/棕/紫/绿五色，`save` 写入 `accent.json`、`load` 缺省为 Blue；`smartisan::tests::text_remains_readable_on_both_surfaces`、`primary_button_text_has_enough_contrast`、`page_backgrounds_match_the_expected_mode` 验证浅/深色调色板；未对主题色重启保留做真机手测
- [x] 6.3 macOS 登录时启动。验证：代码审查 `login_startup` 运行时查找 `SMAppService`、读取/切换登录项状态并在 `RequiresApproval` 时打开系统设置；`package-macos.sh` 生成带 `CFBundleIdentifier` 的 `.app`；未在已安装 `.app` 上复测开关，开发态 `cargo run` 按设计显示不可用
- [x] 6.4 Smartisan 视觉与原生标题栏。验证：`main.rs::window` 使用透明标题栏、红绿灯位置 `(12,12)`，工作区 `Workspace` 使用默认原生标题栏；`smartisan.rs` 定义行 44/按钮 36/文字按钮 30/卡片圆角 10/按钮圆角 8，`switch` 为 48×28；`design/smartisan/desktop-gpui.md` 记录同一组 token

## 7. 自更新

- [x] 7.1 响应解析、严格版本比较与安全下载页。验证：`self_update::tests::parses_a_new_release_and_reports_the_download_page`、`parses_the_up_to_date_response`、`release_versions_must_be_strictly_newer`、`only_plain_https_release_pages_are_opened`、`maps_error_payloads_and_broken_output_to_failures` 覆盖契约解析、`v` 前缀、预发布、相等版本、非 HTTPS/带凭据/非法 URL 与缺字段
- [x] 7.2 自动检查节流与结果缓存。验证：`self_update::tests::automatic_checks_are_throttled` 覆盖首次到期、30 分钟内不重复、超过 30 分钟再次到期与检查中不重入；`completed_checks_cache_the_result_and_its_time` 断言成功时间保留、失败不清空上次成功时间、已是最新状态
- [x] 7.3 「关于」入口、失败文案与打开下载页。验证：代码审查 `about_update_settings` 显示当前版本、手动检查、新版本、已是最新与失败三态；`Status::Failed` 显示通用失败文案加 `detail`，`CheckError` 区分 `Command`/`Reported`/`Output`；`open_release_page` 再次校验 HTTPS 并用 `/usr/bin/open` 或 `xdg-open` 打开；未实际打开本机浏览器执行该按钮

## 8. 安全边界

- [x] 8.1 工作区精确同源与地址上限。验证：`keeps_authenticated_navigation_on_the_gateway` 覆盖同源放行、不同端口、userInfo、跨 scheme、`blob:` 与 `file://` 拒绝；`MAX_LAUNCH_URL_BYTES = 8192` 在 `launch_url` 中生效
- [x] 8.2 TLS 不忽略。验证：代码审查 `workspace::builder` 只设置 incognito、返回/前进手势、导航处理器、新窗口拒绝与初始化脚本，没有证书 challenge 处理器或忽略证书的配置；因此沿用 WKWebView/WebKitGTK 默认拒绝；未用自签名/过期证书做真实工作区失败复测
- [x] 8.3 连接存储权限与符号链接防护。验证：`requires_private_permissions_and_rejects_symlinks` 覆盖 0700/0600、错误权限、文件符号链接与目录符号链接；`open_private` 使用 `O_NOFOLLOW`，`private_directory` 校验所有者与模式
- [x] 8.4 下载页 URL 二次校验。验证：`only_plain_https_release_pages_are_opened` 覆盖 `http://`、`file://`、`javascript:`、`https://github.com@evil.example/` 与非 URL；`open_release_page` 在调用系统浏览器前再次执行 `safe_release_url`

## 9. 验证与范围

- [x] 9.1 桌面端测试与行为测试。验证：`LIBCLANG_PATH="$(dirname "$(xcrun --find clang)")/../lib" cargo test --locked --manifest-path desktop/Cargo.toml` 通过 `26 passed; 0 failed`；`node desktop/tests/input_guard.test.mjs` 输出 `input guard OK: 4 listeners, 5 ranges`；`.github/workflows/rust.yml` 在 macOS 运行 `cargo test` 并在两个平台运行输入守卫测试
- [x] 9.2 OpenSpec 结构校验。验证：`openspec validate add-desktop-client --type change` 通过；本机 `openspec` 1.2.0 不支持 `--change` 选项（`openspec validate --change add-desktop-client` 报 `unknown option '--change'`），因此使用该版本支持的等价命令
- [x] 9.3 变更范围核对。验证：`find openspec/changes/add-desktop-client -type f` 只列出 `.openspec.yaml` 与四份新增产物；`git status --porcelain -- openspec/changes/add-desktop-client` 只显示该目录未跟踪；`git diff --stat` 为空（未改动已跟踪文件）；未执行 `git add`/`commit`/`push`

## Workflow follow-up

- 本变更通过校验后，可执行 `openspec archive add-desktop-client` 把 `desktop-shell` 同步到 `openspec/specs/`；归档不在本任务范围内。
- 后续候选（不在本变更范围）：Windows 后端、应用内自更新、桌面端 TLS 例外策略、Linux 状态栏原生集成、远程连接令牌迁移到系统钥匙串。
