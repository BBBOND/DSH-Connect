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

- macOS 的 WKWebView 输入路径在个别情况下会把方向键的函数键码（U+001C–U+001F、U+F700–U+F703）当成可打印文本插进 contenteditable。
- 工作区初始化脚本会拦截 `keydown` / `beforeinput` / `paste` 中的这些字符，并在 `input` 后清理 contenteditable 文本；正常方向键 `ArrowLeft` 等不受影响。
