# Design

## Context

两端工作区现状：iOS 每次只有一个 `WebSession`（独立 WKWebView + 非持久 store + Cookie 快照），切换连接时销毁重建；Android 的 `WorkspaceState` 与 WebView 生命周期绑定在 `WebViewScreen` 组合内，退出即销毁。连接列表已有「单击打开、长按管理」语义与 Smartisan 风格组件层。

一步 3.0 的关键设计：主窗约 75% 宽、侧栏三个等比小窗、顶部 25% 留白——四个窗口都保持原始网页宽高比，等比缩放渲染，因此 DSH Web 无需为窄视口重新适配。

## Goals / Non-Goals

**Goals**

- 同屏 4 个持续运行的 WebView 实例（1 主 + 3 预览），切换零重载。
- 小窗纯预览：只响应"点击交换主窗"，抑制其余交互。
- 唤起/退出覆盖工作区内、连接列表页、冷启动三条路径。
- 遵守"不修改 DSH 内容"约束：布局与缩放全部在原生容器层完成。

**Non-Goals**

- 跨窗口拖拽分享（第二期）。
- VPN 门禁连接加入分屏阵列。
- 横屏应用/横屏分屏布局。
- 桌面端（已是多窗口）。

## Decisions

### D1. 布局用固定比例网格推导

忽略安全区与间距，四窗等比布局的代数解：小窗宽 25%、主窗宽 75%、小窗高 25%、主窗高 75%、顶部留白高 25%。主窗与三个小窗高度之和恰好等于主窗高度，布局自洽。实际渲染在此基础上减去安全区与 6dp 网格间距，窗口保持原始宽高比（缩放变换实现，不是重排）。

### D2. 四个 WebView 常驻同一原生容器

所有 WebView 挂在同一个原生容器（iOS：`UIView` 容器 / Android：同一 `ViewGroup`）内，通过 `transform`（iOS）或 `scaleX/scaleY + translation`（Android）调整几何。切换主窗 = 交换两个实例的几何参数 + 更新交互标志，不重建 Composable/SwiftUI 视图层级，不触发 WebView 重载。

### D3. 小窗交互用原生遮罩层

每个小窗 = 原生点击层 + 圆角边框视觉 + 缩放后的 WebView。遮罩层吸收所有触摸；同时在小窗状态下：抑制 WebView 成为第一响应者/焦点（iOS：`webView.becomeFirstResponder` 拦截；Android：`webView.isFocusable = false`、`onShowFileChooser`/权限回调直接拒绝并提示"请先切为主窗"）。键盘唤起只发生在主窗。

### D4. 多会话管理器取代单会话

iOS：`RootView.session: WebSession?` 改为 `WorkspaceManager`（ObservableObject，持有 `OrderedDictionary<profileId, WebSession>`，容量 4）。Android：新建等价的 `WorkspaceManager`（Compose 状态 + ViewModel 生命周期，脱离 `WebViewScreen` 组合期）。所有依赖"单会话销毁重建"的路径（`changed`、`clearProfileSession`、`webDataCleared`）改为"该窗口退出阵列 + 销毁该实例"。

### D5. 唤起入口

- 工作区内：iOS 浮动菜单加「分屏工作区」；iOS 右上角轻划手势切换分屏/全屏（与左边缘返回手势不冲突）。Android 第一版在返回确认面板加「分屏工作区」项。
- 连接列表页：长按连接行菜单加「添加到分屏」；分屏阵列运行中时列表顶部显示「分屏运行中 · N 个工作区」状态条，点击回到分屏。
- 冷启动：上次退出时若在分屏模式，恢复阵列与顶栏列表（布局状态持久化到本地偏好，页面状态依赖各自的会话保持机制）。

### D6. 内存压力降级

主窗永远保持实时。副窗在收到内存警告时允许降级为"最后帧静态预览 + 暂停角标"，用户点击该窗切为主窗时再恢复实时。降级是显示策略，页面实例与状态不销毁。

### D7. 首页与分屏的关系

主窗里的连接主页同样以全屏基准尺寸排版再等比缩放到主窗，避免直接按 75% 宽度重排导致标题、卡片和按钮观感过大。顶部列表与首页采用相同的连接来源和排序。打开状态只用于标记，不能过滤或重新置顶。点击空槽把当前工作区移入该槽，右侧展示连接主页。主页是原生视图，不占 WebView 名额。点击预览时若右侧是主页，则清空被点击的槽并将原实例放大。若右侧是网页，则两者交换。窗口身份与几何位置独立，切换期间不移除网页实例。


### D8. 键盘与缩放触控

分屏布局的安全区只取系统栏与刘海，不把 IME 计入：键盘弹出时主窗高度不变，整个分屏页用布局 offset 上移 IME 高度，WebView 的布局视口保持全屏基准尺寸。Compose `graphicsLayer`/`placeWithLayer` 的缩放只参与绘制，AndroidView 的原生触摸分发拿不到该矩阵；因此 WebView 外包一层承载容器，在把 MotionEvent 交给 WebView 前按当前 `renderScale` 逆变换坐标（全屏 scale=1 直接透传），保证点击、滑动落点与显示位置一致。

## Risks / Trade-offs

- 四个 WebView 的内存与渲染开销：需在 iPad 与主流 Android 机型实测；超预算时按 D6 降级。
- 主窗 75% 缩放后网页触控目标变小（44pt → 33pt）：保留"主窗一键恢复全屏"的动作。
- 小窗中的权限请求（摄像头/麦克风/文件选择）被抑制，可能让后台运行的网页功能停滞：以提示引导用户切为主窗。
- Android 老内核不支持 MULTI_PROFILE 时，同主机多连接共享登录态，分屏可能互相影响：限制提示沿用现有 `limitationNotice`。
- iOS 右上角划入手势需要与系统右上角控件、键盘附件避让，真机验证后可能调整触发区域。
- Android 第一版没有工作区内常驻按钮，分屏入口依赖返回确认面板，路径较深；第二版再评估贴边短条。

## Migration Plan

无数据迁移。分屏是可选模式：未使用时所有现有行为不变（单工作区全屏、切换连接销毁重建）。首次进入分屏后开始维护窗口阵列与布局偏好；退出分屏回全屏时不清除阵列，方便再次进入。

## Open Questions

- 副窗降级为静态预览的内存阈值如何标定（需真机 profile 数据）。
- 分屏中主窗键盘方案 A（缩小布局下直接输入）与 B（输入时自动恢复全屏）待真机对比。
- 运行时目录/窗口阵列是否提供手动"全部关闭"入口。


### D9. iOS 分屏的动画与边缘修正

`SplitWindowSurface` 用 `covering` 缩放铺满窗口（取较大的缩放比再留约 0.2% bleed），而不是用 `min` fit；窗口底层由黑色改为页面 surface 色，修复网格间距带来的 1–3pt 黑边。小窗内容使用与边框一致的 `RoundedRectangle(cornerRadius: 10, style: .continuous)` 裁切，主窗保持直角。整个分屏 ZStack 通过 `.animation(motion, value: workspaces.layoutPreference)` 统一驱动小窗切换、空槽收纳、顶部列表打开、添加/移除与主页切换，窗口/空槽/主页使用 opacity transition；不再只在 `promote` 单独 `withAnimation`。严格遵循“减少动态效果”偏好。

### D10. 入口对齐 Android 的每连接实践

iPad/宽屏详情的「连接管理」增加「添加到分屏」，对应 Android `ConnectionDetailContent` 的 `detail_add_split`；紧凑列表继续由连接行菜单的「添加到分屏」进入。此前误加的首页全局「进入分屏工作区」按钮已撤回，因为 Android 没有这种顶层入口。


### D11. iPad 宽屏首页的大标题归属

宽屏分屏首页的 `ProfileListView` 不再向系统 `NavigationStack` 申请 large title：右侧详情有自己的 `ScrollView`，系统会把整页标题折叠成全屏居中的 inline title，压到右侧内容上。在该页面隐藏系统导航栏（`.toolbar(.hidden, for: .navigationBar)`），改为在 `homeContent` 的 `split` 分支最上方自绘一个固定单行标题栏：左 `连接`（30pt bold）、右小眼睛/加号/设置，下面是一个不再被导航栏覆盖的 HStack 列表/详情。右侧详情的 `ScrollView` 从标题栏下方开始，因此不会触发 large title 折叠、不会滚到导航栏/状态栏下，也不会让 iPad liquid glass 把 toolbar leading 文本压成 `…` 溢出按钮。手机单列首页与独立详情页仍使用系统 large title。


### D12. 连接地址变更、恢复模式与窗口年龄

Android `WorkspaceManager.reconcile` 记录 knownUrls，地址变化时无条件 invalidateCredentials（可见时重建，隐藏时 dropWindow）；`PersistedWorkspace` 增加 display mode（Split/Fullscreen/List）与 window_age_order，旧数据缺省 Split/槽位序。iOS 把 `restoreSavedLayout` 提前到 `launchRoute` 判断前；`promote`/`movePrimaryToSlot` 给刚降级的主窗赋新 age。扫码命中完全相同连接不再调用 onSessionCleared。

### D13. 无障碍与真实内存降级

`applyInteractionState` 同步 `webView.accessibilityElementsHidden = !isInteractiveWindow`，SwiftUI 非主窗 WebSurface 与暂停图加 accessibilityHidden；小窗遮罩保持按钮语义。降级状态（degradedIDs/pausedFrames/pendingSnapshots/memoryPressure）上移到 WorkspaceManager，RootView 常驻监听内存警告；降级时 `SplitWindowSurface` 不挂载实时 WebSurface，仅显示最后帧，角色变化时自动恢复实时。Android hidden 工作区直接恢复应用主题状态栏色。iOS 内嵌 homePane 使用与网页一致的 `baseSize`。
