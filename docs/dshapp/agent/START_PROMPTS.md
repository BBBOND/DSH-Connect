# 给 DSH Connect 编码 Agent 的提示词（直接复制使用）

## 入口 A：推荐 — 先审计后改代码

> 你是 DSH Connect 项目的 iOS 编码 Agent。请先完整读取项目中的 `docs/dshapp/AGENTS.md`、`docs/dshapp/README.md` 和 `docs/dshapp/agent/PRODUCT_CONTRACT.md`，然后读取 `docs/dshapp/sop/01-MASTER-SOP.md` 的阶段 0 和 `docs/dshapp/agent/WORKFLOW.md`。正式产品名是 DSH Connect。DSH 指所连接的服务。第一轮只完成 Gate 0：盘点当前 SwiftUI 页面、连接 Profile、完整启动 URL/Token 解析、Keychain、Cookie、WKWebView、Tailscale/VPN、Scene 生命周期、已有测试和 Duo 适配。只在确认的安全范围记录基线文档，不改业务代码，不变更 bundle identifier / Keychain service。输出文件路径、现有行为、风险、测试证据及 Gate 0 的阻塞项，然后停止，等待我的批准进入 Gate 1。

## 入口 B：继续执行单个关卡

> 继续执行 DSH Connect iOS 设计交付包的 Gate {N}。请阅读 `docs/dshapp/sop/01-MASTER-SOP.md` 对应阶段、`docs/dshapp/spec/` 中相关章节和 `docs/dshapp/qa/TEST-MATRIX.csv`，先报告具体任务与风险，再改代码。必须保留已有 URL、Token、Keychain、Cookie、WKWebView 和 DSH Web 业务，不得跨 Gate 执行。完成后提交编译结果、测试报告、截图/录屏、修改文件和回滚说明，暂停等待验收。

## 入口 C：只验收不改代码

> 请作为 DSH Connect 的 QA Agent，不修改源代码。按 `docs/dshapp/qa/TEST-MATRIX.csv` 和 `docs/dshapp/spec/` 设计规范检查当前实现，重点对比普通 iPhone、Duo 外屏竖/横、内屏竖/横、半折叠以及键盘/系统安全区域。列出每项 PASS/FAIL/BLOCKED/N/A 和证据，特别检查 WKWebView 是否在折叠时重建、Cookie/Token 是否泄露，输出按严重度排序的缺陷清单。

## 使用说明
- 把外层目录中的内容放在项目 `docs/dshapp/`（如选择了别的目录，请统一替换提示词中的路径）；对支持自动读取 `AGENTS.md` 的编码 Agent，把包根目录的 `AGENTS.md` 合并进工程根目录的指导文件。
- 对 Claude Code，按团队规则将 `CLAUDE.md` 内容合并到工程指令，或在首条消息中显式要求阅读。
- 对其他 Agent（含 DSH 自身），直接复制入口 A，明确指定读取这些本地文件路径；**不要假定所有 Agent 都会自动发现 `AGENTS.md`**。
- 后续每轮只能选择一个 Gate，验收之后再继续。
