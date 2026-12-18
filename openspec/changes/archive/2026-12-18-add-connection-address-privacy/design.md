# Design

## Context

Android `ProfileListScreen.ConnectionRow` / `ConnectionSidebarRow` / `ConnectionDetailContent` 与 iOS `ProfileListView.connectionRow` / `sidebarRow` / `detailPanel` 都把连接的 `baseUrl` 脱敏后直接渲染为可见文字；分屏 `AddToSplitDialog` 与 iOS `picker` 也会同时显示连接名和 URL。连接名可能与域名相同，因此需要的是对地址字段本身做遮蔽，而不是依赖改名。

现有偏好是Android DataStore `UiPreferences` 与 iOS `@AppStorage`；首页已经有可复用的标题栏/工具栏图标位。分屏主窗主页复用 `ProfileListView` / `ProfileListScreen`，所以隐藏逻辑只需落在这些列表/详情组件。

## Goals / Non-Goals

**Goals**

- 一个持久化开关统一控制所有非编辑场景的地址显示，默认关闭，保持原有体验。
- 隐藏时真实 URL 不进入可见文本、无障碍描述或复制内容（复制属于显式用户动作，仍复制真实值）。
- 小眼睛是临时查看，不写偏好，重新进入首页恢复隐藏。
- 分屏选择器不再显示 URL，永久只显示连接名。

**Non-Goals**

- 不隐藏连接名；如果连接名本身是域名，仍显示该名称（可通过编辑连接改名）。
- 不改变编辑连接表单、搜索匹配（地址仍可用于查找）或“复制地址”。
- 不修改 DSH Web 页面内容或对网站本身做脱敏。

## Decisions

### D1. 偏好与命名

- Android：`UiSettings.hideConnectionAddresses: Boolean = false`，DataStore key `hide_connection_addresses`，`UiPreferences.setHideConnectionAddresses`。
- iOS：`@AppStorage("privacy.hideConnectionAddresses")`，默认 `false`。
- 设置 → 隐私中的「隐藏连接地址」标题与说明；默认关闭，升级用户的行为不变。

### D2. 掩码占位而不是只做视觉模糊

隐藏时渲染固定 20 个圆点 `••••••••••••••••••••` 并额外加小半径 blur（Android `Modifier.blur(2.5.dp)`，iOS `.blur(radius: 2.5)`）。真实 URL 从不作为该 Text 的内容；Android 通过 `clearAndSetSemantics { contentDescription = "连接地址已隐藏" }`、iOS 通过 `.accessibilityLabel("连接地址已隐藏")` 提供语义。固定长度避免通过宽度推断 URL 长度。即使旧系统不支持模糊，圆点占位也不会泄露地址。

### D3. 作用位置与复用

- Android：`ConnectionRow`、`ConnectionSidebarRow`、`ConnectionDetailContent` 统一复用 `ConnectionAddressText` 辅助组件；分屏主窗的连接主页复用 `ProfileListScreen`。
- iOS：`connectionRow`、`sidebarRow`、`detailPanel`（含 standalone 详情）统一调用 `visibleAddress` / `visibleHost`；`addressesHidden` 由一个 `@State revealAddresses` 与持久化设置计算。
- 保持 `copyAddress` 与编辑页使用真实值；不隐藏连接名、默认标记或登录状态提示。

### D4. 小眼睛

- Android 首页标题栏（普通布局在标题右侧，FoldDualPane 的侧栏标题）仅在 hide 开关开启时显示 `SBarIcon`；iOS 首页 toolbar（非内嵌）及分屏/普通列表的头部显示 `addressEyeButton`。
- 隐藏时显示 `Visibility` / `eye`，点后 `VisibilityOff` / `eye.slash`，再次点击恢复；内容描述随状态变为“显示连接地址”/“隐藏连接地址”或“隐藏连接地址”。
- `revealAddresses` 仅 `remember`/`@State` 内存状态，不写偏好；离开首页或重建页面恢复 `false`。内嵌分屏主页同样有局部小眼睛（只影响该页面实例）。
- 分屏选择器没有地址，因此不需要小眼睛。

### D5. 分屏添加选择器彻底移除地址

`SplitWorkspaceUi.AddToSplitDialog` 的候选行只保留 `profile.name` 和点击区域，不再渲染 `displayAddress(baseUrl)`；iOS `picker(slot:)` 删除 `Text(profile.baseUrl)`。与隐私开关无关，任何情况下都不展示地址；无障碍标签只包含名称。

## Risks / Trade-offs

- [隐藏后用户不记得真实 URL] → 开关旁说明与小眼睛可临时查看；复制地址/编辑页保持可用。
- [只做 blur 可能被截图或无障碍读出] → 使用固定圆点占位并替换语义描述，真实 URL 不进入渲染文本。
- [小眼睛状态误持久化/意外泄露] → 只用内存 `remember`/`@State`，不写偏好；离开首页恢复默认。
- [旧 Android 版本 blur 无效] → 圆点占位仍然隐藏真实地址。
- [连接名等于域名看起来仍像链接] → 文档说明隐藏的是地址字段，UI 不清空连接名；可在编辑连接中改名。

## Migration Plan

默认关闭，不迁移已有偏好；用户主动开启后立即对现有列表生效。关闭开关即可恢复完整地址，无数据变更。分屏选择器移除 URL 是永久 UI 简化，不需要迁移。
