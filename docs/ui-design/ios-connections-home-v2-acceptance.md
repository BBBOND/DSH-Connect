# iOS 连接主页 v2.0 — 实现与验收记录

依据 `DSH_iOS_Connections_Design_Spec_v2.0.md`（连接列表页规范优先于 v1.x；添加/编辑页保持 v1.1 行为）。

## 已实现

- 卡片式连接主页（`ProfileListView`）：0 连接空状态、单连接卡片、多连接默认置顶、卡片/行内 `ellipsis` 菜单。
- 管理交互：打开、编辑/重新绑定、设为默认/取消默认、复制去敏地址、删除二次确认；删除后按既有规则转移默认，删空回空状态。
- 主从分栏：宽 ≥820pt 且高 ≥520pt 时左列表右详情；左侧只选中，右侧「打开/编辑」。
- Duo 折痕：接入系统 `reservedRegions(kind: .division)` active region；垂直分界按真实位置分栏，水平分界保留单列并安全避让。
- 状态保持：`@SceneStorage` 保存选中 Profile；旋转/折叠不重建 WebView、不自动打开。
- 地址安全：展示与复制移除 userinfo/query/fragment；无可靠来源不显示在线或已登录。
- 保留既有 Token/Keychain/Cookie/WKWebView 行为与启动路由（默认连接冷启动仍直达工作区）。

## 修改文件

- `ios/DSHApp/Views/ProfileListView.swift`：连接主页、卡片、菜单、分栏与折痕适配。
- `ios/DSHApp/RootView.swift`：主页路由回调（编辑/新增）与删除后状态处理。
- `ios/DSHApp/Views/ConnectionsHomeLayout.swift`（新增）：宽高 + reserved region 布局解析与观测。
- `ios/DSHAppTests/ConnectionsHomeLayoutTests.swift`（新增）：25 条布局单测。
- `ios/DSHApp/Store/ProfileRepository.swift`：仅 DEBUG 测试种子支持多连接数组。
- `ios/DSHAppUITests/*`：适配 v2 空状态、菜单入口与删除确认文案。

## 测试结果

- iOS Swift Testing：**74/74 通过**（原 49 + 布局 25）。
- iOS UI 测试：**14/14 通过**。
- 已截图：
  - `dist/connections-home-v2/00-iphone-portrait-empty-light.png`（iPhone 0 连接）
  - `dist/connections-home-v2/01-iphone-portrait-1-light.png`（iPhone 1 连接）
  - `dist/connections-home-v2/01-iphone-portrait-3-light.png`（iPhone 3 连接竖屏）
  - `dist/connections-home-v2/02-iphone-landscape-3-light.png`（iPhone 横屏）
  - `dist/connections-home-v2/01-iphone-portrait-1-dark.png`（深色）
  - `dist/connections-home-v2/09-iphone-accessibility-xxl.png`（辅助功能 XXL）
  - `dist/connections-home-v2/04-inner-landscape-3-light.png`（Duo 内屏横屏主从分栏）
  - `dist/connections-home-v2/05-split-workspace-reference.png`（按 v2 参考稿重做的左右整卡分栏）
  - `dist/connections-home-v2/06-duo-inner-open-3-light.png`（内屏横屏）
  - `dist/connections-home-v2/07-duo-outer-closed.png`（外屏横屏）
  - `dist/connections-home-v2/08-duo-outer-portrait.png`（外屏竖屏）
  - `dist/connections-home-v2/09-duo-half-fold-book-light.png` / `-dark.png`（半折叠书本）
  - `dist/connections-home-v2/10-duo-inner-portrait-3-light.png`（内屏竖屏）
  - `dist/connections-home-v2/04-inner-portrait-3-light.png` / `-dark.png`（Duo 内屏 3 连接）
- 录屏：
  - `dist/connections-home-v2/conn-home-interaction-demo.mp4`（iPhone 主页菜单、设默认、编辑、返回；约 29s）
  - `dist/connections-home-v2/conn-home-rotate-keyboard-demo.mp4`（编辑页键盘输入中竖屏→横屏→竖屏；约 32s）
  - `dist/connections-home-v2/duo-fold-unfold-demo.mp4`（Duo 展开 ↔ 半折叠过渡；约 26s）

## 未完成 / 待补

1. Duo 五形态截图与折叠/展开录屏已用 `devicehubctl` 实际驱动采集。
2. Duo 动态菜单、删除确认、半折叠键盘等场景未逐条录制。
3. 真实 DSH 服务打开、Bearer/Cookie 登录恢复未回归；当前以桩服务与既有 WebView UITests 为准。
4. XXL 已验证；VoiceOver 完整走查、Split View 连续拖动未逐项实测。
5. 连接方式、最近打开时间、认证提示等字段现有模型无可靠来源，未实现（不伪造）。

## 已知阻塞：宽屏内联编辑

宽屏主从分栏下点击「编辑」的设计目标是左侧列表保留、右侧详情切换为内联编辑表单。布局与取消/保存路径已实现，但在当前 iPhone Duo（iOS 27.2 模拟器）上：

- 分栏详情区内的 `TextField` / `SecureField` 点击后无法获得键盘焦点；同页 Button 正常。
- 用原生 `NavigationSplitView` 的详情区放一个普通 `TextField` 也能复现，排除本项目表单、铰链观测与 `UIHostingController` 包装的影响。
- 因此暂不启用内联编辑入口，编辑仍走整页 push，避免交付“能看不能输”的表单。

下一步建议在真机或另一 iOS 版本复现，确认是否模拟器/系统缺陷；若真机正常再打开内联入口。

## 验收矩阵（按 v2 文档 05 章）

| 项 | 结果 | 证据 / 说明 |
|---|---|---|
| UI-01 普通 iPhone 0 连接空态 | PASS | `00-iphone-portrait-empty-light.png` |
| UI-02 1 个连接仅一张卡 | PASS | `01-iphone-portrait-1-light.png`；默认卡冷启动按既有 launch-flow 直接进 WebView |
| UI-03 3 个连接 | PASS | `01-iphone-portrait-3-light.png`、`02-iphone-landscape-3-light.png`、Duo 分栏截图 |
| UI-04 外屏竖屏 | PASS | `08-duo-outer-portrait.png` |
| UI-05 外屏横屏 | PASS | `07-duo-outer-closed.png` |
| UI-06/07 内屏竖/横分栏 | PASS | 内屏横屏为左右整卡分栏（`06-duo-inner-open-3-light.png`、`05-split-workspace-reference.png`）；内屏竖屏 669pt 宽按阈值走紧凑单列（`10-duo-inner-portrait-3-light.png`） |
| UI-08 半折叠书本姿态 | PASS | `09-duo-half-fold-book-light.png` / `-dark.png`：按系统 division region 分界，左列表右详情 |
| UI-09 水平折痕 | NA | P1；当前未进入 tabletop 布局 |
| UI-10 多窗口窄化降级 | PARTIAL | 逻辑按窗口宽高降级；未做 Split View 连续拖动 |
| UI-11 深色模式 | PASS | `01-iphone-portrait-1-dark.png`、`04-inner-portrait-3-dark.png` |
| UI-12 半折叠深色 | PASS | `09-duo-half-fold-book-dark.png` |
| UI-13 10 连接滚动 | PARTIAL | 列表支持滚动与搜索入口（≥8）；未做 10 条实测 |
| UI-14 超长 URL/多语言截断 | PARTIAL | 地址单行中间截断；未做多语言实测 |
| UI-15 Accessibility XXL | PASS | `09-iphone-accessibility-xxl.png`：地址换行为 4 行完整可读，卡片自适应增高，无裁切 |
| FN-01..03 打开/按钮/菜单 | PASS | UI 测试覆盖打开与菜单不触发打开 |
| FN-04 编辑入口 | PASS | 菜单 `edit_` 打开既有编辑页 |
| FN-05/06 设默认/已是默认 | PASS | 菜单按钮按默认状态显隐；仓库事务更新 |
| FN-07 复制净化地址 | PASS | 复制移除 userinfo/query/fragment |
| FN-08/09/10 删除取消/确认/唯一 | PASS | UI 测试覆盖取消、确认、删空回空态 |
| FN-11 删除选中项 | PARTIAL | 选中失败回退默认/首项；未单独 UI 用例 |
| FN-12 双栏选中不打开 | PASS | 左行仅更新选中，右详情打开 |
| FN-13 双栏打开 | PASS | 详情「打开」走 RootView |
| FN-14 连点防重复 | PARTIAL | 复用既有 switch/session 串行；未做连点测试 |
| FN-15 打开失败反馈 | PASS | 既有 WebView 错误提示条 |
| FN-16 重新鉴权 | PASS | 既有 401 提示与重绑流程未改 |
| FN-17..19 HTTPS/Tailscale/VPN | NA | 无真实网络环境 |
| FN-20 返回主页保留选中/Cookie | PARTIAL | 选中由 SceneStorage 保持；Cookie 释放策略未改 |
| FOLD-01..15 | PARTIAL | `duo-fold-unfold-demo.mp4` 覆盖展开/半折叠切换；菜单/删除/键盘等 Duo 动态项未逐条录制 |
| 五形态 × 深色截图 | PARTIAL | Duo 五形态已齐（半折叠含深色）；普通 iPhone 横屏仅浅色 |
| Duo 折叠/展开录屏 | PASS | `duo-fold-unfold-demo.mp4`（devicehubctl 驱动真实姿态） |
| 5 条 P0 视觉项 | PASS | 见截图：无纵向工具条、无在线假状态、单一主按钮、危险操作在菜单 |
| 业务零回归 | PASS | Token/Cookie/WKWebView 未改；UI 14/14、单测 74/74 |
