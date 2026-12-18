# Design

## Context

桌面端用 Wry 承载 DSH Web。问题不在 DSH 页面，而在宿主把函数键码当文本插入：按 Delete 时 AppKit 递上 `U+F728`，WKWebView 走文本插入路径，contenteditable 收到一个不可见控制码位。

产品约束：**只能兼容 DSH，不能修改 DSH 的内容**。因此注入脚本不得改写页面 DOM、不得修改输入框状态、不得补发事件。

## Goals / Non-Goals

**Goals**

- 函数键码与控制字符不再进入工作区编辑器。
- 正常按键（Delete、Backspace、方向键、Tab、换行）与中文输入不受影响。
- 守卫自身不改变页面状态，DSH 升级后行为可预期。
- 范围可维护：单一来源，且行为有自动化回归。

**Non-Goals**

- 不在 Wry/tao 或 AppKit 层修复输入路径（需要 fork 依赖）。
- 不在 DSH 前端增加过滤逻辑。
- 不清理已经出现在草稿中的方块字符。

## Decisions

### D1. 在事件层拦截，而不是改写页面

三个可选层次：改 DSH 前端（违反约束）、改 Wry/tao（升级成本高）、注入脚本取消事件。选择第三种：脚本在 `with_initialization_script` 阶段注入，先于页面脚本注册捕获监听，命中非法字符时 `preventDefault` 并阻止后续处理器。

### D2. 范围以 AppKit `NSFunctionKey` 为准

按本机 SDK 枚举，`U+F700–U+F747` 连续覆盖 72 个函数键常量，包含方向键、Delete `U+F728`、Home/End、PageUp/PageDown、F1–F35、Insert、Help 等；更大的 `F700–F8FF` 是保留区，不扩大。控制字符补 `U+0000–U+001F`（保留 09/0A/0D）、`U+007F–U+009F`。

### D3. 只取消，不修补

早期实现会在插入后清理 DOM 与 `value`。实测与复核发现三条问题：直接写 `value` 会绕过 React 的 value tracker，状态留坏字符并在重渲染后恢复；改写文本节点会移动光标、破坏撤销栈；粘贴清理结果为空时会删掉选区。因此改为「取消这一次输入」，代价是混合内容整段取消、草稿中的既有方块不自动消失。

### D4. 范围单一来源

范围常量写在 Rust，生成正则字符类后替换 `input_guard.js` 中的占位符；Rust 单测解析脚本中的字符类与常量逐字比对，避免两处漂移。

### D5. 双层测试

- Rust 单测：范围边界、脚本与常量一致、脚本不得出现 `document.` / `execCommand` / `dispatchEvent` 等页面写入写法。
- `desktop/tests/input_guard.test.mjs`：在 `vm` 中执行生成后的真实脚本，断言四个捕获监听器与拦截/放行矩阵，包括连续坏字符、混合内容、`dataTransfer`、composition、不可取消事件。
- 变异测试确认：注入 `/g`、让拦截函数直接返回、删除监听器，三种篡改都会被行为测试发现。

## Risks / Trade-offs

- 输入法组合期间放行，组合结束后不保证还有一次可取消事件，该路径可能残留方块。
- 一次插入里同时含正常文本与坏字符时整段取消，会丢失这次输入中的正常部分。
- 脚本只注入主框架；插件 iframe 内的编辑器不覆盖。页面自身 `execCommand`、剪贴板 API 读取后自行写入也无法拦截。
- 尚未在真实 WKWebView + DSH 中验收原故障按键、输入法与撤销重做；Chromium 可信事件只能证明方案可行。

## Migration Plan

无数据迁移。守卫随客户端注入，DSH 页面无需改动；升级客户端即生效。

## Open Questions

- 是否需要在原生层（Wry/tao）根治，以免继续依赖事件层兜底。
- 是否为插件 iframe 启用子框架注入（`with_initialization_script_for_main_only(..., false)`）。
