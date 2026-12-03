# DSH Connect iOS 开发执行清单

> 每项勾选前填写对应 PR/Commit、测试结果和截图/录屏链接。未通过 Gate 不进入下一阶段。

## Gate 0 — 基线和工程审计
- [ ] Xcode / iOS SDK / 最低部署系统版本记录。
- [ ] Scheme / Target / Signing / 模拟器 / 真机测试列表记录。
- [ ] 找到 Profile、启动 URL Parser、Keychain、Cookie、WKWebView、路由真实入口。
- [ ] 备份现有稳定功能；建立 `feature/connections-home-v2` 分支。
- [ ] 记录现有 0/1/N 连接截图和 DSH 实际登录测试结果。

## Gate 1 — 数据契约
- [ ] Profile ID 唯一且编辑后不变。
- [ ] 默认连接有统一真相源且不能同时出现两个。
- [ ] 完整启动 URL 能解析并净化。
- [ ] 可空 Token 的行为与旧版一致。
- [ ] Keychain、Cookie 与 Profile 隔离策略确认。

## Gate 2 — 业务基础
- [ ] Repository 增删改查、设默认有测试。
- [ ] 删除配置和清理凭据不影响其他连接。
- [ ] WebView 不因 SwiftUI body 更新重复 load。
- [ ] HTTPS、Tailscale、系统 VPN 真实可访问。
- [ ] Cookie 失效与 Web 进程终止可恢复。

## Gate 3 — 单列连接主页
- [ ] 顶部「连接」、新增、设置使用标准导航工具栏。
- [ ] 0 条空态可新增；1 条不显示“其他连接”；N 条可滚动。
- [ ] 默认卡与普通卡的信息层级正确。
- [ ] 点击卡片打开，点击更多只弹菜单。
- [ ] 显示/复制 URL 不包含 Token 或敏感参数。
- [ ] 删除有确认，设默认能保存并回滚失败状态。

## Gate 4 — 宽屏详情
- [ ] 左列表右详情，首次默认选中合理。
- [ ] 点左侧只选中，点右侧「打开」才进入 Web。
- [ ] 当前默认项不显示矛盾的“设为默认”。
- [ ] 删除当前选中项后正确选择后续项。
- [ ] 添加、编辑页面复用现有流程。

## Gate 5 — Duo 与响应式
- [ ] 外屏竖屏、外屏横屏、内屏竖屏、内屏横屏、内屏半折叠五形态检查。
- [ ] 使用当前窗口宽高与 safe area 做布局，不依赖设备名。
- [ ] iOS 27.1+ reserved region 活跃时按真实区域布局。
- [ ] 任何按钮、卡片、菜单不跨 hinge。
- [ ] 动态转折叠保留 selectedProfileID 和 WebView 会话。
- [ ] 输入法、系统侧边区域、字号放大仍可操作。

## Gate 6 — 系统能力与无障碍
- [ ] Web 文件上传、下载、外链、返回、新窗口正确。
- [ ] 系统权限只按使用场景请求。
- [ ] 深浅色、Reduce Motion、VoiceOver 合格。
- [ ] 断网/证书/Tailscale/VPN 故障文案与恢复操作正确。

## Gate 7 — 自动化和质量
- [ ] Unit / Integration / UI Test 通过。
- [ ] qa/TEST-MATRIX.csv 全部 P0 PASS 或有批准的 N/A。
- [ ] 无敏感信息泄漏；无不受控证书绕过。
- [ ] 真实 Duo 动态演示和截图归档。

## Gate 8 — 发布与回滚
- [ ] Release Archive / Signing / Info.plist / Entitlements 审核。
- [ ] 全新安装 + 存量用户升级测试。
- [ ] TestFlight 安装和回归通过。
- [ ] 回滚旧主页或 Duo 自定义布局不丢数据。
- [ ] Changelog、已知问题、测试报告、视频和负责人验收签字齐备。
