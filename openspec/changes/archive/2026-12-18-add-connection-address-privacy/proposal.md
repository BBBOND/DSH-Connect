# Proposal

## Why

Android / iOS 首页的连接行、分屏主页以及连接详情会直接显示完整服务器地址（例如家庭域名、内网地址与端口）。在展示手机屏幕、录屏或把手机递给别人时，这些地址会泄露；分屏空槽的「添加到分屏」选择器此前也会重复显示连接 URL。

需要提供一个可持久化的隐私开关，把非编辑场景中的地址替换为不含真实地址信息的模糊占位，同时保留一个临时查看的小眼睛，避免查看地址必须来回切换设置。

## What Changes

- Android / iOS 设置 → 隐私新增「隐藏连接地址」开关（默认关闭，持久化到原生偏好）。
- 开启后，首页连接行、iPad/折叠屏宽详情、分屏主窗的内嵌连接主页、连接详情中的服务器地址均以固定长度的模糊占位显示；真实 URL 不进入 Text/无障碍标签，MUST NOT 只做视觉覆盖而留在语义树里。
- 首页标题栏/首页操作区在开关开启时显示小眼睛：默认隐藏时是睁眼图标，点击临时显示真实地址并变成斜线眼，再点恢复；该状态只在页面内存中，不写入偏好，离开/重建首页恢复默认隐藏。
- 编辑连接页和“复制地址”仍使用真实地址。分屏「添加到分屏」选择器只显示连接名称，不再展示 URL（与开关无关）。
- 补齐 Android/iOS 本地化、无障碍描述、测试与说明文档。

## Capabilities

### New Capabilities
- `connection-address-privacy`: 隐藏服务器地址的原生隐私设置、模糊占位与无障碍脱敏、小眼睛临时查看，以及分屏选择器只显示连接名称。

### Modified Capabilities

（无）

## Impact

- Android：`UiPreferences`、`SettingsScreen`、`ProfileListScreen`、`SplitWorkspaceUi` 与对应 `strings`/`values-zh` 本地化。
- iOS：`ProfileListView`、`SettingsView`、`Localizable.xcstrings`。
- 仅影响原生呈现，不修改连接资料、`baseUrl`、编辑页或复制地址行为，不改变 DSH Web。
- 文档：`README.md`、`README.en.md`、`CHANGELOG.md` 与真机截图说明。
