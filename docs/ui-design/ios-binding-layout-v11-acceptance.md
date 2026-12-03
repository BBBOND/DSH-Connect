# DSH Connect iOS「添加连接」页布局整改 v1.1 — 验收结果

按 `DSH_iOS_Layout_Revision_v1.1.md` 实施，覆盖 v1.0 的宽度单条件与统一底栏规则。
业务未改：`TokenURL` 解析、Keychain/加密库、`ProfileRepository`、`TokenValidator`、网络路径、`WKSession` / `WKWebView` 配置。

## 已实现

- 宽高联合判定：`compactPortrait`（竖屏紧凑）、`compactShort`（高 < 540pt）、`expandedTwoColumn`（宽 >= 680pt 且右表单 >= 340pt）。
- 高度优先；键盘出现时锁定当前布局，避免输入中左右重排；表单状态共用同一份 State，旋转/折叠不重置。
- `compactShort`：无 Hero、CTA 嵌入表单、禁用固定宽大底栏；窄窗口单列，宽窗口字段/操作双列。
- `expandedTwoColumn`：左侧显示应用图标和简短说明，右侧显示完整表单，操作按钮在表单内。
- 半折叠：新增 `halfFoldSplit`，通过 iOS 27.1+ `UIHinge.Status.partiallyOpen` 与 `UIView.reservedRegions(kind: .division)` 的真实分界 `midX` 分栏；左侧品牌图标，右侧表单，不做 50% 硬编码。
- 根 `GeometryReader` 实时测量窗口，修复旋转/折叠后不重排。
- 输入框聚焦后滚动到可视区；禁用 CTA 改为中性灰；Dynamic Type / VoiceOver / 深色模式沿用语义样式。

## 截图（Duo 模拟器）

| 场景 | v1.1 后 |
|---|---|
| S1 外屏竖屏 | `dist/after-01-cover-portrait.png` |
| S2 外屏横屏 | `dist/after-02-cover-landscape.png` |
| S3 内屏竖屏 | `dist/after-03-inner-portrait.png` |
| S4 内屏横屏 | `dist/after-04-inner-landscape.png` |
| 半折叠（真实 division 分界） | `dist/after-05-half-fold-division.png` |

对应整改前：`dist/duo-outer-portrait.png`、`duo-outer-landscape.png`、`duo-inner-portrait.png`、`duo-inner-landscape.png`。

## 测试

- 最终全量：**UI 14/14 通过；Swift Testing 49/49 通过**。
- 其中布局单测：8 条，覆盖短屏优先、双栏条件、竖屏单列、半折叠优先级、焦点锁定、真实铰链分界线、中线回退与表单最小宽度。

## 逐项验收（第 6 章）

| 项 | 结果 | 说明 |
|---|---|---|
| A01 外屏竖屏 | PASS | 紧凑单栏、品牌区缩为一行、CTA 可达 |
| A02 外屏横屏 | PASS | 无 Hero、无固定底栏、URL/Token/CTA 同屏 |
| A03 内屏竖屏 | PASS | 可用宽 669pt < 680pt，按规范紧凑单栏；不浪费为全宽拉伸 |
| A04 内屏横屏 | PASS | 双栏，四区一屏可见，CTA 在右表单内 |
| A05 横屏滚到底 | PASS（运行验证） | ScrollView 底部留白，最后元素可完整露出 |
| A06/A07 键盘 | PASS | 聚焦自动滚动，布局锁定；UI 测试覆盖输入与 Token 显隐 |
| A08 旋转/折叠状态 | PARTIAL | 输入状态共用 State 且在测试中保留；Duo 半折叠形态由用户手动切换，未自动化录屏 |
| A09 更多设置展开 | PASS | UI 测试覆盖展开、字段与开关 |
| A10/A11 Token 与 URL | PASS | 既有解析/保存流程未改，UI 测试覆盖 |
| A12 URL 非法 | PASS | CTA 禁用，错误就地显示 |
| A13 禁用 CTA 对比度 | PASS | 中性灰底 + 次级文字 |
| A14 深色模式 | PASS | 系统动态色；截图见 v1.0 深色图，布局逻辑一致 |
| A15 大字体 | PARTIAL | 语义字号、无固定文本高度；未逐辅助尺寸回归 |
| A16 VoiceOver | PARTIAL | 关键控件均有 label/value，未完整听读走查 |
| A17/A18 网络与 WKWebView | PASS | 未改相关模块，WebView 测试 10/10 |
| A19 提交防重复 | PASS | 保存中禁用 |
| A20 临界宽度 | PARTIAL | 单测覆盖阈值；未做 Split View 连续拖动录屏 |

## 未完成项

1. 未按规范 §6.1 提交两段录屏（横屏键盘输入、横竖/折叠切换）；现有为可复现 UI 测试与截图证据。
2. Dynamic Type 辅助功能尺寸、VoiceOver 完整走查、Split View 连续拖动未逐项实测。
