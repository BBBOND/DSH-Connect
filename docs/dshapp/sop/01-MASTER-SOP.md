# DSH Connect iOS 客户端 · 开发实施 SOP v1.1

> 状态：待开发执行 / 以现有项目实际代码为准  
> 编写日期：2026-11-22  
> 项目范围：在**已有 iOS DSH 远程 Web 容器**基础上，完成连接管理、原生 Web 兼容、连接主页 v2.0、iPhone Duo 多形态适配与发布验收。  
> 受控设计基准：`dshapp_iOS_Connections_Design_Spec_v2.1.md`。本 SOP 规定**开发顺序、核查方法、交付和验收门槛**，不替代该文档的视觉、信息架构细节。

## 0. 项目定义、执行原则与冲突优先级

### 0.1 目标

交付一款可在 iPhone（含 iPhone Duo）使用的 DSH Connect iOS 应用：保存若干个远程 DSH Web 连接、保管必要鉴权凭据、通过 `WKWebView` 打开原始 DSH Web，并补足文件、下载、权限、页面切换等原生兼容能力。连接主页使用“**默认连接优先的卡片式启动页**”；宽屏使用“**左列表、右详情**”；半折叠时依据系统提供的折痕 / 保留区域进行布局。

### 0.2 工作边界（必须遵守）

**必须保留：**
- 现有完整启动 URL 的解析规则（含一次性 Token 的提取和清理）；Token 可留空保存连接。
- 现有 Keychain、Cookie、Profile、Web 登录、WKWebView 和网络处理逻辑，除非实证发现缺陷并通过单独变更单批准。
- HTTPS 直连、Tailscale、已启用的系统 VPN；**历史目标规范**：App 不内置自制 VPN、隧道管理器或代理服务。**当前实现注记**：iOS 已有 Tailscale 快捷指令接入与 WireGuard Packet Tunnel 扩展；这些是用户可见能力，不把“标签存在”当成真实隧道/真实 DSH 验收通过。
- 原生 UI 的深浅色、系统动态字体、安全区域和可访问性能力。
- 仅在首次需要鉴权时遵循 DSH 现有网页登录流程，不能自行假设一个固定的 API Token 登录协议。

**禁止实施：**
- 重写 DSH Web、注入大规模 CSS/JS、重写 Agent 会话 API、要求 DSH 服务端安装移动插件。
- 为了折叠/旋转重建正在使用的 `WKWebView`，或者在 SwiftUI 的 `updateUIView` 中无条件调用 `load(_:)`。
- 在日志、崩溃报告、界面预览、系统剪贴板中泄露 Token、Cookie 或包含敏感参数的启动 URL。
- 把“HTTPS / VPN / Tailscale”标签直接当成联网成功状态；未经可靠检测不显示“在线”。
- 根据“iPhone Duo”设备名称或物理像素硬编码布局；一律基于当前窗口尺寸与系统 reserved regions。

### 0.3 文档优先级

1. 实际部署的 DSH 服务端认证约束及安全要求。
2. 已通过回归测试的现有工程业务逻辑与存储迁移契约。
3. 本 SOP：阶段顺序、关卡与验收。
4. 连接主页设计规范 **v2.0**：视觉、交互、响应式。
5. 旧版 v1.x 仅适用于 v2.0 未覆盖的添加 / 编辑连接页面；遇到冲突必须提交评审，不得自行二选一。

### 0.4 角色与交付节奏

- **项目负责人 / 审核人**：批准改动范围和各阶段 DoD；负责真实 DSH、VPN 和 Duo 测试环境。
- **iOS 开发者**：执行工程检查、实现、单元测试、UI 测试和归档。
- **QA**：执行 `qa/TEST-MATRIX.csv`、给出 PASS / FAIL / BLOCKED 与复现证据。
- **设计审核**：检查视觉与原型的一致性；示意原型不能代替可用性验证。

每个阶段完成后提交：变更摘要、受影响文件、截图或视频、自动化与手动测试结果、已知问题、回滚方法。未过 DoD 不进入下一阶段。

---

## 阶段 0：工程盘点、运行基线、风险冻结（P0，必须先做）

**目的**：不要让新 UI 重构碰坏已稳定运行的认证与 WebView。

### 0.1 环境准备

1. 安装**与项目及 Duo 测试兼容**的 Xcode；如需新 Duo 专用 API，要求可构建 iOS 27.1 SDK 或更高版本（部署目标可低于此，受 `#available` 管理）。
2. 确认开发团队、签名、Provisioning Profile、测试手机、模拟器与权限。
3. 准备三条不含真实密码的测试连接：HTTPS 公网域名、Tailscale 名称/IP、系统 VPN 下的内部地址。
4. 准备一台可接受测试的 DSH 服务；记录 DSH 版本、入口 URL、HTTPS 证书信任链和实际登录行为，**测试账号与令牌不能写入仓库**。

执行示例（替换为项目实际工程文件与 Scheme）：

```bash
xcodebuild -version
xcodebuild -list -project <YourProject>.xcodeproj
xcodebuild -showdestinations -scheme <YourScheme> -project <YourProject>.xcodeproj
# 查看安装的设备/模拟器
xcrun simctl list devices available
```

> 不要将示例里的 `<YourProject>` 等占位符原样交给 Shell 执行；如使用 `.xcworkspace`，则用 `-workspace` 替代 `-project`。

### 0.2 阅读代码并填写事实表

逐项定位真实文件与入口：

| 现有能力 | 必须查明 | 产物 |
|---|---|---|
| Scene 和路由 | 启动入口、NavigationStack/SplitView、是否多窗口 | `BASELINE.md` |
| Profile | ID、名称、地址、连接方式、默认、最近打开、持久化方式 | 现有 schema 摘要 |
| 完整启动 URL | parser、Token 提取、标准化、query 清理策略 | 测试输入/期望表 |
| Keychain | Token service/account 命名、保存、迁移、删除 | Keychain 数据契约 |
| WKWebView | 谁创建、如何持有、何时 load、使用哪个 data store | 生命周期图 |
| Cookie | 存储与站点共享/隔离、登出和删除行为 | Cookie 风险清单 |
| 文件/权限 | 上传、下载、弹窗、音视频、外部链接 | 已支持/待补清单 |
| 网络 | ATS、HTTPS、Tailscale、VPN、DNS/私有地址 | 连接路径清单 |

### 0.3 立即建立基线

用现有 App 各执行一次：保存 URL、不填 Token 保存、完整启动 URL 粘贴、登录、前后台切换、编辑、设默认、删除、重启 App 后恢复。记录实测结果并截取当前 UI（隐去敏感信息）。

建立 `feature/connections-home-v2` 功能分支；保留可回退的稳定提交。重要存储迁移实行可逆或显式备份方案。

**DoD / Gate 0：** 现有业务流程、文件路径、测试设备、服务端版本已形成 `BASELINE.md`；工程在目标配置上可构建；至少一条端到端 DSH 登录流程成功；没有未经说明的秘密信息进入日志或截图。

---

## 阶段 1：确认产品契约和数据模型（P0）

### 1.1 Profile 字段建议（对照现有结构迁移，不是要求新建重构）

```swift
struct ConnectionProfile: Identifiable, Codable, Equatable {
    var id: UUID
    var displayName: String
    var canonicalBaseURL: URL
    var connectionKind: ConnectionKind    // direct, tailscale, systemVPN: 仅元信息
    var isDefault: Bool
    var lastOpenedAt: Date?               // 必须来自真实成功打开事件
    var needsReauthentication: Bool?      // 无可靠依据可不显示
}
```

**安全边界**：示例不含 Token 属性；真实 Token 放 Keychain，Profile 仅保存稳定引用。不要通过 URL 字符串包含 Token 来解决登录持久化。绝不要把未验证的“在线状态”放入持久模型。

### 1.2 数据不变量

- 0 条连接 → 空状态；1 条连接 → 不显示空的“其他连接”；多条连接 → 默认优先，其余排序稳定。
- 同一时刻最多一个默认连接；变更失败，必须回滚视觉状态。
- `id` 在编辑后不变；删除后 Keychain 清理由同一 profile 作用域处理，不波及其他连接。
- URL 展示和复制优先使用净化后的 `scheme://host[:port]/safePath`；默认移除全部 query 和 fragment，再根据既有协议特批安全路径字段。
- Profile 不以显示名作为唯一键；两个同名连接仍独立。
- 区分“上次成功打开”“尝试打开”“当前活动 WebView”，不能混成一个状态。

### 1.3 认证策略核查

- 第一优先：继续使用 WKWebView 当前已有的网页登录与 Cookie。
- Token 字段沿用原生绑定页面的既有处理；确认它是一次性启动凭据还是可长期使用凭据，不擅自设计刷新逻辑。
- 对同源不同配置，评估 Cookie 是否会串站；如现有实现无隔离能力，需明确记录风险和迁移方案，**不要一边改 UI 一边暗改 Cookie 规则**。
- 新增按 Profile 划分的持久网站数据存储时，先在目标最低系统版本和 WebKit 环境确认 `WKWebsiteDataStore(forIdentifier:)` 的 availability，并于创建 WKWebView 前设定。清理存储应严格按对应 Profile 的 Identifier 执行。

**DoD / Gate 1：** Profile 数据契约、启动 URL 解析与安全策略、默认/删除语义、WebKit store 作用域得到项目负责人确认，且有单元测试覆盖。

---

## 阶段 2：连接仓库、认证与 Web 容器基础设施（P0）

### 2.1 模块划分

```text
App/
  DshappApp.swift
  Navigation/AppRouter.swift
Domain/
  ConnectionProfile.swift
  ConnectionRepositoryProtocol.swift
  ConnectionActions.swift
Data/
  ConnectionRepository.swift
  CredentialVault.swift
  URLSanitizer.swift
Web/
  WebSessionCoordinator.swift
  WebViewContainer.swift
  WebNavigationDelegate.swift
  WebFileBridge.swift
Features/
  ConnectionsHome/
    ConnectionsHomeView.swift
    ConnectionsHomeViewModel.swift
    DefaultConnectionCard.swift
    ConnectionRowCard.swift
    ConnectionDetailPane.swift
    ConnectionActionsMenu.swift
    AdaptiveConnectionsLayout.swift
  Binding/
    ExistingAddEditConnectionView.swift
Design/
  DshappTheme.swift
  DshappTokens.swift
Tests/
  Unit/
  UI/
```

这里是**建议模块边界**，若项目已有清晰结构，优先复用现有目录，不为了“看起来架构正规”进行无谓重构。

### 2.2 仓库与事务

1. 通过 Repository 暴露 `loadProfiles/create/update/setDefault/delete`，而不是 View 直接写 UserDefaults 或 Keychain。
2. 列表数据变更与默认连接变更在一条可信业务路径执行；确保线程和 Scene 并发安全。
3. Keychain 凭据用 profile ID 作用域化，迁移时严格确认旧数据可恢复。
4. 删除操作必须先确认，再删除；如果当前 profile 有活动 WebView，先提示影响。
5. 不应在每次加载首页时重复解析、重新写入或重置凭据。

### 2.3 WebView 生命周期

1. `WebSessionCoordinator` 对每个活跃 profile 建立明确管理关系，避免错误复用别人的 Cookie。
2. `WKWebViewConfiguration.websiteDataStore` 要在创建 `WKWebView` **之前**设置。
3. SwiftUI 布局变化只重排 `WKWebView` 容器；不能因为 `body` 重算、Duo 折叠或旋转而反复创建 WebView 或调用 `load`。
4. 应在 `WKNavigationDelegate.webViewWebContentProcessDidTerminate` 中显示可恢复状态；只在用户操作或有明确策略时重载，不默默重复执行不确定的网页动作。
5. 正在运行的 DSH Web 工作台由 Web 会话负责实时通信；首页不要自建第二套 Agent WebSocket。
6. 外部链接、`target=_blank`、上传下载及权限请求委托系统能力，但必须校验 Origin、MIME 和下载目标。

### 2.4 网络路径与安全

- 直连 HTTPS：验证主机名和证书，不允许“任意证书继续”。
- Tailscale：**历史目标规范**是使用已存在的系统 VPN 和 Tailnet DNS/IP，客户端只是打开 URL，不包含 Tailscale 登录或隧道实现。**当前实现**可通过快捷指令调用官方 Tailscale App 连接；真实隧道/真实 DSH 仍未验证。
- 系统 VPN：使用系统现有 VPN 路由，不把 VPN 连接状态推断成 DSH 服务器一定可达。**当前实现**还包含应用内 WireGuard Packet Tunnel 与路线探测；隧道可达不等于 DSH 鉴权成功。
- 局域网 HTTP 若确实要支持，应通过安全评审、范围明确的 ATS 配置与产品风险提示；不能为简单开发方便全局关闭 ATS。
- WKWebView 与原生 `URLSession` / Bonjour 的局域网权限行为不同；若加入原生主机扫描、探测或发现，依据其实际网络操作单独评估 `NSLocalNetworkUsageDescription` 和权限，**不要假设仅凭 WKWebView 必然触发该权限**。

**DoD / Gate 2：** 现有测试服务器的直连、Tailscale、VPN 均可按真实路径访问；Cookie 不串 Profile；折叠和旋转不会让 WebView 重启；失败状态可恢复；不存在无范围的 TLS/ATS 绕过。

---

## 阶段 3：连接主页 UI —— 单列模式（P0）

> 视觉以 `dshapp_iOS_Connections_Design_Spec_v2.1.md` 和附带方向稿为准。方向稿是结构示意，不按像素照抄。

### 3.1 顶部导航

- 标准 SwiftUI Navigation 标题：`连接`。高度充裕时使用 large title；紧凑横屏使用 inline。
- `toolbar`：设置 `gearshape`（次级）、新增 `plus`（主动作），点击分别进入设置/既有绑定页面。
- 移除右侧纵向胶囊工具条；不要在状态栏附近自绘 Wi-Fi、时间与设备图标。
- `plus`、`gearshape` 均有 VoiceOver 标签和至少 44pt 可点击区域。

### 3.2 0 条 / 1 条 / 多条连接

- **0 条**：标题“还没有连接”，说明和“添加连接”按钮；不渲染不存在的卡片、分组标题。
- **1 条**：只渲染一张主要连接卡，不显示“其他连接”；如果有默认，显示默认 Chip。
- **多条**：若有默认连接，顶部 Featured Card；其余使用普通连接行卡。若无默认，按真实最近成功打开或现有稳定顺序，不能擅自自动设默认。
- **≥8 条（P1）**：允许列表搜索；P0 必须支持流畅滚动和多个重名 Profile。

### 3.3 视觉 Token（单位 pt，推荐初值）

| 元素 | 规范 |
|---|---|
| 页面左右间距 | 窄屏 16–20；宽屏 24–32 |
| 默认卡 | 圆角 18–20；内边距 16；高度按内容 156–184 |
| 普通卡 | 圆角 18–20；最小高度约 92；间隔 10–12 |
| 卡片标题 | 默认 20–22 Semibold；普通 17–18 Semibold |
| 地址 | 13–14，显示净化 URL；截断且可复制安全 URL |
| 元数据 | 12–13，使用系统 secondary 颜色 |
| Chip | 高 24–26，不能堆满标签 |
| 主按钮 | 高 46–50；触控热区 ≥44×44 |
| 主页 Logo | 卡片内小于 40–64 高；品牌图不能盖过连接名称 |

### 3.4 卡片行为

- 单列点击卡片主体 = **直接打开**该连接；右上“更多”按钮弹出 `Menu`，不能穿透触发打开。
- 默认卡拥有独立“打开”按钮，但按钮与卡片主体不可造成两次导航。
- 菜单：打开、编辑/重新绑定、设为默认或取消默认（依据现有规则）、复制净化地址、删除（destructive）。
- 删除必须 `confirmationDialog` 二次确认，明确只删本地连接而非远程 DSH 服务。
- 对“上次使用”“需要重新登录”仅在有真实事件数据时显示；不存在可靠可达性探测则不显示“在线”。
- 禁用按钮必须仍可辨认，深色模式下保证对比度。

**DoD / Gate 3：** 0 / 1 / 3 / 10 条连接均符合信息层级；菜单与点击互不干扰；字体放大不裁切；深浅色基础通过；截图对照原型无重叠或错位。

---

## 阶段 4：大屏主从分栏、菜单与编辑流程（P0）

### 4.1 分栏模式

- 左侧宽约 280–360pt（按可用区域收缩）；显示默认连接、普通连接及可选新增入口。
- 右侧详情的有效内容宽度约 400–560pt；显示连接名称、净化地址、连接方式、上次成功打开、打开/编辑动作。
- 单击左栏连接 = **只更新右侧选中详情**，不自动打开网页；右侧“打开”才进入 WKWebView。
- 首次选择默认连接（若有）；否则最近使用或列表首条；没有连接时显示空态。
- 当前已默认的连接不要继续展示“设为默认”。删除当前选中项后自动选择剩余合适项。
- 右详情随内容自顶向下排列，**操作按钮紧跟详情**，不把按钮固定到巨大空白的底部。

### 4.2 菜单与系统组件

- `Menu` 优先；删除使用系统 `confirmationDialog`；“编辑”复用现有绑定页。
- URL 复制只输出净化版本；敏感 URL 不显示在 UI、剪贴板及系统日志。
- `NavigationSplitView` 可作为基础，但 Duo 折痕 active 时如果无法控制避让，需用自定义 `HStack` / `ArrangementView` 与 reserved regions 组合；**不能为了使用某组件就跨折痕放内容**。
- 不自绘悬浮弹窗或永久悬浮工具条；Liquid Glass 主要让系统工具栏/菜单处理，内容卡保持可读。

### 4.3 改动限定

此阶段仅修改列表/详情 UI 与必要的 ViewModel；不修改 DSH Web、Token parser、Keychain 或工作台业务代码。

**DoD / Gate 4：** 主从选中和菜单正常；对一条数据增删改之后只刷新必要部分；单列与分栏切换后保持选中 profile ID；打开网页不重复发起导航。

---

## 阶段 5：iPhone Duo 与窗口自适应（P0）

### 5.1 必须完成的五种形态

| 形态 | 内容布局 | 主操作 | 特别要求 |
|---|---|---|---|
| 外屏竖屏 | 默认卡 + 普通卡，单列 | 点击卡片打开 | 安全区与系统侧边控件不冲突 |
| 外屏横屏 | 压缩标题和卡片高度，滚动单列 | 点击卡片打开 | 不出现固定底栏遮挡 |
| 内屏竖屏（展开） | 够宽则左列表右详情，否则宽度受限单列 | 右侧打开 | 列宽弹性、可见信息完整 |
| 内屏横屏（展开） | 左列表右详情 | 右侧打开 | 保持选中、内容自顶向下 |
| 内屏横屏半折叠 | 系统折痕左列表、右详情 | 在右区域打开 | 不跨 hinge，不按 50/50 猜折痕 |

额外完成水平折痕 / tabletop 安全降级、多窗口缩放、横竖屏切换和键盘弹出。

### 5.2 布局决策优先级（不能颠倒）

1. 读取**当前 Scene** 的可用 `width`、`height`、safe area 和键盘影响，**不是**物理像素或 `UIScreen.main.bounds`。
2. iOS 27.1+：查询 active Reserved Regions（division、camera 等），区分 active / inactive；全展开时 division 可能不再 active。
3. 若 active division 实际切开内容，则按系统报告的 frame/可用区域确定两侧或上下布局；两侧至少附加 16–24pt 内容留白（可调到 20–32pt）。
4. 若区域宽度/高度不足承载完整操作，退回单主区域 + 系统 sheet / 导航；不强迫双栏。
5. 没有 active division 时按宽高联合决策；高度过矮优先紧凑模式。
6. 采用滞回或稳定的判定策略，避免边界尺寸不停在单栏与双栏间闪动。

**项目初始阈值（非官方硬编码尺寸，历史目标规范）**：`height < 470pt` → 紧凑横屏；`width < 680pt` → 单列；`width >= 820pt && height >= 520pt` → 可双栏；`680...820pt` → 中间布局；有 active hinge 的规则优先级更高。

**当前实现注记**：`ConnectionsHomeLayout` 以可用宽 < 520pt 或可用高 < 480pt 判为 compact；普通 split 最小可用宽 520pt；820pt 是 regular 内容最大宽度，不是双栏门槛。有 active division 时仍优先按 reserved region 分栏。

### 5.3 iOS 27.1 API 约束

- Apple 文档确认 SwiftUI `ReservedRegion` / 几何查询，以及 `onHingeChange(isEnabled:_:)` / `DeviceHingeContext` 可用于 iPhone Duo；与 UIKit 对应 API 相关。
- **开发者必须在实际 Xcode SDK 编译器中查阅精确方法签名和 availability**；不得把旧版设计说明中的伪代码当作 SDK 调用。
- 为较旧 iOS 保留 `GeometryReader` + Safe Area 的普通布局回退；不得因设备不支持折痕 API 而无法启动普通 iPhone。
- `onHingeChange` 只驱动模式切换/反馈，**不能把角度映射为任意折痕 x 坐标**；坐标一律取 reserved region。

### 5.4 半折叠区域的交互原则

- **左侧：** 已保存连接列表、选中态、可滚动，不在连接数多时用巨大 Logo 占掉半屏。
- **右侧：** 选中连接详情、地址、打开按钮、编辑/更多；任何按钮不跨折痕。
- 右侧过窄时主按钮单独一行，次级操作下沉或进菜单。
- 菜单和删除确认优先系统 presentation；真实设备确认不跨遮挡区。
- 折痕由竖直转水平时优雅降级（P0 必须操作可达；P1 可实现上摘要下操作的 tabletop 优化）。

### 5.5 动态状态保持

- 折叠 → 展开 → 外屏 → 分屏过程中 `selectedProfileID`、滚动位置和原生表单未保存输入尽量保留。
- 如果正在 DSH Web：不重新创建 WKWebView，不再次发起 `load`，不重设 website data store。
- 正在删除确认时保持删除目标 ID 不变，窗口变化不允许误删另一个连接。
- 适应软键盘位置和系统 reserved regions，保证弹出键盘后 URL、Token 与主要按钮仍可访问。

**DoD / Gate 5：** 五种形态都有真实截图；半折叠演示录屏；输入法、横竖屏、展开/折叠、系统状态区、动态字体测试通过；无折痕遮挡及意外 WebView 刷新。

---

## 阶段 6：原生兼容、无障碍、视觉质量（P0/P1）

### 6.1 WebKit 原生能力（P0）

- 文件选择：文件选择器可从系统 Files 读取、正确回传网页，并支持取消。
- 下载：网页触发下载后，由系统保存/分享流程明确处理；不能默默丢失文件或默认随意写入照片库。
- 外部 URL：仅受信任的 DSH 地址在内部 WebView；非 DSH 域名走系统浏览器或 SFSafariViewController（依据现有导航规则）。
- 新窗口 `window.open`：确保不出现点击无反应或空白页。
- 页面后退：Web 历史先回退、然后回连接主页，避免误退出正在运行的 Agent；具体以既有产品返回交互为准。
- 麦克风/摄像头/剪贴板：仅在需要时由系统授权，限制可信来源；不预先申请无关权限。

### 6.2 iOS 原生视觉与交互（P0）

- 页面使用系统动态背景、语义颜色；强调色：浅色 `#4176E6`、深色参考 `#7AAAFF`。
- Toolbar、Menu 可采用系统 Liquid Glass；卡片背景不要泛滥玻璃效果，以免文字难读。
- 字号优先系统 Text Style / Dynamic Type，不用固定缩放把信息塞进去。
- 支持 Reduce Motion / Reduce Transparency / 深色模式 / VoiceOver。
- VoiceOver 能读清「NAS，默认，HTTPS，打开」以及独立的“NAS 的更多操作”。
- 删除和“重新鉴权”使用清晰语义，不把 destructive 动作显示为普通蓝色链接。

### 6.3 边界状态（P0）

- URL 错误、证书失败、网络不可达、VPN 未连、Tailscale 未接入、Cookie 过期、网页要求重新登录、WebContent 进程被杀，均提供可恢复路径。
- 未联网不等于服务端已删除；不能自动清空凭据。
- 即使连不上，也能离线查看和编辑已保存连接。

**DoD / Gate 6：** 登录、上传、下载、返回、外链、权限、错误恢复通过；深浅色和无障碍测试通过；无严重隐私风险或自动放行未知证书。

---

## 阶段 7：测试自动化与性能基线（P0）

### 7.1 分层测试

**Unit**：Profile 识别与排序、设置默认、删除 ID 幂等、URL 净化、完整启动 URL parser 回归、Keychain 模拟仓库、布局 Resolver 边界和安全降级。

**Integration**：Profile 编辑保存后首页更新；切换连接 Cookie 不串；UI 前后台返回；远程 DSH 登录态与 Token 处理；下载/上传回调。

**UI / 真实设备**：0/1/3/10 个连接、显示较长地址、动态字体、深浅色；五种 Duo 核心模式和真正的折叠动态过程。

### 7.2 构建与自动化命令

```bash
# 示例，仅在实际工程和设备目标确定后替换变量
xcodebuild -project <YourProject>.xcodeproj \
  -scheme <YourScheme> -configuration Debug \
  -destination 'platform=iOS Simulator,name=<Simulator Name>' \
  build CODE_SIGNING_ALLOWED=NO

xcodebuild -project <YourProject>.xcodeproj \
  -scheme <YourScheme> \
  -destination 'platform=iOS Simulator,name=<Simulator Name>' \
  test CODE_SIGNING_ALLOWED=NO

# 仅供审查签名后的分发/归档配置，正式归档请使用实际团队配置
xcodebuild -project <YourProject>.xcodeproj \
  -scheme <YourScheme> -configuration Release \
  -archivePath ./build/dshapp.xcarchive archive
```

如使用 Workspace，请全部改为 `-workspace <Name>.xcworkspace`。未验证存在的 Scheme、Destination 不应写死进 CI。

### 7.3 建议性能指标（目标值，非 Apple 官方标准）

- 连接主页在典型测试数据（10 条）下滚动无明显卡顿。
- 0 → 1、1 → N、设默认、选择详情过程无明显全屏闪烁。
- 普通窗口形态切换：不多次触发 WebKit load，不中断既有任务；以 navigation 计数日志证明。
- App 重启后：已保存 Profile、默认项、应保留的认证信息均按原规则恢复。
- 没有重复网络轮询或后台无限占用；系统可能终止进程时应有可恢复机制。

**DoD / Gate 7：** 自动化测试及 `qa/TEST-MATRIX.csv` P0 均 PASS 或有签字认可的特定设备 N/A；无 P0 崩溃/数据丢失/敏感信息泄漏。

---

## 阶段 8：预发布、安全审核、交付回滚（P0）

### 8.1 交付前审核

- 代码 Review：危险 API、ATS 例外、凭据处理、WebKit Origin 限制、并发读写、强制刷新是否合规。
- 多设备截图：普通 iPhone / Duo 五种形态至少各 1 套浅色与深色关键页面；测试截图不包含真实 Token。
- 录屏：从外屏 → 展开 → 半折叠 → 再展开，选中连接与 Web 会话稳定；输入键盘并折叠时主要操作仍可触达。
- 崩溃/诊断：敏感信息已过滤；测试分支不含明文密码或签名证书。
- 发布：确认 App Store 最低功能要求、隐私声明、外部站点内容处理以及实际需要的 Info.plist 使用说明。

### 8.2 发布流程

1. 冻结 release candidate 与依赖版本，生成变更日志。
2. 构建 Release，检查签名/Capabilities/Info.plist；完成 Archive。
3. TestFlight 内测，至少覆盖“存量用户升级”（保留 Profile 与 Web Cookie）和“全新安装”。
4. 收集崩溃、打开率、权限失败、登录回归等指标；**默认不上传域名、Token、敏感 URL 明文**。
5. 发布或灰度分发，保留上一个稳定 build 和可快速回退的 feature flag。

### 8.3 回滚要求

- UI 新主页可通过 feature flag 临时切回旧连接列表；**不要因回滚删除或迁移回退用户凭据**。
- 数据 schema 升级必须有前向兼容/迁移预案；若迁移无法撤销，发布前先确保旧版仍可安全读取或制定明确恢复策略。
- 若 Duo 专用布局出现重大问题，可暂时关闭 Duo 的定制 hinge 分栏，回退为标准宽高自适应单列/双栏，同时保留完整连接与 Web 功能。
- 记录导致回滚的机型、iOS、Xcode/SDK、折叠姿态和最小复现步骤。

**DoD / Gate 8：** 已提交完整交付包、自动化和人工测试、真机录屏、风险清单、Release Archive、TestFlight 安装说明和回滚方案；项目负责人签字验收。

---

## 附录 A：开发任务依赖顺序（适合转为 Issue）

```text
A0 工程基线与风险审计
  ├─ A1 数据契约确认 / Profile / Keychain / URL Parser
  │    └─ A2 WebSessionCoordinator + WKWebView 生命周期回归
  │          ├─ A3 单列连接主页 + 空态/默认卡/普通卡
  │          │    └─ A4 菜单、编辑、设默认、删除和状态错误
  │          └─ A5 真实网络方式与原生能力检查
  ├─ A6 宽高联合布局 Resolver
  │    └─ A7 Duo Reserved Region + 半折叠 + 动态恢复
  ├─ A8 深浅色 / 动态字体 / VoiceOver
  ├─ A9 测试矩阵 / 性能 / 安全回归
  └─ A10 发布验收 / 回滚 / TestFlight
```

建议 PR 分批提交：① 基线 + tests，② Domain/Repository，③ 单列主页，④ 分栏与 Duo，⑤ 原生适配，⑥ QA/发布。避免一个巨型 PR 混合 UI、认证和系统 API 变化。

## 附录 B：每个 PR 的完成条件（Definition of Done）

- [ ] 描述本 PR 只解决哪个阶段 / Issue；列出不改的区域。
- [ ] 有可复现的前后截图或视频（必要时）。
- [ ] 新增或修改的业务规则有 Unit/Integration 测试。
- [ ] 在可用设备和模拟器上构建成功。
- [ ] 新布局不出现裁切、遮挡、错触、状态闪烁。
- [ ] 性能无明显退化；滚动和折叠不触发重复 WebView load。
- [ ] 无 Token、Cookie、完整带敏感 query URL 泄漏。
- [ ] 更新 `qa/TEST-MATRIX.csv` 的执行状态并附证据。
- [ ] 有简单回滚策略；不含影响现有用户数据的隐式迁移。

## 附录 C：需在项目中核实的开放问题

1. 当前工程支持的最低 iOS 版本、实际 Xcode 版本、目标发布渠道？
2. 当前 WKWebView 使用默认 store 还是已有 profile data store？是否需要单独 Cookie 迁移？
3. 完整启动 URL 的 Token 在当前版本到底是一次性还是可持久使用？它在 Web 登录时如何消耗？
4. 当前是否真正支持多 Scene？如果不支持，P0 不必为了 Duo 强行引入多 Scene，但需要预留扩展点。
5. 私有网络 HTTP 是否是必须功能？如果是，哪些 URL 类型可纳入可信范围？
6. App 中 Web 上传、下载、相机、麦克风、剪贴板是否有实际业务场景？仅实现需要的权限，不要一股脑申请。
7. Duo 真机、系统版本、外屏/内屏/半折叠测试资源是否齐备？无法覆盖时该用哪种模拟器和谁负责最终真机验收？

---

## 官方参考（事实以发布当日 Apple 文档与 SDK 为准）

- [Designing for iPhone Duo](https://developer.apple.com/design/human-interface-guidelines/designing-for-iphone-duo)
- [Prepare your app for iPhone Duo](https://developer.apple.com/iphone-duo/prepare/)
- [SwiftUI ReservedRegion](https://developer.apple.com/documentation/swiftui/reservedregion)
- [Apple Tech Talk: Strike a pose with adaptive layouts](https://developer.apple.com/videos/play/tech-talks/111463/)
- [WKWebsiteDataStore](https://developer.apple.com/documentation/webkit/wkwebsitedatastore)
- [WKWebsiteDataStore.init(forIdentifier:)](https://developer.apple.com/documentation/webkit/wkwebsitedatastore/init%28foridentifier%3A%29)
- [WKNavigationDelegate web content process termination](https://developer.apple.com/documentation/webkit/wknavigationdelegate/webviewwebcontentprocessdidterminate%28_%3A%29)
- [App Transport Security](https://developer.apple.com/documentation/bundleresources/information-property-list/nsapptransportsecurity)
- [Local Network Privacy 技术说明](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)
- [Adopting Liquid Glass](https://developer.apple.com/documentation/technologyoverviews/adopting-liquid-glass)

> 注意：部分 Duo 新 API 的精确签名和 availability 应在项目选定的 iOS 27.1+ SDK 通过编译器与官方头文件再次验证。本文只列出能力与约束，不把设计期接口示例当作可直接编译的完整实现。
