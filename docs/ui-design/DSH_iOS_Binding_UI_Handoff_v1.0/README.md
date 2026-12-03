# DSH Connect iOS 连接绑定页 UI 重构交付包

版本：**v1.0** · 目标：**只重构 SwiftUI 原生连接绑定页，不修改原版 DSH Web** · 语言：简体中文

## 给开发 Agent 的执行入口

请按以下顺序阅读，并**从已有工程与现有截图出发，不要从零重建应用**：

1. `spec/01-UIUX-DESIGN-SPEC.md` — 产品约束、逐像素布局、组件、交互、颜色、文案、适配。
2. `spec/02-INTERACTION-STATE-MATRIX.md` — URL、Token、粘贴、保存、失败与页面切换状态机。
3. `implementation/IMPLEMENTATION-GUIDE.md` — 工程对接、SwiftUI 组件分层、数据接口与兼容性边界。
4. `implementation/design-tokens.json` — 设计常量（pt、色值、布局断点）。
5. `qa/ACCEPTANCE-CHECKLIST.md` — 必测用例与交付检查。
6. `preview/binding-prototype.html` — 非生产原型，展示视觉关系与响应式尺寸。
7. `assets/current-binding-screen.png` — 本轮重构的真实现状截图。

## 极简执行指令（可以直接作为 Agent 首条任务）

> 在当前 iOS 代码库中，以 `assets/current-binding-screen.png` 所示页面为基线，严格遵循 `spec/01-UIUX-DESIGN-SPEC.md` 与 `spec/02-INTERACTION-STATE-MATRIX.md`，只对「绑定 / 添加连接」SwiftUI 页面及其直属 UI 组件做视觉、布局、文案和必要的 UI 状态改造。禁止更改 DSH Web 前端、WKWebView 加载/鉴权机制、URL/Token 实际解析与保存逻辑、网络访问方式及现有数据兼容。以 `qa/ACCEPTANCE-CHECKLIST.md` 全部 P0 通过为完成标准。先找到并列出被修改的现有文件和相关数据入口，再逐步实现；不要另建重复服务层。

## 文件适用说明

- `design-tokens.json` 中尺寸是**建议的交付设计基准**，不是 Apple 官方强制数值；需要按 Dynamic Type、窗口安全区合理缩放。
- 涉及 URL 和 Token 的示例都是虚构数据，不能拿作真实凭据。
- HTML 是**视觉验证用静态原型**，不含真实保存、鉴权或远程连接能力。
- iPhone Duo 的窗口与安全区域行为以 Apple 官方文档为准，不要通过设备型号硬编码。

## 优先级

**P0**：不改业务、视觉结构、窄屏/宽屏、主按钮、粘贴、可空 Token、键盘、安全区域、暗色与无障碍。

**P1**：连接状态微反馈、进阶设置的细节、动效打磨、视觉回归测试。

**P2**：增强功能（二维码导入、自动识别网络类型、复杂动画等），本次一律不做。
