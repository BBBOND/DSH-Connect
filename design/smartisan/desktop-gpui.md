# 桌面端（GPUI）落地说明

桌面端是 Rust + GPUI（macOS WKWebView / Linux WebKitGTK）。与移动端共用同一套颜色和形状，
但按鼠标与桌面窗口的密度调整尺寸。

## 与移动端的差异

| 项 | 移动端 | 桌面端 |
| --- | --- | --- |
| 标题栏 | 48dp 居中 AppBar | 保留系统标题栏；页面标题左对齐 20px |
| 列表行 | 60dp | 44px |
| 主/次按钮 | 60dp | 36px |
| 文字按钮 | 44dp 触控区 | 30px |
| 卡片圆角 | 10dp | 10px |
| 卡片内边距 | 12dp | 16px |
| 页面切换 | 水平推入 300ms | 直接切换（桌面习惯） |

## 交互

- hover：背景加深约 3%，只做颜色，不做位移/阴影。
- press：瞬时换色（`#4772E6` 或灰底），无 ripple、无淡入淡出。
- 键盘：保留可见 focus 边框（规范没有，但桌面无障碍需要）。
- 选中导航：整行强调色 + 白字；分段控件与语言选项选中同样用强调色实心 + 白字，不再用灰色凸起。
- 分段控件里选中项与未选中项必须同高（36），未选中用透明底，避免基线错位。
- 所有布尔状态（登录时启动、对外开放等）使用 Switch（48×28），不再用一对“开启/关闭”按钮；一对按钮会被读成两个都执行的动作。
- 窗口：不自绘无边框标题栏，macOS 红绿灯与 Linux 窗口装饰保持可用。

## 主题色

- 设置页提供与 Android 一致的 5 个预制色：锤子蓝、锤子红、暖棕、暮紫、松绿。
- 选择写入 `~/Library/Application Support/DSH Desktop/accent.json`，重启保留。
- 强调色参与主按钮、侧栏选中、分段控件选中、勾选与链接；灰阶和明暗不变。
- 与 Android 的差异：桌面端暂未提供「系统取色」。

## 标题栏

- 主窗口保持透明标题栏：没有系统标题文字和灰条，红绿灯悬浮在侧栏上方，内容延伸到窗口顶部；侧栏顶部留 36px。
- 工作区窗口使用原生标题栏：标题显示为 `DSH Connect 工作区`，拖动、缩放、红绿灯行为完全交给 AppKit。
- 工作区刷新放在 **视图 → 刷新页面**（⌘R）：GPUI/Wry 的窗口上 `NSTitlebarAccessoryViewController` 不显示，直接向 theme frame 加按钮又会破坏标题栏布局，因此用原生菜单动作最稳定。
- 不再使用自绘拖动层或顶部安全区。

## 代码

- `desktop/src/smartisan.rs`：`Palette`（浅/深两套）、`ROW_HEIGHT`、`BUTTON_HEIGHT`、
  `TEXT_BUTTON_HEIGHT`、`CARD_RADIUS`、`BUTTON_RADIUS`。
- `desktop/src/dashboard.rs`：`button` / `panel` / `heading` / 侧栏统一从这里取 token，
  页面内不再写死色值与字号。

## 尚未覆盖

- 主题色选择（移动端有 5 色 + 系统取色）尚未接到桌面端设置。
- 下载/保存类 Toast 不在桌面端范围。

## 输入框守卫

- macOS 的 WKWebView 输入路径在个别情况下会把函数键码当成可打印文本插进编辑器，表现为方块。范围覆盖 AppKit 定义的 `NSFunctionKey` 码位 U+F700–U+F747（方向键、Delete U+F728、Home/End、PageUp/PageDown、F1–F35、Insert、Help 等），以及 C0/C1 控制字符和 DEL U+007F。
- 守卫只做事件层过滤：`desktop/src/input_guard.js` 在 `keydown` / `keypress` / `beforeinput` / `paste` 中取消这些字符，**脚本自身不读写页面内容、编辑器状态或选区，也不补发合成事件**。命中时会取消本次操作并阻止后续页面处理器；编辑器是否仍与 DSH 状态一致需要在真实环境验证。
- `beforeinput` 同时检查 `dataTransfer` 中的纯文本（拖放等没有 `data` 的插入）。自动填充、页面自身 `execCommand`、剪贴板 API 读取后自行写入，以及 iframe 内的输入不在覆盖范围。
- 正常按键名（`ArrowLeft`、`Delete`、`Backspace`）与 Tab、LF、CR 不受影响；已在无头浏览器用真实按键事件验证删除与光标移动仍然正常。
- 验证：`desktop/tests/input_guard.test.mjs` 在 `vm` 中执行生成后的真实脚本，断言四个捕获监听器、连续坏字符、混合内容、`dataTransfer`、composition、不可取消事件、正常按键名与范围边界；`desktop/src/workspace.rs` 的单测绑定范围常量并禁止常见页面写入写法（黑名单只能覆盖常见写法）；`rust.yml` 的 CI 会运行这个行为测试。
- 取舍：不做“事后清理”。已经出现在草稿里的方块不会被自动删除——那需要改写 DSH 的 DOM 与编辑器状态；单次插入里混有正常文本时整段取消；composition 期间不拦截，避免破坏输入法，该路径可能残留方块；脚本只注入主框架，插件 iframe 不覆盖。
- 尚未在真实 WKWebView + DSH 中实测：原故障按键、中文输入法、页面自定义粘贴与撤销/重做。
