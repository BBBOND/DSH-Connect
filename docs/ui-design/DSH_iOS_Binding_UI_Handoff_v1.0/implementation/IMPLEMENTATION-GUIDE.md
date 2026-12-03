# SwiftUI 实现对接指南

本指南提供工程改造的**推荐拆分方法**。开发者应该在现有项目中找到对应视图与业务模型，在现有结构中复用，而不是直接新建平行架构。

## 1. 改造前必须先检查的代码

1. 连接绑定页所在 SwiftUI View / ViewModel 文件。
2. 已有保存/编辑连接的 Repository / Service。
3. 启动 URL 中的 Token 抽取函数及错误处理。
4. Token、Session、Cookie、Keychain 的现有管理方式。
5. 当前路由 `NavigationStack` 和 WKWebView 创建/持有位置。
6. 当前 iOS Deployment Target 及 Liquid Glass API 编译条件。

建议先向用户/评审者报告：

```text
已定位：
- 原绑定页：<file>
- 连接模型：<file>
- 保存入口：<symbol>
- 粘贴/启动URL解析：<symbol>
- 认证/安全存储：<symbol>
- WebView容器：<file>
准备只修改：<list>
不会修改：<list>
```

## 2. 推荐组件树

```text
ConnectionBindingScreen
├─ NavigationStack / Navigation Toolbar
├─ GeometryReader / AdaptiveContentContainer
│  ├─ ScrollView (form content)
│  │  ├─ ConnectionIntro
│  │  ├─ ServerURLEditor
│  │  ├─ TokenEditor
│  │  └─ AdvancedConnectionSettings
│  └─ AdaptiveLayout (compact / centered / wide)
└─ safeAreaInset(edge: .bottom)
   └─ SaveConnectionActionBar
```

组件 UI API 示例（仅视图接口，不要求重新命名现有代码）：

```swift
struct ServerURLEditor: View {
    @Binding var url: String
    let error: String?
    let pasteAction: () -> Void
}

struct TokenEditor: View {
    @Binding var token: String
    @Binding var visible: Bool
}

struct AdvancedConnectionSettings: View {
    @Binding var name: String
    @Binding var isDefault: Bool
    @Binding var expanded: Bool
}

struct SaveConnectionActionBar: View {
    let isEnabled: Bool
    let isSaving: Bool
    let label: String
    let saveAction: () -> Void
}
```

## 3. 页面宽度的推荐实现

目标：**表单被真实可用窗口宽度约束，在小屏自然铺开、宽屏保持阅读宽度，不修改 WKWebView。**

```swift
GeometryReader { geometry in
    let availableWidth = geometry.size.width
    let isWide = availableWidth >= 900
    let horizontalPadding: CGFloat = availableWidth < 600 ? 20 : 32

    ScrollView {
        if isWide {
            HStack(alignment: .top, spacing: 56) {
                ConnectionIntro()
                    .frame(maxWidth: 320, alignment: .leading)
                ConnectionFormContent()
                    .frame(maxWidth: 560)
            }
            .frame(maxWidth: 1000)
            .frame(maxWidth: .infinity)
        } else {
            VStack(spacing: 24) {
                ConnectionIntro()
                ConnectionFormContent()
            }
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
    }
    .safeAreaInset(edge: .bottom, spacing: 0) {
        SaveConnectionActionBar(...)
            .frame(maxWidth: isWide ? 560 : 560)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, 12)
    }
    .padding(.horizontal, horizontalPadding)
}
```

**代码仅表达布局思路，不能直接照搬为编译最终版**：尤其 `safeAreaInset` 应设置在实际最外层的 ScrollView 或其容器上，确保 CTA 的视觉列与表单列对齐；在宽屏建议将 CTA 放入右侧表单列对应的 inset 子容器。不要无意间把 CTA 横跨整个屏幕。

### Keyboard

- 使用 SwiftUI 默认安全区与 Keyboard Insets。
- `@FocusState` 在字段之间移动，`submitLabel(.next)` / `submitLabel(.done)` 根据表单字段实现。
- 不使用固定底部 offset 替代 `safeAreaInset`。
- 页面内容允许滚动，TextField 聚焦后应能自动进入可见区。

## 4. iOS 版本与 Liquid Glass

- `NavigationStack` 和系统 `Toolbar` 优先使用系统样式。
- 新系统可使用平台默认 Liquid Glass 效果，不要给 `TextField` 叠加多重玻璃特效。
- 为低于支持版本的 iOS 自动采用系统材质与分组样式，无需为了外观提高最低支持版本。
- 测试「Reduce Transparency」「Increase Contrast」「Reduce Motion」时显示不能劣化。

## 5. 敏感数据与 WebView 边界

- 粘贴仅通过用户意图触发；如果已有 UIPasteControl / UIPasteboard 组件优先复用。
- Token 存取由现有安全服务管理，推荐 Keychain（Apple 官方推荐）。
- 不把 `SecureField` 默认文字内容写到 Debug Log、Crash、Analytics。
- 不修改 `WKWebViewConfiguration.websiteDataStore`、Cookie 或 URL request header。
- 只有提交后、成功调用已有保存逻辑，才触发已有进入 WebView 的路由。
- 网络模式（直连/Tailscale/VPN）不需要三个不同网络栈，只使用既有系统网络连接。

## 6. 触控与辅助功能

- 每个可操作区域最小 44 × 44 pt（HIG）。
- `Button("粘贴", systemImage: "doc.on.clipboard", action: paste)` 优于裸 Text 字符串。
- Token 眼睛按钮： `.accessibilityLabel(isVisible ? "隐藏令牌" : "显示令牌")`。
- `DisclosureGroup` 或按钮加动态 expanded 状态，VoiceOver 应宣读是否展开。
- 不通过颜色单独表示必填、错误和已保存。

## 7. 代码质量与测试

- UI 组件不直接 `URLSession` 请求 DSH。
- UI 组件不直接负责 Keychain 写入；调用现有 Store。
- URL 验证函数应有单元测试（保留 `localhost`/IPv4/IPv6/域名/端口/路径/查询参数等现有行为）。
- 完整启动链接解析测试必须沿用工程已有样例，不凭本文推断 Query 参数名。
- View snapshot 测试至少覆盖 compact light/dark、regular wide light/dark、大字与错误状态。
- 不能通过删除旧测试让新页面 CI 变绿。

## 8. 推荐分阶段提交

- **Commit 1：** UI tokens、纯视觉组件与 Preview，无业务路径改变。
- **Commit 2：** 替换表单布局，接入既有 binding/save/paste。
- **Commit 3：** 键盘与 iPhone Duo 自适应、Dark / Dynamic Type。
- **Commit 4：** UI 测试、回归测试、截图、文案和无障碍。

## 9. Agent 最终报告格式

```text
变更文件：
- ...

保留的原有业务入口：
- URL parser: ...
- Save service: ...
- Token store: ...
- WebView container: 未修改

运行验证：
- build: PASS/FAIL
- unit tests: PASS/FAIL
- UI/QA: PASS/FAIL
- 覆盖尺寸：iPhone compact / Pro Max / Duo outer / Duo inner / Split View
- 已知问题：...
```
