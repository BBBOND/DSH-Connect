# 给开发人员 / 编码 Agent 的开工指令

请完整阅读：
1. `README.md`（包根目录）
2. `sop/01-MASTER-SOP.md`
3. `dshapp_iOS_Connections_Design_Spec_v2.1.md`
4. `sop/02-EXECUTION-CHECKLIST.md`
5. `qa/TEST-MATRIX.csv`

随后在**当前已有 iOS 工程内**实施，不要建立与旧项目重复的新工程。首先只做阶段 0 的代码盘点、基线测试、风险记录和实施计划；输出文件路径、关键类、完整启动 URL 解析、Keychain、WKWebView、Cookie、Scene 路由和已发现的已知问题，等待评审确认之后再修改业务代码。

### 开发模式

- 分阶段、分 PR 提交，每个阶段必须符合 Gate DoD。
- 保留原有 DSH Web，不能重新实现 Agent API、不能修改服务端、不能大规模 Web 注入。
- 首先保住 URL、Token、Keychain、Cookie、WKWebView 的完整行为；视觉 UI 单独改。
- 首页按 **默认卡 + 普通卡 + 更多菜单**、宽屏 **左列表右详情** 实现。
- iPhone Duo 根据系统 Reserved Region 及当前窗口宽高自适应，完整展开时可以使用普通双栏，半折叠时不跨真实 hinge。API 命名在目标 SDK 中核验。
- 每一个布局态都必须实测并记录截图或录屏；不能以静态 HTML 原型冒充 iOS 实现。

### 交付报告模板

```markdown
## 本轮阶段 / PR
- 阶段编号：
- 目标任务：
- 已完成：
- 具体修改文件：
- 保留不变的业务逻辑：
- 构建命令与结果：
- 自动化测试与结果：
- 真机/模拟器/系统版本：
- 截图/录屏：
- QA 测试编号：
- 未完成 / 风险 / BLOCKED：
- 回滚方式：
- 是否达到 Gate：PASS / FAIL / 待审核
```

### 完工判定

至少满足：单列 0/1/N 连接、正确的默认和删除动作、双栏选择与打开、直连/Tailscale/VPN、五种 Duo 形态、Keychain + WebKit 会话无回归、截图/视频与测试证据齐备，才允许合并到 release。
