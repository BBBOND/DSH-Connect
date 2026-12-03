# DSH Connect iOS — 设计规范 + 开发 SOP + Agent 交付包

**正式产品名称为 DSH Connect**。所连接的 Web 服务称 **DSH Web / DeepSeek Harness**。

本包基于此前已确认的连接主页设计 v2.0 与开发 SOP v1.0 整理，**v2.1 只是品牌统一并优化 Agent 使用流程**，不是擅自推翻已确认的 UI 方案。

## 给项目负责人的 3 步使用方法

1. 解压 ZIP 后，找到最外层 `dshapp_iOS_Agent_Design_Kit_v2.1/` 文件夹，**将其内部文件和目录**放到已有 iOS 工程的 `docs/dshapp/`（不要额外嵌套第二层）。不要把交付包当成新工程。
2. 如果使用 Codex 等支持 `AGENTS.md` 的工具，把 `docs/dshapp/AGENTS.md` 的规则合并进**工程根目录**现有 `AGENTS.md`；Claude Code 可按现有机制合并 `docs/dshapp/CLAUDE.md`；其他 Agent 直接通过提示词指向 `docs/dshapp/` 内的文件。
3. 给 Agent 发送 `agent/START_PROMPTS.md` 的“入口 A”，**第一轮只执行 Gate 0**。收到实测基线和风险报告，经你审核后才允许修改代码。

## 读取顺序（避免一次性塞满模型上下文）

| 时机 | 阅读文件 | 目标 |
|---|---|---|
| 项目初次接手 | `AGENTS.md`、`agent/PRODUCT_CONTRACT.md`、`agent/WORKFLOW.md`、`sop/01-MASTER-SOP.md` 阶段 0 | 只读审计、建立基线 |
| 开发连接主页 | `spec/01-VISUAL-AND-IA.md`、`spec/02-INTERACTION-AND-STATES.md` | 单列卡、默认连接、菜单和错误状态 |
| 开发 Duo | `spec/03-IPHONE-DUO-ADAPTIVE.md`、`spec/04-IMPLEMENTATION.md` | 多姿态、折痕、安全区域与 WKWebView |
| 回归/验收 | `qa/05-ACCEPTANCE-PLAN.md`、`qa/TEST-MATRIX.csv` | PASS/FAIL/BLOCKED 实证 |

## 文件地图

- `dshapp_iOS_Connections_Design_Spec_v2.1.md`：**完整合并版设计规范**，直接阅读/复制给模型。
- `spec/01–04`：分章设计、交互、Duo、SwiftUI 技术实施，降低 Agent 单次上下文压力。
- `qa/05-ACCEPTANCE-PLAN.md`：设计侧验收，`qa/TEST-MATRIX.csv`：功能侧用例。
- `dshapp_iOS_Development_SOP_v1.1.md` 与 `sop/`：9 个 Gate（0–8）完整开发实施流程与任务清单。
- `prototype/index.html`：可打开的离线设计原型；`prototype/*.png`：六种布局预览，仅参考，不是实机图。
- `tokens/design-tokens.json` 提供 UI 参数参考，`prototype/preview-phone.png` 提供使用示例数据的界面预览。
- `agent/START_PROMPTS.md`：可直接复制给 Agent 的首轮/续轮/测试提示词。
- `AGENTS.md` / `CLAUDE.md`：编码 Agent 规则模板；合并进现有工程，勿直接覆盖。

## 核心设计决议（保持不变）

- 首页是连接启动器，不是系统设置列表；小屏“默认连接卡 + 其他连接卡”，大屏“左列表 + 右详情”。
- Duo 半折叠沿系统实际折痕分区，严禁硬编码 50/50 或依赖设备型号；紧凑外屏与大屏仅共享数据，不强制共享交互方式。
- 点击小屏卡片直接打开 Web，大屏点击左侧选择，右侧明确打开；管理操作放进 `...` 菜单。
- 添加/编辑继续使用已有逻辑与既有设计规范；URL 粘贴、Token 可留空、鉴权存储不变。
- 不重新实现 Agent API、不接管系统 VPN、不为 UI 更换 WebKit 网站数据策略。

## 风险与审查

- 不得因产品改名而改变现有持久化标识（bundle id/Keychain service/App Group/UserDefaults key）。
- Apple Duo 相关 API 名称与系统版本由 Agent 在真实安装的 SDK 中验证；API 不可用须明确降级并标 `BLOCKED`，不能编造适配成功。
- `WKWebsiteDataStore` 的按标识持久化是可选技术评估项，若现有会话行为可靠，不应在本轮 UI 开发中顺手迁移。
- 所有截图/日志必须剔除 URL 敏感参数和 Token。

## 文档权威级别

1. 真实 DSH 服务端协议、安全要求 + 已经确认并测试的现有业务契约。
2. 本包 `agent/PRODUCT_CONTRACT.md`、`sop/` 的变更边界和 Gate 规则。
3. v2.1 `spec/` 的连接主页设计与 Duo 交互。
4. 旧版 v1.x 的新增/编辑页面规则仅在本包未覆盖处继续有效。

本包不是要求 Agent 立刻全量重构 iOS。**先审计 → 汇报 → 审批 → 一个 Gate 一个 PR → 验收**。
