# Tasks

## 1. 范围与注入

- [x] 1.1 用 AppKit `NSFunctionKey` 枚举确定范围 `U+F700–U+F747`，补 C0/C1 与 `U+007F`。验证：`blocks_every_macos_function_key_and_control_character` 遍历全段与边界码位
- [x] 1.2 范围常量放在 Rust，生成正则类并注入 `input_guard.js`。验证：`guard_script_covers_the_same_ranges` 解析脚本字符类并与常量逐字比对
- [x] 1.3 保持 `with_initialization_script` 注入方式与 `LazyLock` 初始化。验证：`cargo build --release` 通过，应用包内包含守卫脚本

## 2. 事件层守卫

- [x] 2.1 重写守卫为纯事件过滤：`keydown` / `keypress` / `beforeinput` / `paste` 命中时取消，不读写页面。验证：`guard_script_never_touches_page_state` 检查禁止 API
- [x] 2.2 `beforeinput` 增加 `dataTransfer` 纯文本检查。验证：行为测试覆盖 `insertFromDrop` 场景
- [x] 2.3 处理 composition 与不可取消事件：组合期间放行，`cancelable` 为假时不阻断。验证：行为测试断言对应分支

## 3. 测试与 CI

- [x] 3.1 新增 `desktop/tests/input_guard.test.mjs`，在 `vm` 中执行真实脚本。验证：`node desktop/tests/input_guard.test.mjs` 通过，覆盖四个监听器、连续坏字符、混合内容、粘贴、边界码位
- [x] 3.2 变异测试：注入 `/g`、让拦截函数直接返回、删除监听器。验证：三种篡改均被测试发现
- [x] 3.3 CI 的 `rust.yml` 增加行为测试步骤。验证：工作流包含 `node desktop/tests/input_guard.test.mjs`

## 4. 验收与文档

- [x] 4.1 无头 Chromium 用可信输入事件验证拦截与正常输入。验证：`U+F728` 与 `U+007F` 插不进去，中文与 emoji 正常
- [x] 4.2 真实按键事件验证编辑行为不变。验证：Backspace 删除一个字符、方向键只移动光标、Forward Delete 删除光标后字符
- [x] 4.3 真实 WKWebView + DSH 手动验收。验证：用户按 Delete、`Fn`+Delete、Home/End、翻页、F1–F12 与中文输入，均无方块且编辑正常
- [x] 4.4 更新 `design/smartisan/desktop-gpui.md`。验证：文档列出范围、约束、通道边界与未覆盖项
