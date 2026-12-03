# DSH Connect iOS · 连接主页完整设计与开发规范 v2.1（品牌统一版）

> 本版修订：2026-11-22；v2.1 相对 v2.0 仅统一产品命名与 Agent 交付方式；原设计及技术契约保留。
> 初版日期：2026-11-21　｜　定位：可执行的产品、视觉、交互与折叠屏适配规范。

**重点**：已保存连接主页（Connections Home）、默认连接/普通连接卡、内屏主从分栏、Duo 折痕处理、WebView/鉴权零回归。

**命名约定**：正式产品名称为 **DSH Connect**。独立出现的“DSH”与“DeepSeek Harness”指所连接的服务或既有 Logo。文档内的 `DSH Web`、API、Token、Cookie、URL 示例不是需要改名的产品名称。不得为了重命名修改已有 Bundle Identifier、Scheme、数据库 Key 或 Keychain Service；须先审计影响并提交单独变更。

---

# DSH Connect iOS — 连接主页设计与开发交付包 v2.0

**交付对象**：iOS 设计/开发人员、Claude Code、Codex 等编码 Agent  
**项目范围**：替换当前「连接」列表页面，不修改 DSH Web 原有页面，不重构鉴权/连接协议。  
**基准**：用户确认的「卡片式连接主页（普通 iPhone）+ 主从分栏（宽屏 / iPhone Duo）」样式方向。  
**版本优先级**：本包 v2.0 的「连接列表页」规范高于之前 v1.x 对此页面的描述；之前添加/编辑连接页面规范仍生效，除非本文明确覆盖。

## 先看这些文件（按顺序）

1. `spec/01-VISUAL-AND-IA.md` — 视觉体系、信息架构、所有组件的尺寸和内容规则。
2. `spec/02-INTERACTION-AND-STATES.md` — 点击、长按、菜单、删除、默认、登录、异常与状态机。
3. `spec/03-IPHONE-DUO-ADAPTIVE.md` — 五种屏幕形态、折叠屏特殊布局、场景恢复、键盘和安全区域。
4. `spec/04-IMPLEMENTATION.md` — SwiftUI 模块分层、数据结构与代码组织、最小侵入改造建议。
5. `qa/05-ACCEPTANCE-PLAN.md` — P0 / P1 验收清单、截图矩阵、动态测试和开发任务拆分。
6. `tokens/design-tokens.json` — 推荐设计 Token（均为建议值、单位 pt）。
7. `prototype/index.html` — 无网络依赖、浏览器打开的交互式样式原型（便于与实机 UI 对照；不是产品源码）。
8. `prototype/preview-phone.png` 提供使用示例数据的手机端布局预览。

## 核心不变量（不得破坏）

- 原版 DSH Web 作为业务入口：不注入大面积 CSS/JS，不重写 Agent UI/API，不增加要求服务端插件的依赖。
- 已保存连接的 URL、可选 Token、完整启动 URL 解析、Keychain 凭据、Cookie 及 WKWebView 会话仍使用现有工程的持久化方案；新增 UI 不得私自修改这些协议和数据结构。
- 支持 HTTPS 直连、Tailscale、已启用的系统 VPN；连接方式是元数据，不是强行切换底层 VPN 的开关。**当前实现注记**：iOS 已有 Tailscale 快捷指令接入与 WireGuard Packet Tunnel 扩展，本设计文档不据此宣称真实隧道/真实 DSH 验收通过。
- 绝不对未经探测的主机直接标记「在线」；展示的连接状态必须和可证明的数据来源相匹配。
- 不暴露完整令牌、一次性登录链接或包含敏感 query 的 URL。
- 响应式逻辑 **宽度 + 高度 + 可用区域（含折痕 / 摄像头）** 联合计算。
- iPhone Duo 半折叠布局按 reserved region 划分；不要屏幕宽度 / 2，也不要通过铰链角度手算 x 坐标。
- 多屏切换时不能因为首页布局重建而中断正在运行的 WKWebView 会话。

## 交付验收条件

开发方应提供：
1. 5 种形态 × 浅色/深色截图，至少包含 0/1/多连接状态的代表截图；
2. Duo 部分折叠、展开、旋转、键盘弹出/收起、前后台切换的录屏；
3. 真实功能演示（打开、编辑、设默认、删除、认证失效和恢复）；
4. `qa/05-ACCEPTANCE-PLAN.md` 的执行结果，标出 PASS / FAIL / N/A；
5. 修改文件列表、未完成事项、可复现问题及测试系统/Xcode 版本。

## 已确认的 Apple 资料（需要以实际 SDK API availability 为准）

- iPhone Duo 设计指南：https://developer.apple.com/design/human-interface-guidelines/designing-for-iphone-duo
- Duo 自适应/Reserved Region：https://developer.apple.com/cn/videos/play/tech-talks/111463/
- Duo 多窗口/铰链观测：https://developer.apple.com/cn/videos/play/tech-talks/111464/
- Duo 适配准备：https://developer.apple.com/iphone-duo/prepare/
- SwiftUI 布局：https://developer.apple.com/design/human-interface-guidelines/layout
- Liquid Glass：https://developer.apple.com/documentation/technologyoverviews/adopting-liquid-glass
- WebKit 网站数据隔离：https://developer.apple.com/documentation/webkit/wkwebsitedatastore

> 注意：本文件是产品和设计约束，不宣称所有示例代码可以直接原样编译。折叠专属 API 需用目标 iOS SDK 校验命名、availability，并为较旧 iOS 保留窗口尺寸驱动的安全降级。


---

# 01 — 连接主页：信息架构、视觉与组件详细规范

## 1. 产品定义与这次改造的目的

这一页是 **Connections Home / Workspace Launcher**，不是「连接设置表单」。核心任务是：**找到连接、确认目标、迅速进入 DSH Web**。管理配置是次要任务。

目标：
- 1 个连接：用户一眼看到「NAS」并能一次点击打开，页面不出现无意义的「其他连接」空标题。
- 2–10 个连接：默认连接优先，其余连接易于识别；不把「编辑 / 设默认 / 删除」铺成一排。
- 多连接：可快速找到目标；列表滚动流畅。搜索为 P1，达到 8 条以上时建议浮现搜索入口。
- Duo 内屏：把宽度变成信息与操作效率，而非把单列卡片拉伸到全屏。

禁止：复用老页面中展开所有管理动作的 `Form`/`List` 样式、右侧竖直「+ / 设置」悬浮胶囊、连接卡片全屏拉宽、整块大 Logo 主导首页、每条连接都显示红色删除按钮。

## 2. 页面信息架构（由上到下）

### A 顶部导航
- 左：标题「连接」。标准系统大标题（足够高度时）；矮窗口压为 inline。
- 右：设置 `gearshape`（次要）、新增 `plus`（主要）。所有图标统一 SF Symbols 与系统工具栏风格。
- 顶部可选轻副标题「已保存的 DSH 工作空间」，当高度小于 600pt 时直接隐藏。
- 不能再次在右侧挂一个纵向工具条；避免与 Duo 系统侧边控件重叠。

### B 默认连接（有则呈现）
- 单列模式：默认连接独立高优先级卡片。无默认则按最近成功打开排序并可提示设默认，但不可隐式设置默认。
- 卡片主要内容：DSH 小标识、连接名、精简地址、明确「默认」标签、连接方式、最近成功打开时间（若有）。
- 主操作：「打开」，点击名称/卡片主区域同样可打开；次要 `ellipsis` 弹出菜单。
- **注意**：历史时间不能伪装为「在线」，没有可靠检测不要画绿色在线灯。
- 标题 `NAS` 需在卡片左上区域可见，不能被巨大的 DSH Logo 顶下去；Logo 比名称更小。

### C 其他连接（有其他连接才出现）
- 每项包含：小图标（32–44pt）、名称、地址（去掉 URL 上的 token/query/fragment）、辅助状态（连接方式/上次打开/需要重新鉴权）、末端「更多」或箭头。
- 小屏推荐紧凑卡片列表；每项高度 88–112pt，避免一个连接占据屏幕三分之一。
- 连接列表卡片之间约 10–12pt，不能给每项过度加厚白色容器。

### D 大屏详情区（主从分栏模式）
- 左边是**选择目标**的列表（不是一排可展开设置项）。
- 右边是**当前选中目标**的详情与操作，包括标题/安全截断后的地址/默认标签/连接方式/最近使用/动作。
- 有默认连接时首次选中默认；否则选中最近使用；若 0 连接显示引导页。
- 右详情优先展示「打开」；编辑次之。当前连接已经是默认时，不能仍展示「设为默认」。
- 删除仅在菜单或详情最下部危险区，不能与主按钮争夺视觉权重。

### E 全局空状态
- 0 连接：系统风格中号 `terminal` 或品牌标识，主标题「还没有连接」，说明「添加一个 DSH Web 地址，即可访问你的远程工作空间」，按钮「添加连接」。
- 无需展示空的卡片/占位「其他连接」标题；无效默认值不会显示为真实资源。

## 3. 统一设计 Token（逻辑 pt）

> Token 是工程建议值，不是苹果强制固定值。系统大字体、窗口变窄、较大触控目标要求可以覆盖。见 `tokens/design-tokens.json`。

| 类别 | 参数 | 默认 |
|---|---|---|
| 页面 | 最小左右边距 | 16pt，常规 20pt，大屏 24–32pt |
| 页面 | 顶部分组间距 | 16–20pt |
| 页面 | 分组标题与第一卡间距 | 10–12pt |
| 页面 | 连接卡间距 | 10–12pt |
| 单列卡片 | 圆角 | 18–20pt |
| 单列卡片 | 内边距 | 16pt |
| 单列卡片 | 默认连接推荐高度 | 156–184pt（内容自适应） |
| 单列卡片 | 普通连接推荐最小高度 | 92pt |
| 双栏 | 左导航列宽 | 280–360pt（可用宽不足时收缩） |
| 双栏 | 右侧内容推荐宽 | 400–560pt（多余空间作为自然留白） |
| 双栏 | 列间距 | 16–24pt；折痕两边另留安全边距 |
| 按钮 | 主操作最小高度 | 46–50pt |
| 触控 | 交互热区 | 不小于 44×44pt（视觉可更小） |
| 标题 | 页面 Large Title | 系统 `.largeTitle`，跟随动态字体 |
| 标题 | 默认连接名称 | 20–22pt Semibold，动态字体适配 |
| 标题 | 其他连接名称 | 17–18pt Semibold |
| 字体 | 地址 | 13–14pt Regular，单行省略 |
| 字体 | 元数据 | 12–13pt，Dynamic Type 可换行 |
| 标签 | Chip 高度 | 24–26pt |
| 图标 | 行图标底座 | 40–44pt |
| 动画 | 状态/选中 | 0.16–0.24s，遵守 Reduce Motion |

## 4. 颜色与材质

### 浅色
- 页面：系统 `Color(uiColor: .systemGroupedBackground)`，而不是硬编码浅灰。
- 卡片：`secondarySystemGroupedBackground` 或等价系统 surface。
- 主要文字：`.primary`；辅助文字：`.secondary`；分隔线：系统 `.separator` 低透明度。
- 品牌蓝（DSH 浅色主题）：`#4176E6`。用于主按钮、选中高亮和少数关键标记。
- 禁用控件：系统语义 disabled 样式，文字仍可辨；禁止极浅蓝底配白字。

### 深色
- 页面：系统暗色 grouped background。
- 卡片：系统暗色次级 surface，不硬编码纯黑块。
- 品牌高亮：`#7AAAFF`（此前确认的 DSH 深色主题色），实际对比度需测试。
- 右侧选中列表项可以用品牌色 8–12% 不透明度的材质，文字仍用主色。

### Liquid Glass
- 使用系统 `Toolbar` / `Menu` / `popover` 等最新平台控件自带的材质感。
- **连接卡、地址、详细信息是内容层**：保持可读的实色或语义系统材质，不叠加厚重毛玻璃。
- 不在 Logo 后制造发光、高饱和蓝紫流线或大面积渐变；不套多层带阴影边框。
- Reduce Transparency 时内容仍应清晰；旧版系统自动降级为系统背景。

## 5. Logo 与图形规范

- 使用已有 `>DSH` 品牌图形，保留蓝色 `>_` 与字母结构。
- **列表每项 Logo 小**，不大于 40pt，名称应更显眼；默认卡可放大到 48–64pt，但不压住文字。
- 大屏右侧详情区允许一张稍大的品牌图（≤72pt 高），用于确认连接归属，不是装饰性的海报。
- 图标可以放在浅蓝色低饱和底板内；不能再引入外包裹边框影响原 Logo 风格。
- SF Symbols 只能作为功能图标，不要用变形/不兼容字形当品牌 Logo。

## 6. 卡片结构与细节

### 默认连接卡（单列）
- 上排：左侧「默认」标签 + 连接名/Logo，右侧 `ellipsis.circle` 或 `ellipsis` 菜单按钮。
- 中排：主连接名 20–22pt；地址 1 行、超长中间/尾部省略，允许点长按复制**净化后的显示 URL**。
- 底排：左边辅助状态（HTTPS/Tailscale/VPN、最近成功打开），右边主按钮「打开」。
- 如果窄到放不下：标签和时间下沉换行；不能让「打开」覆盖地址或名称。
- 「默认连接」与「最近成功使用」不是同一概念，标签须明确。

### 普通连接卡
- 左：40pt Logo 识别区。
- 中：名称、脱敏地址、摘要，优先占可用宽。
- 右：44pt 热区的更多操作；若整卡点按直接打开，不能用第二个图标暗示同一动作（避免“箭头”和“...”同时混乱）。
- 连接失败后只显示有限状态：`需要登录`、`最近连接失败`、`需启动 VPN` 等**能够明确识别**的状态。网络测试未进行时显示 `未检测` 或不显示。

### 双栏选中行
- 高度 72–88pt；选中有轻背景、左侧细蓝高亮线可选、无强阴影。
- 名称优先，辅助行显示地址或者连接方式；头像不要强占 20% 列宽。
- 默认标记仅 1 个 chip/星形，不重复展示「默认连接」「默认」「已设默认」。

### 右侧详情面板
- 顶部：小 Logo + 名称 + 右上更多菜单。
- 详情：安全净化后的完整地址（2 行内，后续可复制）、连接方式、默认与否、最近成功打开时间。
- 操作：主按钮「打开」，次按钮「编辑」；「设为默认」仅在非默认情况下提供，推荐收在更多菜单/次级链接。
- 危险操作：`删除连接` 作为破坏性菜单项；仅在详情页底部允许独立危险区，但默认不持续高亮。
- 不展示并无可靠来源的响应时延、在线率、连接质量。

## 7. 动作层级与交互反馈

- 主操作（全页只有一个焦点）：打开默认连接 / 打开已选中连接。
- 次级动作：新增连接、编辑、设默认、复制地址。
- 危险动作：删除连接，显式系统确认对话框。
- 标准列表支持系统 VoiceOver、可选择性支持 contextMenu；**滑动动作 P1**，不可作为唯一管理入口。
- 正在打开：按钮出现小号 `ProgressView`、禁用重复点击，不阻塞全部列表滚动。
- 长地址：视觉截断，内容可访问性读完整 **安全净化后的地址**；不要滚动跑马灯。
- 系统触控反馈轻量（选中可选择 `sensoryFeedback`）；不能频繁震动。

## 8. 一条与参考样式稿有关的重要纠错

`prototype/preview-phone.png` 可用于参考信息层级。实现时按本规范排版，重点检查普通 iPhone 默认卡的文字与按钮间距、右侧详情按钮的触控区域及 SF Symbol。所有组件应优先采用原生 SwiftUI 语义控件。

## 9. 一连接与多连接的内容规则

| 数据情况 | 页面行为 |
|---|---|
| 0 个 | 空状态 + 唯一「添加连接」按钮 |
| 1 个、为默认 | 只显示一张默认卡；不出现「其他连接」空区 |
| 1 个、非默认 | 显示一张普通连接卡；可通过菜单设为默认 |
| 2–7 个 | 默认卡 + 其他连接列表；不强行显示搜索框 |
| ≥8 个 | 搜索入口与紧凑行（P1），排序仍保持可预测 |
| 当前选中被删除 | 选默认，否则选最近使用，否则进入空状态 |
| 重复名称 | 名称下显示完整净化后的 host:port 以区别 |
| URL 无效但历史配置存在 | 显示配置且可编辑，不要悄悄删除 |

## 10. 文案规范

| 场景 | 文案 |
|---|---|
| 页面标题 | 连接 |
| 页面说明（可选） | 已保存的 DSH 工作空间 |
| 快捷动作 | 打开 |
| 新增 | 添加连接 |
| 修改 | 编辑连接 |
| 认证过期 | 需要重新登录 |
| 主动检查失败 | 无法连接到服务器 |
| 隧道未连通 | 请检查 Tailscale 或系统 VPN |
| 删除标题 | 删除“NAS”？ |
| 删除说明 | 这会移除设备上保存的连接配置，远程 DSH 服务不会被删除。 |
| 默认标记 | 默认 |
| 最近使用 | 上次打开：今天 22:41（来自真实记录） |

**禁止**把「最近打开」冒充「服务器在线」，或者把输入时的一次性 Token 文案重复显示在主页。


---

# 02 — 交互规则、状态机、异常和安全边界

## 1. 核心交互：清晰、可预测、可恢复

**请严格区分「打开连接」「选中连接」「管理连接」三种动作。** 不同窗口可有不同展示，但每一种动作都必须在界面中有显式入口。

### 紧凑单列（普通 iPhone、Duo 外屏）
- **点击卡片主体**：打开该连接（进入 WKWebView）。
- **点击右上更多**：打开本卡操作菜单，不进入网页。
- **默认卡的「打开」按钮**：同主体点击，确保能发现最主要任务；禁止冒泡触发两次。
- **长按卡片**：可选系统 Context Menu（P1），不能替代可见的 `...` 菜单。
- **点击右上 `+`**：添加连接页面（复用现有 UI 和逻辑）。
- **点击设置按钮**：App 原生设置页；不要把 DSH Web 内的设置和 App 设置混为一谈。

### 宽窗口主从分栏（Duo 内屏展开/半折叠）
- **点击左列表行主体**：仅改变右侧当前选中项；不立即启动 Web。选中行明显高亮。
- **快速打开入口**：右详情主按钮「打开」；左行末端可加独立 `arrow.up.right.square` 热区作为 P1 快捷打开（如果空间足够）。
- **左行的 `...`**：连接管理菜单（P1），保留右详情菜单作为 P0。
- **首次默认选中**：默认连接，否则最近成功使用，若无则第一条。
- **双击行**：不作为必需手势；不能依赖它打开连接。
- **从宽布局变窄**：选中项保留为页面状态，但 UI 回到单列；不能突然打开连接。
- **从窄布局变宽**：若还没有选中项，按默认/最近使用策略选中；不启动 WKWebView。

> 原则：紧凑布局优先最少步骤；宽布局优先主从信息展示。两种行为都要在界面可理解，而不是隐式手势。若产品最终要求“所有尺寸点卡片均直接打开”，应统一修改此交互约定，并在宽屏另加显式详情按钮，不得混合不可解释的行为。

## 2. `...` 菜单顺序、图标、边界

1. `打开` — `arrow.up.right.square`
2. `编辑 / 重新绑定` — `pencil`（进入既有编辑页，原 URL 和 Token 保持）
3. `设为默认` — `star`（只对非默认项显示）
4. `复制地址` — `doc.on.doc`（复制净化后的 base URL，不含 query token）
5. 分隔
6. `删除连接` — `trash`，destructive

**如果当前已是默认**：菜单显示 `已是默认`（disabled）或直接不显示设默认；不显示能重复设默认的按钮。若工程已有「取消默认」能力且数据模型允许无默认，可在菜单中显示「取消默认」，否则不增加。

## 3. 状态机

### 数据状态（ConnectionProfile）
- `saved`：配置已持久化。
- `default`：布尔，0 或 1 个默认；多个默认数据需修复不变式但不可删除资料。
- `lastOpenedAt`：用户最近成功进入该 DSH Web 的时间；仅当确定导航成功才更新。
- `lastOpenError`：上次尝试打开失败的概述（可选）；下一次成功需清除。
- `authHint`：`unknown` / `needsLogin` / `authenticatedObserved`，仅有可信证据才能标记最后一种；不要用 Cookie 存在就断言登录有效。
- `connectionMethod`：`direct` / `tailscale` / `vpn` / `auto`，用于提示；**当前实现**中 Tailscale/WireGuard 有显式连接/探测操作，但这些状态字段仍不是“已联网”的证明。

### UI 状态（每个 scene 单独）
- `idle`
- `selecting(profileID)`
- `opening(profileID)`
- `presentingWeb(profileID)`
- `editing(profileID)`
- `showingError(profileID, category)`
- `confirmingDelete(profileID)`

状态迁移约束：
- `idle/selecting` → `opening`：检查本地 URL 安全解析，绑定正确 WebKit profile；只允许一次打开流程。
- `opening` → `presentingWeb`：网页开始可交互（按现有页面成功判定方式）；不要把网络 TCP 可达当作“鉴权完成”。
- `opening` → `showingError`：TLS、DNS、连接拒绝、请求超时、VPN 不可达等；提供重试、编辑、复制地址。
- `presentingWeb` → `selecting`/`idle`：用户从 Web 返回到连接主页，保留会话；未要求清除 Cookie。
- `confirmingDelete` → `idle/selecting`：确认后才删；取消不更改数据。

## 4. 状态反馈与提示类型

| 场景 | 视觉 | 动作 |
|---|---|---|
| 未做可达性检测 | 不显示在线/离线灯；可显示「上次打开」 | 正常打开 |
| URL 格式无效 | 卡片保留，显示简短警示 | 编辑 |
| 网络暂不可达 | 小字「最近打开失败」或错误状态 | 重试 / 编辑 |
| Tailscale 未通 | `需检查 Tailscale`，不要宣称 SDK 已连接 | 引导用户检查系统 Tailscale |
| 系统 VPN 未连接 | `请检查系统 VPN`，不要自动启动 VPN | 重试 |
| Web DSH 返回登录页 | 正常进入 WebKit 原有登录页面 | 不弹原生 Token 登录浮层 |
| 证书不受信任 | 清晰错误说明 | 不提供“一键忽略所有证书错误” |
| Web 进程被系统回收 | 稳定错误页，提示重新加载 | 恢复 profile 并重新进入 |
| 删除默认连接 | 删除前二次确认 | 自动选新默认与否遵循现有业务规则，不暗中修改 |

### 可达性（可选 P1）
- 网络探测必须可取消、短超时、有隐私边界；不得每秒轮询。
- `HEAD /` 失败不代表 DSH 不可用（代理、鉴权、方法限制可能造成 4xx/5xx）。除非有已验证协议，不提供绝对「在线」状态。
- 不要发出包含一次性 Token 的预探测 URL。

## 5. 新增连接 / 编辑连接不重写

- 新增复用之前的「添加连接」页面。新页面设计仍然在旧规范中，以兼容为先。
- 编辑应正确预填普通 URL、连接名和其他非敏感项；敏感 Token 按既有 Keychain 方案取用，输入框默认遮掩。
- 保存返回主页后：列表插入/更新并执行最小视图刷新，不重建当前 WebView。
- 完整启动 URL 粘贴解析：调用既有 parser；一次性认证串必须在持久化前净化，除非已有严格的安全设计明确处理。
- 用户只保存地址不填写 Token 时允许保存；进入 WebView 时由 DSH Web 原流程决定认证。

## 6. 设置默认

- 操作后立即更新 `defaultConnectionID` 和 UI；同一时刻最多 1 个默认。
- 默认卡应移动到第一条，其他连接顺序保持稳定，建议轻微动画而非整个页面闪烁。
- 若有原来默认，移除原默认标记；双 Scene 同时操作必须由 Repository 保证一致性。
- 所有持久化失败应明确提示并回滚 UI，不能只改表面状态。

## 7. 删除流程

从 `... → 删除连接`：

**标题**：「删除“NAS”？ 」  
**正文**：「这只会删除此设备保存的连接配置，不会删除远程 DSH 服务。你可以稍后重新添加。」  
**操作**：「取消」 / 「删除连接」（红色 destructive）

要求：
- 删除请求幂等（重复点击不能引发崩溃）。
- 清除本地配置和属于该 profile 的 Keychain 凭据；网站数据的删除策略必须与产品已有行为一致。
- 如果 WebKit 数据存储已按 profile 隔离：提供「同时清除本连接的登录数据」开关（P1），须知道它会导致重新登录；删除之前不能误清除其他连接 Cookie。
- 若当前该 profile 的 WebView 仍在运行，先给出明确影响提示，再按现有生命周期清理，不能强制杀死其他 profile 的 WebView。
- 删除当前主从选中项时，按默认/最近/首项策略选择新项目。
- 必须处理删除仅有一个连接后的空状态。

## 8. 复制、分享、隐私

- `复制地址`：仅复制 `scheme://host[:port]/safePath` 的净化版本；不含 `token`、`auth`、`code`、fragment 或其他敏感 query。对未知参数保守处理（默认移除所有 query）。
- 文案显示只保留必要域名/端口/安全路径；不显示含有敏感参数的 URL。
- 应用切换器快照：若当前处于包含 Token 的编辑界面，可按项目现有隐私方案遮挡敏感区域；主页不得包含 Token。
- 不在 OSLog/错误报告里写原始令牌、完整带参数 URL、Cookie 或 Authorization Header。

## 9. 页面导航与返回

- 单列：主页 → 添加/编辑 → 返回主页；主页 → WebView → 返回主页。
- 双栏：主页（选中行）→ WebView → 关闭返回时，恢复选中行和滚动位置。
- Duo 内外屏切换后：如当前显示的是连接主页，恢复滚动和选中；如当前显示 WebView，保留现有 WebView/会话并只重新布局容器。
- 不在 `onAppear` 每次都请求加载 URL；避免布局切换时触发 `WKWebView.load`。

## 10. 动画与可访问性

- 选择连接高亮变化 160–220ms；卡片按压轻微颜色变化即可，禁止大范围缩放导致布局跳动。
- 设置默认的移动可用 `withAnimation(.snappy(duration: 0.22))`，但在 Reduce Motion 下不动画。
- 动画期间保持点击区域稳定，不允许出现一个卡片被误点打开其他连接。
- VoiceOver：卡片读作「NAS，默认连接，HTTPS，上次打开……，打开」；更多按钮单独为「NAS 的更多操作」。
- Switch Control/Voice Control：所有动作都是可发现的 Button，而不依赖长按或 swipe。
- 大字模式可换行、卡片增高；按钮热区 ≥44pt；不能靠缩小字体硬塞。

## 11. 数据变化的边界测试

- 列表项从 1 → 2、2 → 1、1 → 0；默认连接在这些转换中正确处理。
- 有 10 个重复类似域名的 Profile；名称重复但实体不能混淆。
- 快速连续点击打开 3 次，最多发生一个导航。
- 双 Scene 不同连接同时使用时，Web 会话不能被当前 Scene 的首页刷新清理。
- 切换连接时不复用错误的 Cookie/Token/Profile 数据存储。


---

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

> **当前实现注记（历史目标规范保留）**：`ConnectionsHomeLayout` 实际以“可用宽 < 520pt 或可用高 < 480pt → compact”判定；普通 split 最小可用宽 520pt；820pt 只是 regular 内容最大宽度，不是双栏门槛。active division 仍优先按 reserved region 分栏。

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


---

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

> **当前实现注记**：上面的伪代码保留为历史目标规范。当前 `ConnectionsHomeLayout.resolve` 的普通布局判定是 `width < 520 || height < 480 → compact`，regular 内容上限 820pt、compact 上限 520pt；普通 split 最小宽 520pt，不是 `width >= 820 && height >= 520`。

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
- **历史目标规范**：网络连接模式由系统网络环境决定（HTTPS/Tailscale/VPN），除非用户明确授权，不编写自动启停 VPN 的系统扩展。**当前实现注记**：用户在工作台显式请求时可启动 Tailscale 快捷指令或 WireGuard Packet Tunnel；这属于显式授权，不代表真实隧道/真实 DSH 已验证。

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


---

# 05 — 开发任务拆解、验收矩阵与交付标准

## 1. P0 / P1 / P2 优先级

### P0（首版必须）
1. 顶部「连接」导航、添加与设置，移除旧右侧纵向悬浮按钮。
2. 0 / 1 / 多连接列表，默认连接突出、无无意义空标题。
3. 小屏卡片点击打开，更多菜单可管理；删除确认正确。
4. 双栏主从交互：左侧选中，右侧详情及打开按钮。
5. 五种形态自适应：外屏竖/横、内屏竖/横、内屏半折叠书本式。
6. 兼容键盘、系统安全区、Duo hinge reserved regions（如目标系统支持）；无法获取时优雅降级。
7. 原有 URL/Token/Keychain/Cookie/WKWebView 行为零回归。
8. 深色、浅色、动态字体、VoiceOver 基础覆盖。
9. 不把未经验证的连接标为在线；可复制地址必须去除敏感参数。
10. 错误与打开状态可反馈；重复点击不重复导航。

### P1（建议尽快）
- 8 条以上连接时搜索与列表排序。
- 长按 `ContextMenu` 和适量 Swipe Actions。
- 水平折痕 tabletop 专属优化（但 P0 已必须安全避让）。
- Connection-specific WebKit WebsiteDataStore 隔离审计（如果原工程尚不支持，单独技术任务）。
- 列表状态轻度动画、触觉反馈、辅助设备图标。
- 原生 URL copy 与 ShareSheet 的产品化优化。

### P2（不阻塞上线）
- 自定义连接分组、用户自定义排序、图标主题选择。
- 后台健康检测、在线/离线联动、端侧连接测速。
- 多 Scene 深度工作区编排。

## 2. UI 静态测试矩阵（必须包含）

| ID | 测试环境 | 数据 | 预期 |
|---|---|---|---|
| UI-01 | 普通 iPhone 竖屏 | 0 个 | 空状态按钮可见 |
| UI-02 | 普通 iPhone 竖屏 | 1 个默认 | 一张主卡，不出现其他列表标题 |
| UI-03 | 普通 iPhone 竖屏 | 3 个 | 默认卡 + 两张小卡，不卡片重叠 |
| UI-04 | Duo 外屏竖屏 | 3 个 | 与紧凑模式一致，尊重侧边系统 UI |
| UI-05 | Duo 外屏横屏 | 3 个 | Inline 导航，滚动可达全部连接 |
| UI-06 | Duo 内屏竖屏（展开） | 3 个 | 宽度足够时左列表右详情 |
| UI-07 | Duo 内屏横屏（展开） | 3 个 | 左栏宽合理，右 CTA 完整 |
| UI-08 | Duo 半折叠书本姿态 | 3 个 | 两侧内容不跨 active division |
| UI-09 | Duo 水平折叠/桌面摆放 | 3 个 | 安全避让折痕，布局不被遮挡 |
| UI-10 | Duo 内屏多窗口窄化 | 3 个 | 降级单列，选中保持 |
| UI-11 | 普通 iPhone 深色模式 | 3 个 | 卡片、地址、主按钮对比清晰 |
| UI-12 | Duo 半折叠深色模式 | 3 个 | 选中与详情清晰，折痕无遮挡 |
| UI-13 | 多连接 | 10 个 | 可滚动、稳定排序、可操作 |
| UI-14 | 多语言文字与超长 URL | 3 个 | 截断合理，按钮不被挤出 |
| UI-15 | Dynamic Type Accessibility XXL | 3 个 | 文字不裁剪、卡片可变高 |

**每次重要视觉改动至少提交上述 UI-02、UI-05、UI-07、UI-08、UI-11 的截图。**

## 3. 功能与状态测试（P0）

| ID | 操作 | 期望 |
|---|---|---|
| FN-01 | 点击小屏默认卡主体 | 打开正确 DSH Web |
| FN-02 | 点击小屏「打开」按钮 | 只执行一次打开 |
| FN-03 | 点击右上 `...` | 只打开菜单，不打开 Web |
| FN-04 | 点击「编辑 / 重新绑定」 | 打开现有编辑页，原配置不丢 |
| FN-05 | 设非默认为默认 | 原默认撤销，列表顺序更新 |
| FN-06 | 点击已经默认的连接菜单 | 不再出现误导性的「设为默认」 |
| FN-07 | 复制地址 | 不包含 token、fragment、敏感 query |
| FN-08 | 删除连接 → 取消 | 连接未丢 |
| FN-09 | 删除连接 → 确认 | 只删指定 Profile，不删远端服务 |
| FN-10 | 删除唯一连接 | 转到 0 连接空状态 |
| FN-11 | 删除双栏选中连接 | 自动选下一可用项 |
| FN-12 | 双栏点击左行 | 右栏切换，Web 不自动打开 |
| FN-13 | 双栏点击右侧打开 | 打开对应 profile |
| FN-14 | 连接打开中连续点击 | 只执行一次导航 |
| FN-15 | 连接失败 | 显示重试/编辑，不留无休止 loading |
| FN-16 | DSH 要求重新鉴权 | 按原 Web 流程登录，无额外原生表单 |
| FN-17 | 普通 HTTPS | 使用系统网络栈直接打开 |
| FN-18 | Tailscale | 官方 App/快捷指令连接后可访问；真实隧道/真实 DSH 未在本设计文档宣称验证 |
| FN-19 | 系统 VPN / WireGuard | 使用系统隧道或应用内 WireGuard Packet Tunnel，先探测路线再打开；隧道探测通过不等于 DSH PASS |
| FN-20 | Web 返回连接主页 | 页面选中和 Cookie 保留 |

## 4. Duo 动态测试（P0）

| ID | 动作 | 期望 |
|---|---|---|
| FOLD-01 | 内屏展开 → 半折叠 | 识别 active division，布局进入双区 |
| FOLD-02 | 半折叠 → 展开 | 选中不丢，布局平滑恢复 |
| FOLD-03 | 半折叠左右选中切换 | 右栏始终显示正确 profile |
| FOLD-04 | 半折叠转外屏竖屏 | 降级单列，不自动打开 |
| FOLD-05 | 外屏竖屏 → 横屏 | 控件无遮挡，列表可滚动 |
| FOLD-06 | 半折叠时展开 `...` | 菜单不跨折痕，项可点 |
| FOLD-07 | 半折叠时删除确认 | 确认弹窗可见、操作安全 |
| FOLD-08 | 半折叠时放大字体 | 操作不被裁剪 |
| FOLD-09 | 半折叠打开编辑页面弹键盘 | 输入项可见，保存可达 |
| FOLD-10 | Duo 内屏分屏收窄 | 主从降级，无崩溃/闪烁 |
| FOLD-11 | 在 DSH Web 页面折叠展开 | 不因主页视图切换重新加载网页 |
| FOLD-12 | Web 生成中屏幕形态变化 | 容器不主动中断连接；如网络重连依赖原 DSH 机制 |
| FOLD-13 | 系统侧边状态 UI 出现 | 顶部工具栏不被覆盖 |
| FOLD-14 | 断开/重新打开 App | 默认/选中策略正确、连接仍在 |
| FOLD-15 | 相机 reserved region 变化 | 不占用系统保留区域 |

## 5. 视觉细节逐项打钩

- [ ] 页面标题未重复、无突兀纵向按钮条。
- [ ] 默认连接卡文字无重叠，图标和按钮各自有稳定空间。
- [ ] 连接名比 Logo 更醒目，地址仅辅助。
- [ ] 同一页面最多一个最强品牌蓝主按钮。
- [ ] 标签不是大量蓝色丸子，默认/方式/最近使用有层级差别。
- [ ] 红色仅用于确认后的危险操作，不平铺在首页。
- [ ] 「在线」「已登录」等状态有真实证据，否则不显示。
- [ ] 超长主机名、IPv6、带端口及路径的地址展示不会挤掉菜单。
- [ ] 深浅主题文本对比、禁用态对比、细线对比可读。
- [ ] Liquid Glass 只用于导航和菜单，内容卡不影响阅读。
- [ ] 1 个连接不显示「其他连接」空分组，0 个连接有明确 CTA。
- [ ] 侧边栏和详情面板尺寸按窗口可用空间缩放，不是固定像素。
- [ ] 半折叠没有跨折痕横线、长按钮或跨折痕文字。
- [ ] 外屏横屏没有固定浮动底栏遮挡内容。
- [ ] 全部控制具备 VoiceOver label 和触控目标。

## 6. 建议交付节奏（按任务而非固定工期）

1. **PR 1：UI 基础**。数据模型只读对接、0/1/多连接卡、浅色与深色。
2. **PR 2：交互**。菜单、删除确认、默认/编辑/打开路由、错误反馈。
3. **PR 3：大屏**。列表 + 详情、选中状态及窗口变化。
4. **PR 4：Duo**。reserved region observer、半折叠及水平折痕 fallback、多 Scene 稳定性。
5. **PR 5：回归与无障碍**。所有矩阵截图/录屏、WebView/Keychain/Cookie 回归测试。

## 7. 截图提交命名建议

```text
screenshots/
├── 01-iphone-portrait-3-light.png
├── 02-duo-outer-portrait-1-light.png
├── 03-duo-outer-landscape-3-light.png
├── 04-duo-inner-portrait-3-light.png
├── 05-duo-inner-landscape-3-light.png
├── 06-duo-half-fold-book-3-light.png
├── 07-duo-half-fold-book-3-dark.png
├── 08-iphone-empty-light.png
├── 09-iphone-accessibility-xxl.png
└── 10-duo-inner-split-window.png
```

视频建议 `duo-fold-unfold-screenrecord.mp4`、`web-session-preservation.mp4`、`edit-keyboard-in-hinge.mp4`。

## 8. 验收判定

- **通过**：P0 全部 PASS，视觉无覆盖/重叠/假状态，至少覆盖 5 种核心屏幕形态，并通过关键 Web/认证回归。
- **有条件通过**：仅 P1/P2 不完整；必须有明确清单与排期。
- **不通过**：Duo 半折叠内容跨折痕、外屏横屏无法操作、默认/删除误作用、Cookie 串号、切换屏幕后 WebView 非预期刷新、展示敏感 Token。

## 9. 开发人员最后需要汇报

- “做了什么”：修改文件列表与关键 View/VM/Resolver。
- “与设计稿不同的地方”：逐条说明原因及截图。
- “真机/模拟器”：机型、iOS 版本、Xcode 版本；特别注明 Duo 模拟器还是实机。
- “测试覆盖”：逐项 P0 的 PASS / FAIL / N/A，N/A 必须说明原因。
- “业务风险”：是否触及 WKWebView/Keychain/Cookie，如果有需提供独立回归证据。
