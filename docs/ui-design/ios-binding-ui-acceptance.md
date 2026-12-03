# DSH Connect iOS「添加连接」页 UI 重构：验收结果

对照交付包 `qa/ACCEPTANCE-CHECKLIST.md`，在 iPhone Duo（iOS 27.2 模拟器）与工程内 UI 测试上逐项核对。
状态：`PASS` 已验证 / `PARTIAL` 部分验证 / `NA` 不适用。

## 变更范围

- 改：`ios/DSHApp/Views/BindView.swift`（页面与直属 UI 组件）、`ios/DSHApp/Views/BindingTheme.swift`（新增设计常量与分组卡片）、
  `ios/DSHApp/Resources/Assets.xcassets/DSHLogo.imageset`（交付包 Logo 矢量资源）、
  `ios/DSHApp/RootView.swift`（保存后按「保存并打开」路由）、相关 UI 测试。
- 未改：`TokenURL` 解析、`ProfileRepository` 持久化、Keychain/加密库、`WebSession`/`WKWebView` 配置、
  `TokenValidator` 网络与证书判定、连接列表与工作台。

## A. 视觉布局

| 项 | 状态 | 说明 |
|---|---|---|
| UI-01 标题 添加连接/编辑连接，不绘自状态栏 | PASS | 系统 navigationTitle；无自定义状态栏 |
| UI-02 单列对齐、URL/Token 清晰 | PASS | 见 `dist/bind-duo-light.png` |
| UI-03 宽屏表单居中最大 560 | PASS | 表单 `maxWidth: 560`，超出居中 |
| UI-04 极宽两区块，可退单列 | PARTIAL | 断点 ≥900pt 已实现；Duo 内屏因系统侧边工具栏占用右侧安全区，可用宽度约 871pt，按规范「有系统保留区可退回单列」处理 |
| UI-05 粘贴在 URL 尾部、≥44pt | PARTIAL | 位置与命中区达标；文案由系统 PasteButton 按系统语言本地化，英文系统显示 "Paste" |
| UI-06 Token 默认遮蔽 + 显隐 | PASS | `SecureField` 默认，显隐不改变输入值 |
| UI-07 名称与默认开关在更多设置 | PASS | 默认折叠；编辑态按 §08 E 默认展开 |
| UI-08 CTA 突出、文案与功能一致 | PASS | 「保存并打开」= 保存成功后打开工作区 |
| UI-09 无大面积 Liquid Glass | PASS | 字段卡片描边 + 底部 `.bar` 操作层 |
| UI-10 使用既有品牌 Logo | PASS | 交付包 `dsh-logo-light/dark.svg` 原样接入 |

## B. 业务保护

| 项 | 状态 | 说明 |
|---|---|---|
| FUNC-01 纯 URL + 空 Token 可保存 | PASS | 无 Token 不走校验直接保存 |
| FUNC-02 带 Token 走原有存储/认证 | PASS | `save()` 未改动 |
| FUNC-03 完整启动 URL 解析一致 | PASS | 复用 `TokenURL.parse` |
| FUNC-04 普通 URL 粘贴不清空 Token | PASS | 仅识别到凭据时写入 Token |
| FUNC-05 编辑不新建重复连接 | PASS | 沿用 `editing` 与 `upsert` |
| FUNC-06 默认启动语义不变 | PASS | `upsert(makeDefault:)` 未改 |
| FUNC-07 失败保留草稿可重试 | PASS | 错误内联，输入不清空 |
| FUNC-08 连点不产生重复 | PASS | 保存中整页与 CTA 禁用 |
| FUNC-09 WebView/鉴权未改 | PASS | 未触碰 `WebSession` 与 `WKWebViewConfiguration` |
| FUNC-10 HTTPS/Tailscale/VPN 路径不变 | PASS | 未改网络栈 |

## C. 输入 / 安全

| 项 | 状态 | 说明 |
|---|---|---|
| SEC-01 不自动读剪贴板 | PASS | 仅系统 PasteButton 显式点击 |
| SEC-02 Token 不入日志 | PASS | 调试输出未含 Token 值 |
| SEC-03 存储失败不降级明文 | PASS | 沿用加密库错误路径 |
| SEC-04 TLS 按既有策略 | PASS | 证书确认流程未改 |
| INPUT-01..04 | PARTIAL | 长文本由 TextField 自滚动；非法粘贴仅提示不覆盖；错误落在对应字段下方。未做输入法逐项回归 |

## D. 设备形态

| 项 | 状态 | 说明 |
|---|---|---|
| DEVICE-01..03 单列可滚动、CTA 可达 | PASS | 单列 + 底部安全区 CTA |
| DEVICE-04/06/07 Duo 外屏与折叠切换 | PARTIAL | 命令行无法驱动折叠；布局按可用宽度与安全区自适应，未硬编码机型 |
| DEVICE-05 Duo 内屏安全区 | PASS | 右侧系统侧边工具栏未被覆盖 |
| DEVICE-08 不硬编码像素/机型 | PASS | 使用可用宽度与安全区 |
| DEVICE-09 键盘下字段与 CTA 可达 | PASS | CTA 在 `safeAreaInset` 随键盘上移（曾因外层 GeometryReader 被键盘遮挡，已移除） |
| DEVICE-10 布局切换不重载 WebView | PASS | 未改工作台与 WebView 持有方式 |

## E. 主题 / 无障碍

| 项 | 状态 | 说明 |
|---|---|---|
| A11Y-01 深浅色可读 | PASS | `dist/bind-duo-light.png` / `dist/bind-duo-dark.png` |
| A11Y-02 大字号换行滚动 | PARTIAL | 全语义字号、无固定文本高度；未逐屏回归 |
| A11Y-03 VoiceOver 可宣布 | PARTIAL | 关键控件均有 label/accessibilityValue；未完整读屏走查 |
| A11Y-04 命中区 ≥44 | PASS | 粘贴/显隐/展开/CTA 均满足 |
| A11Y-05 降低透明度/对比度/动效 | PARTIAL | Reduce Motion 下关闭展开动画；未逐项视觉回归 |
| A11Y-06 不只用颜色表达 | PASS | 必填带 `*` 与无障碍「必填」，错误为文字 |

## 测试结果

- 单元测试（Swift Testing）：**41/41 通过**
- UI 测试：**14/14 通过**（BindFlow 2、ManageFlow 1、启动 1、WebView 10）

## 未完成 / 未验证

1. 本地化 key 未落地：文案仍是中文常量（工程暂无本地化体系）。
2. 宽屏两区块未截到实机图：本机 iOS 27.0 模拟器渲染异常、iOS 18.5 运行时已移除；Duo 内屏可用宽度约 871pt，按规范回退单列。
3. Duo 折叠外屏：命令行无折叠控制，未实测折叠来回。
4. Dynamic Type 辅助功能尺寸与 VoiceOver 完整走查：仅实现层适配。
5. Paste 文案由系统按语言本地化。
