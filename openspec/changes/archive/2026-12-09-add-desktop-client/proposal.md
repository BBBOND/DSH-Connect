# Proposal

## Why

DSH Connect 桌面端（Rust + GPUI，macOS 用 WKWebView、Linux 用 WebKitGTK）已经交付：用户可以启停本机 DSH 服务、切换监听地址、打开内嵌工作区、配对手机、保存远程连接、调整语言与主题色，并检查桌面端自身更新。仓库此前只有 CLI、移动端和桌面输入守卫的规格，`desktop/` 的完整壳层行为没有对应的 OpenSpec 能力记录；后续改动无法判断哪些行为是契约、哪些只是当前实现。

本变更补录已交付的桌面端能力，建立 `desktop-shell` 能力的初始规格。它不改变运行行为，也不重复定义 DSH Web、CLI 或移动端的既有契约。

## What Changes

- 补录本机 DSH 服务管理：通过 `dshctl` 启停服务、查看运行状态/网关监听/DSH Web 上游/DSH 版本、切换 `127.0.0.1` 与 `0.0.0.0` 监听、运行中切换后的重启提示、编辑外部访问地址。
- 补录版本管理：按 Stable、RC、Beta、Alpha、Other 渠道浏览 DSH 版本，查看已安装版本，停止服务后安装目标版本，可用旧版本回退。
- 补录状态栏/托盘与窗口语义：打开管理页、打开工作区、远程连接子菜单与退出；关闭最后一个窗口后保留状态栏并隐藏 Dock 图标；关闭窗口不停止 DSH，退出桌面端也不停止由 CLI 启动的服务。
- 补录工作区：独立 WebView 窗口、精确同源导航、拒绝新窗口、视图菜单 ⌘R 刷新、输入守卫只取消事件且不修改页面内容。
- 补录设备配对：列出可被其他设备访问的局域网地址、签发单设备配对令牌、二维码、复制配对链接，以及必须先开启对外开放并重启 DSH 的前置条件。
- 补录远程连接：添加、更新与删除保存的连接；只接受 HTTP(S) 根地址，拒绝 userInfo、路径、fragment、通配符与保留地址；连接只显示网关地址，令牌保存在私有配置文件中。
- 补录设置与外观：界面语言（跟随系统/简体中文/English）、5 种主题色及持久化、登录时启动、Smartisan 视觉与原生标题栏。
- 补录自更新边界：检查桌面端版本并在系统浏览器打开下载页，不自动下载或替换应用；失败按命令、远端错误与响应解析分类展示。
- 补录安全边界：工作区只在精确同源内加载、TLS 失败不忽略、远程连接地址校验、连接存储权限与符号链接防护。

## Capabilities

### New Capabilities

- `desktop-shell`: 桌面端壳层的本机服务管理、托盘与窗口生命周期、工作区承载、设备配对、远程连接、设置与外观、自更新入口与安全边界。

### Modified Capabilities

（无 —— `openspec/specs/` 尚无已归档能力。）

## Impact

- 无运行代码变更：本变更只新增 `openspec/changes/add-desktop-client/` 下的 `proposal.md`、`design.md`、`specs/desktop-shell/spec.md` 与 `tasks.md`。
- 规格依据并覆盖 `desktop/src/main.rs`、`dashboard.rs`、`workspace.rs`、`pairing.rs`、`remote_connections.rs`、`gateway_address.rs`、`tray.rs`、`appearance.rs`、`smartisan.rs`、`locale.rs`、`login_startup.rs`、`updates.rs`、`self_update.rs`、`input_guard.js`，以及 `desktop/tests/input_guard.test.mjs`、`desktop/README.md`、`desktop/package-macos.sh` 与 `design/smartisan/desktop-gpui.md`。
- 不涉及 Android、iOS、CLI 与 DSH Web 的行为变更；桌面端仍以 `dshctl` 作为唯一服务控制面。
- 风险：补录内容若与后续代码漂移会误导实现。当前以 `desktop/` 代码、Rust 单测与输入守卫行为测试为准；未在真机复测的平台路径已在任务证据中标注。