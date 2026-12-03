# 04 — SwiftUI 开发实现说明（工程交付级）

## 1. 目标：有限改造，不动 Web

改动应集中在原生「已保存连接主页」，而不是 DSH Web 页面：

- **可修改**：连接列表 UI、主从分栏组件、卡片、菜单、状态展示、列表排序、选中状态、折叠/窗口测量适配、轻量动画、无障碍。
- **谨慎修改**：ConnectionRepository 存储排序、默认项持久化、上次打开时间记录（必须保持兼容旧版本数据）。
- **不得擅改**：DSH Web URL 解析、Token/Keychain 机制、WKWebViewConfiguration、网站数据存储、证书信任、API、设备配对；若确需修改需另立任务并回归测试。
- **不新增**：DSH 服务端插件、Relay、自己实现 DSH 通信协议、为展示列表而频繁访问远程服务器。

## 2. 推荐文件组织

```text
Features/ConnectionsHome/
├── ConnectionsHomeScreen.swift        # 根页面、NavigationStack、布局路由
├── ConnectionsHomeViewModel.swift     # 列表排序、选中、事件分发
├── ConnectionsHomeLayoutResolver.swift# 宽高 + 折痕 => layout mode
├── Components/
│   ├── DefaultConnectionCard.swift    # 小屏主卡
│   ├── CompactConnectionRow.swift     # 小屏普通卡
│   ├── ConnectionSidebarRow.swift     # 双栏列表
│   ├── ConnectionDetailPane.swift     # 双栏右侧详情
│   ├── ConnectionActionMenu.swift     # 统一菜单与删除确认
│   ├── ConnectionStatusView.swift     # 仅展示可信状态
│   ├── ConnectionsEmptyState.swift
│   └── ConnectionBrandMark.swift
├── Adaptive/
│   ├── ReservedRegionObserver.swift   # iOS 27.1+ / SDK 检查
│   └── LayoutMeasurement.swift        # 可用窗口区域统一封装
└── Tests/
    ├── ConnectionsHomeViewModelTests.swift
    ├── LayoutResolverTests.swift
    └── ConnectionUITests.swift

Core/
├── ConnectionRepository.swift        # 复用现有实现/接口
├── CredentialsStore.swift            # 复用 Keychain
├── WebSessionCoordinator.swift       # 复用现有 WKWebView
└── ConnectionURLSanitizer.swift       # 复用或补充安全格式化
```

如果现有项目不是这个结构，不要求强制改目录，**保持现有工程风格优先**，但必须保证 UI 与存储/网络职责解耦。

## 3. ConnectionProfile 与展示数据不要混为一谈

**持久化实体**（字段仅为概念示例，最终以现有数据模型为准）：

```swift
struct ConnectionProfile: Identifiable, Codable {
    var id: UUID
    var displayName: String
    var baseURL: URL
    var connectionMethod: ConnectionMethod
    var isDefault: Bool
    var lastOpenedAt: Date?
}

enum ConnectionMethod: String, Codable {
    case direct, tailscale, vpn, auto
}
```

- Token/密码/启动链接密钥不要出现在该公开展示实体里；留在现有 Keychain/凭据管理层。
- 是否“需要登录”应该来自现有业务观察，不要通过 `lastOpenedAt` 推测。
- 原有 profile ID 必须稳定；不要用名称或 URL 作为 `ForEach` 的 identity。

**UI 模型**可额外提供：`displayHost`、`safeDisplayAddress`、`lastUsedLabel`、`authHint`、`operationState`、`isSelected`，避免视图读取敏感配置。

## 4. ViewModel 与数据流

- ViewModel 使用现有 Repository 发布的连接集合作为唯一数据源。
- 排序推荐：默认 → 非默认按 `lastOpenedAt` 降序 → 无最近时间按添加时间/名称稳定排序。不要每次刷新随机改变顺序。
- `selectedProfileID` 为 scene 级 UI 状态；初始默认连接优先。
- `open(profileID)` 只发送一个业务事件交由现有 coordinator 处理；禁止 View 直接调用 `WKWebView.load`。
- `setDefault(profileID)` 走仓库层单事务更新，失败回滚。
- `delete(profileID)` 走仓库层，删除前由 UI 系统确认；删除成功后清理选中和导航状态。
- `edit(profileID)` 进入现有编辑页，保存后仓库自动更新界面。

### 简化事件协议（业务示意）

```swift
enum ConnectionsHomeAction {
    case select(UUID)
    case open(UUID)
    case edit(UUID)
    case setDefault(UUID)
    case copySafeAddress(UUID)
    case requestDelete(UUID)
    case confirmDelete(UUID)
    case addNew
    case openSettings
}
```

所有触发统一经 `send(_:)` 或现有方法，不允许卡片和菜单自己各调用一遍网络逻辑。

## 5. 单列与双栏共同使用同一套状态

```swift
struct ConnectionsHomeScreen: View {
    @State private var selectedProfileID: UUID?
    @State private var pendingDeleteID: UUID?
    // @StateObject / @Observable ViewModel：以工程当前架构为准

    var body: some View {
        GeometryReader { proxy in
            // 从统一 LayoutEnvironment 获取窗口大小及系统 reserved regions
            // layoutResolver.resolve(environment)
            // 根据结果渲染 compact / split / hinge
        }
    }
}
```

这段是数据流示意而非可直接编译源码。不要在 `body` 重算过程中重复创建 `WKWebView` 或 `ConnectionRepository`。

## 6. LayoutResolver 伪代码（按实际 SDK 实现）

```text
function resolve(env):
  viewport = env.usableSize - env.systemOcclusions
  if env.activeDivisionFrame exists:
      regions = subtractDivisionFromViewport(viewport, env.activeDivisionFrame)
      if verticalDivision and each region has usable width >= minInteractiveRegionWidth:
          return hingeBookSplit(with: regions)
      if horizontalDivision and each region has usable height >= minInteractiveRegionHeight:
          return hingeTabletop(with: regions)
      return hingeFallback
  if viewport.height < 470:
      return compactLandscape
  if viewport.width >= 820 and viewport.height >= 520 and !env.accessibilityExtremeText:
      return splitWorkspace
  return compactList
```

建议增加 30–50pt 的布局切换滞回范围，避免边界尺寸时重复切换；但不要导致明显超出可用空间。

> **当前实现注记**：上述伪代码保留为历史目标规范。当前 `ConnectionsHomeLayout.resolve` 使用 `viewport.width < 520 || viewport.height < 480 → compact`，普通 split 最小宽 520pt，820pt 仅为 regular 内容最大宽度。

> 不能只用 `UIScreen.main.bounds`，也不能仅用 `horizontalSizeClass` 来判断 Duo 内外屏；需真实测量窗口。`ReservedRegion` API 可能随 SDK 有参数差异，开发人员必须对照 Apple 文档进行编译确认。旧版 iOS 无该 API 时走普通窗口自适应。

## 7. 导航与重排时的状态保持

- 当前 View 的身份由稳定 profile ID 决定，不因方向改变生成新 UUID。
- 使用稳定 `NavigationStack` 或现有 Route Coordinator，宽窄切换只改显示结构，不重置 navigation path。
- 单列 → 双栏：从 `@SceneStorage`/场景状态恢复先前选中 ID；失效时回退默认。
- 双栏 → 单列：不自动进入 Web，不把选中当作“打开”事件。
- `ScrollViewReader` 的滚动还原应在列表 identity 稳定之后进行，避免动画跳动。
- 不在 `onAppear` 里附带“默认打开连接”，除非当前 App 已有用户显式开启的自动打开偏好；即使有也仅发生于合适的初始进入场景，不在每次尺寸变化时触发。

## 8. WebKit 和网站数据的边界

- 主页改造仅使用 Web coordinator 来打开某个 profile，不能直接更换 `WKWebsiteDataStore.default()`。
- WebKit 支持使用 `WKWebsiteDataStore(forIdentifier:)` 按 profile 建立持久化的隔离数据存储，Apple 文档已提供此 API；但是否启用必须看现有工程、最低系统要求和迁移计划。
- 如果既有项目已隔离：不要退化成默认共享 data store。
- 如果既有项目尚未隔离：该缺口作为独立安全技术债记录，不把 Cookie 迁移混进纯 UI 任务。
- 页面跳转成功时更新 `lastOpenedAt`；不要在用户只是选中了卡片时更新。
- **历史目标规范**：网络连接模式由系统网络环境决定（HTTPS/Tailscale/VPN），除非用户明确授权，不编写自动启停 VPN 的系统扩展。**当前实现注记**：用户显式操作可启动 Tailscale 或 WireGuard Packet Tunnel 并探测路线；隧道状态不等于 DSH 验收通过。

## 9. 删除与安全 URL 净化

示意规则：
- 展示地址：允许 host/port 和非敏感 path，统一隐藏 query/fragment；对于国际域名、IPv6、非标准端口需正常格式化。
- 如果原 URL 带 auth token，用户点击「复制地址」默认复制**安全地址**，不是原 URL。
- 复制完整敏感启动链接（如旧系统允许）应当有单独强提示，不放在首页普通菜单。
- 删除只处理指定 profile 的配置及其隔离凭据，不能通过清空 WebKit 全部数据来代替。

## 10. 性能、动态更新与线程

- 卡片绘制不等待网络；列表初次进入应由本地配置立即展示。
- Profile 列表数量不大时 `ScrollView` / `LazyVStack` 均可，10+ 推荐 Lazy 容器。
- 禁止每个 Row 各自开一个 timer 和一个心跳请求；若 P1 引入检测，用 coordinator 限频。
- 更新「上次使用」文案不能秒级刷新；按需刷新即可。
- 防重复点击：页面 `opening` 状态里仅对应 profile 的打开控件 disabled；异常时恢复。
- `@MainActor` 或等价 UI 隔离，网络和存储异步任务避免阻塞动画帧。

## 11. 可访问性/国际化

- 字体优先系统 Text Style（`.headline`, `.subheadline`, `.caption`）并用设计 Token 约束层级；使用 `.dynamicTypeSize` 时保持扩展。
- 交互组件最小 hit area 44pt；`accessibilityLabel` 要包含名称、默认标识、连接方式以及操作含义。
- 长域名/IPv6 不得挤走按钮；中断省略只作用于展示文本，真实地址仍在数据模型。
- RTL 语言（将来扩展）遵循 logical leading/trailing，不能以绝对 left/right 写死语义。但 iPhone Duo 实际折叠区应以系统坐标计算。
- 所有中文文案集中定义；有翻译文件时提供英文版本，不能把固定英文 `Paste` 混入中文页面。

## 12. 首次开发工序（请按此顺序）

1. 审查现有连接模型、默认连接存储、Token/URL 解析、WebKit 打开入口。
2. 增加 `ConnectionViewData` 转换层与 Address Sanitizer（如不存在）。
3. 搭建单列页面（0/1/3/10 profile），实现菜单与删除确认。
4. 搭建双栏页面（list selection + detail + open）。
5. 接入宽高测量与 Duo reserved region observer（带旧系统 fallback）。
6. 逐步接入既有 Router/Repository/Coordinator，无关业务不修改。
7. 进行语义化深浅色与 Dynamic Type 回归。
8. 运行 UI 测试和五形态截图录屏。
9. 复核 WebView 会话未中断，才提交评审。

## 13. 本次明确不做的事

- 重新设计添加连接页面（沿用上一版已完成实现）。
- 修改任何 DSH Web UI、注入 CSS/JS、重写 API。
- 增加在线监控、健康检查、推送和后台持久网络连接。
- 引入需要服务器改造的「设备配对」协议。
- 提供复杂主题编辑器或动态背景。
- 把 UI 改造变成全面改造架构/重写持久化。
