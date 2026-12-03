# 03 — iPhone Duo / 折叠 / 多窗口响应式规范

## 1. 核心设计原则

用户之前展示过 5 种状态：**内屏横屏半折叠、外屏竖屏、外屏横屏、内屏竖屏、内屏横屏**。本版必须覆盖全部，并额外支持分屏/小窗口、系统文字放大、键盘、折叠过程中的实时变化。

- **响应式依据**：当前 Scene 的可用尺寸、safe area、系统预留区域（reserved region）、内容是否可读；**不是设备型号字符串**。
- Duo 的铰链可以成为自然界面分界线；但是**屏幕完全展开时折痕分割区域可能不再处于 active**，布局应由一般双栏策略接管。
- `onHingeChange` 提供姿态/铰链交互信号；**实际布局坐标依据系统 reserved region**，不按角度去推算折痕 x/y。
- 可用区域不足时，优先回到简洁单列或详情页，而不是强迫横跨折痕。

苹果资料：
- https://developer.apple.com/cn/videos/play/tech-talks/111463/
- https://developer.apple.com/cn/videos/play/tech-talks/111464/
- https://developer.apple.com/documentation/uikit/uiview/reservedregion
- https://developer.apple.com/iphone-duo/prepare/

## 2. 布局决策顺序（不得颠倒）

1. 获取当前 Scene 当前窗口的实际 `width / height`（逻辑 pt）、safe area 与可能的键盘占用。
2. 查询当前布局上下文内处于 active 的系统 reserved regions，包括 division（折痕）、camera 等。
3. **若存在会实质分割可用内容的 active division：优先按系统报告的位置计算两侧或上下可用区域**。
4. 验证每个区域是否容得下核心交互（宽至少约 320–340pt，极窄则优雅降级）；若不满足，转为单主区 + 次级 sheet / navigation。
5. 没有有效分割时，以可用尺寸（尤其宽高）决定 `compactList` 或 `splitWorkspace`。
6. 高度不足时移除可选副标题/装饰，优先保留卡片与按钮，不要硬撑双栏。
7. 用户改变字体、横竖屏、多窗口尺寸后，持续更新，但不能在临界宽度反复抖动（建议滞回差 ≥40pt 或短时间稳定确认）。

**参考布局阈值（项目建议，不是 Apple 的官方分辨率）：**

| 条件 | 模式 | 说明 |
|---|---|---|
| `height < 470pt` | `compactLandscape` | 极矮窗口：inline 导航、最少辅助文案、列表滚动 |
| `width < 680pt` | `compactList` | 普通手机/窄窗口，默认卡+紧凑列表 |
| `width >= 820pt && height >= 520pt` | `splitWorkspace` | 允许左右主从双栏 |
| `680 <= width < 820pt` | `adaptiveIntermediate` | 优先单列（限制最大宽度 560pt），避免挤双栏 |
| 有 active 垂直 division 且两侧足够 | `hingeBookSplit` | 左连接列表，右详情；按实际折痕留白 |
| 有 active 水平 division 且上下足够 | `hingeTabletop` | 上详情/摘要，下列表/主操作；按 region 排列 |
| active division 但可用区域太窄 | `hingeFallback` | 单区域任务优先，详情用 Sheet/导航 |

> 分辨率像素不是 pt；尺寸阈值仅作为初始调参。除 active division 外，不能因为设备名包含 Duo 就强制双栏。

> **当前实现注记（历史目标规范保留）**：`ConnectionsHomeLayout` 以可用宽 < 520pt 或可用高 < 480pt 进入 compact；普通 split 最小可用宽 520pt；820pt 是 regular 内容最大宽度，不是双栏门槛。active division 时仍按 reserved region 优先。

## 3. 五种形态逐项说明

### A. Duo 外屏竖屏 / 普通 iPhone 竖屏

**布局：**
- 标准顶部标题「连接」，右上添加/设置，底部系统安全区自然留白。
- 默认连接卡优先（若无则普通列表），卡片最大内容宽度在大屏手机上约 560pt。
- 连接 1 条时：只显示这 1 张卡；可以留自然空白，但不塞假数据/大图。
- 连接 2 条以上：清晰小列表；滚动到底仍能看到最后一条。

**交互：** 点击卡片直接进入 Web；`...` 操作菜单；删除必须确认。

### B. Duo 外屏横屏 / 矮窗口

**布局：**
- 导航标题改 inline，副标题隐藏。
- 默认卡允许进入简洁行形态，必要时不再比普通连接高 2 倍；尽量让两条连接进入首屏。
- 页面必须可滚动；不放固定占据屏幕高度的浮动底栏。
- 新增和设置位于系统顶部工具栏；别把按钮安排在系统侧边控件区域。

**交互：** 点击条目打开；输入/编辑仍通过既有页面呈现；返回后滚动位置保留。

### C. Duo 内屏竖屏（完全展开）

**布局：**
- 如果当前可用窗口宽度达双栏条件，采用主从分栏；不达则宽度受限的单列卡片。
- 左栏显示默认连接、其他连接；右栏显示选中详情。右栏内容宽度通常 ≤560pt，剩余宽度作为分栏间隙/外边距。
- 不用固定把全部表单和操作按钮丢到页面底部；详情区的 CTA 跟着内容走。

**交互：** 选择左侧行 → 更新右侧；点右侧「打开」→ 原版 DSH Web。

### D. Duo 内屏横屏（完全展开）

**布局：**
- 左栏 280–360pt，右栏弹性，最多突出 560pt 宽的信息内容。
- 默认连接在左栏排最前；选中背景明显但不刺眼。
- 右边集中名称、净化地址、连接方式、最近成功打开、打开和编辑。
- 不在右侧填满大量假指标或无意义「健康检测」信息。

**交互：** 左边选择，右边打开/编辑/更多；支持系统多窗口变窄后降级。

### E. Duo 内屏横屏半折叠：书本式左右双区（重点）

**布局：**
- 查询系统报告的 active `division region` 的实际 frame。计算左可用 region 与右可用 region，再为各自主内容留至少 16–24pt 额外内边距（建议试机调到 20–32pt）。
- 左区域：连接列表/默认连接，**不放巨大的纯装饰 Logo 来占用半屏**；除非仅有 0–1 连接，此时允许将小品牌说明作为空白区域内容。
- 右区域：当前选中连接的详细信息与「打开」按钮，符合“左导航、右操作”。
- 两边**互不跨越折痕**：卡片背景、分隔线、按钮、弹窗的位置都要检查；双栏中间无需画另一条假铰链。
- 当右侧可用宽度不足以同时并排两个按钮时，`打开` 独占一行；`编辑`/`更多` 放下一行或菜单。
- 如果用户旋转导致 division 从竖向变成水平，执行下一节的 tabletop 策略而非继续把左右栏挤死。

**交互：** 左侧选择后右侧信息实时更新，操作上下文始终对应同一个 profile ID；半折叠转展开仍保留当前选中连接。弹出菜单和确认弹窗应由系统呈现，并测试是否完全落在可读区域。

## 4. 额外：水平折痕、桌面摆放（Tabletop）

- 设备像支架放置、折痕水平时：上部适合看信息（选中连接摘要），下部适合触控（连接列表、打开按钮）。这是可选增强，不应在首版强制实施复杂手势。
- P0：所有可点击内容在安全区域内，不被 hinge 或键盘挡住；页面可滚动。
- P1：上区显示详情、下区呈现可操作列表，或下区只有当前连接的「打开」大按钮。
- 如上下区任一高度不足，应退化为单区主体 + 系统 sheet；不得让按钮横跨折痕。

## 5. 输入法、菜单、Sheet 与系统区域

- 当编辑连接或搜索框获得焦点时，依照当前窗口的键盘 Insets 重新测量；优先保持正在编辑的输入项可见，不强制把整个窗口居中。
- 对 Duo 外屏侧边系统控件和摄像头 reserved region，不要用固定 padding 猜位置。
- Context Menu / `confirmationDialog` / `sheet` 优先用系统 SwiftUI presentation，避免自己计算弹窗 anchored rect；Duo 设备上仍必须通过真实测试确认不跨 hinge。
- 如果弹窗锚点处于折痕附近，优先在该区域内的安全位置呈现，而不是自建绝对坐标 overlay。
- 顶部导航按钮必须避开摄像头区域和系统状态组件；禁止模拟绘制时间/Wi-Fi 图标。

## 6. 折叠过渡期与稳定性

状态变化示例：`外屏竖屏 → 外屏横屏 → 内屏展开 → 半折叠 → 展开 → 分屏 → 恢复`。

**设计上应维持：**
- `selectedProfileID`：原生主页选中项，不受宽窄切换影响。
- `scrollPosition`：每个列表尽量保留，避免用户每次折叠回顶部。
- `activeWebView`：如果当前在 Web 工作区，不能因主页面布局切换而重建 WKWebView。
- `ongoingNavigation`：网络加载中折叠，不能重复发送两次 `load(_:)`。
- `menuPresentation`：屏幕形态改变时可合理关闭或重新定位菜单，但不能导致误触发菜单动作。
- `inFlightDelete`：等待确认时不改变目标 profile ID，以免确认时删错连接。

**动画：** 大跨度跨折痕的移动不做复杂弹簧；选中高亮 180–220ms，布局变化让系统自然调整；开启 Reduce Motion 时降低动画。

## 7. 多窗口 / Duo Scenes / 外屏限制

- Duo 多任务可能让窗口从宽变窄；请始终读取**当前窗口**的实时尺寸，而不是 UIScreen.main.bounds。
- 多 Scene 支持时，每 Scene 单独保存选中项和路由；连接仓库共享（同一份持久数据）。
- Apple 明确说明 Duo 外屏不能任意创建新窗口、内屏可用性不同；若项目后续增加新窗口支持，必须在系统不允许时安全降级，不显示不可用的新窗口动作。
- 多个 WKWebView 如果需要共享或隔离会话，遵循现有 per-profile WebKit store 策略。首页只负责选择，不应顺手合并 Cookie。

## 8. SwiftUI 实现约束（不是对 SDK 的硬编码）

建议实现独立 `AdaptiveLayoutResolver`：

```swift
struct LayoutEnvironment {
    let usableSize: CGSize
    let safeAreaInsets: EdgeInsets
    let activeDivisionFrame: CGRect?
    let divisionAxis: Axis?
    let keyboardOverlap: CGFloat
    let dynamicTypeIsAccessibility: Bool
}

enum ConnectionHomeLayout {
    case compactList
    case compactLandscape
    case splitWorkspace
    case hingeBookSplit
    case hingeTabletop
    case hingeFallback
}
```

以上是应用内部业务结构示意。系统的 reserved region 通过 SDK 的 `GeometryProxy.reservedRegions(...)` 或 UIKit 对应 API 获取，再**转换**为上述稳定的应用内部 `activeDivisionFrame`，不要让多个 View 分别计算坐标。

Apple 2026 年的 SwiftUI 更新提供了 `ReservedRegion` 和 `onHingeChange`，但具体 availability、调用参数和返回坐标系要用 Xcode 27.1 或实际项目使用的更新 SDK 校验。对 iOS 18–26 的一般机型，`activeDivisionFrame` 可以为空并走宽高自适应。

## 9. Duo 实机验收：不能只看静态截图

必须做视频演示：
1. 左侧选中 NAS → 右侧打开，半折叠时按钮完全位于右侧安全区。
2. 半折叠时调大字体 2 档，菜单、地址、打开按钮不遮挡。
3. 半折叠 → 完全展开：右侧仍是 NAS，不换成别的连接。
4. 左右区域折叠变化中，选中行不会误触「打开」。
5. 从内屏切到外屏后，UI 变为单列且不出现第二套状态栏。
6. 正在 WebView 里进行 DSH 对话时折叠/展开：不因本次主页改造重复加载网页。
7. 连接仅有一个时半折叠：左侧显示这唯一连接，右侧详情；Logo 只作适当辅助，不占用主要操作区。

## 10. 设计注意：不要把 iPhone Duo 当作两台独立设备

应用仍然是一个用户工作流。即使屏幕区域被折痕分割，连接配置和选中项也应保持同一个 source of truth；没有必要创建左右两份 ConnectionRepository。避免一个区显示 NAS、另一个区却对 Home Server 发起删除/打开的竞态。
