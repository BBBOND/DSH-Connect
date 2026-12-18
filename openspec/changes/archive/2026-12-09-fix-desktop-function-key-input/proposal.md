# Proposal

## Why

macOS 的输入路径在个别情况下会把 AppKit 函数键码当成可打印文本送进 WKWebView，编辑器把它渲染成方块字符。此前的守卫只覆盖方向键 `U+F700–U+F703`，用户按 Delete（`U+F728`）仍会出现方块；同一区段还有 Home/End、PageUp/PageDown、F1–F35、Insert 等键存在同样风险。

## What Changes

- 守卫范围从方向键扩展到 AppKit `NSFunctionKey` 的完整码位段 `U+F700–U+F747`，并补上 C0/C1 控制字符与 `U+007F`（保留 Tab、LF、CR）。
- 守卫收敛为纯事件层过滤：只取消含非法字符的 `keydown` / `keypress` / `beforeinput` / `paste`，不读写页面 DOM、不修改 `value`、不补发合成事件，满足「只兼容 DSH、不修改 DSH 内容」的约束。
- `beforeinput` 增加 `dataTransfer` 纯文本检查，覆盖拖放等 `data` 为空的插入。
- 范围常量保留在 Rust，由它注入 JS；新增在 `vm` 中执行真实脚本的行为测试，并接入 CI。

## Capabilities

### New Capabilities

- `desktop-workspace-input`: 桌面工作区对 macOS 函数键码与控制字符的输入兼容边界，以及不修改页面内容的约束。

### Modified Capabilities

（无 —— 桌面工作区此前没有已归档能力。）

## Impact

- `desktop/src/workspace.rs`、新增 `desktop/src/input_guard.js`、新增 `desktop/tests/input_guard.test.mjs`。
- `.github/workflows/rust.yml` 增加行为测试步骤；`design/smartisan/desktop-gpui.md` 更新守卫说明。
- 只影响 macOS 工作区 WebView 的键盘与粘贴入口；Linux 行为不变（守卫在该平台不命中），CLI 不受影响。
