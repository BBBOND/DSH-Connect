# native-shell-preferences Specification

## Purpose
定义原生管理层的设置与操作入口：外观、动效、隐私和诊断开关只影响原生呈现；工作台操作与退出确认必须可达且不改变 DSH Web 内容与鉴权流程。

## Requirements
### Requirement: Android 外观与动效设置
Android 设置 SHALL 提供主题模式、动态取色、液态玻璃效果与减少动画开关；所有开关 MUST 只影响连接列表、绑定页、设置页等原生管理层，不得向 DSH Web 注入样式或脚本。液态玻璃关闭时 SHALL 回退为不透明 Material Surface。

#### Scenario: 关闭液态玻璃
- **WHEN** 用户关闭液态玻璃效果
- **THEN** 原生页面使用不透明 Surface，文字对比度保持稳定，WebView 内容无变化

#### Scenario: 切换深色主题
- **WHEN** 用户把主题改为深色
- **THEN** 原生列表、绑定页与设置页使用深色动态配色，连接数据保持不变

### Requirement: 隐私与诊断设置
Android 设置 SHALL 提供禁止最近任务预览与脱敏诊断信息；诊断输出 MUST NOT 包含 URL 查询参数、Token、Cookie、连接名或网页正文。全量清理连接数据前 MUST 请求用户确认。

#### Scenario: 查看诊断
- **WHEN** 用户打开设置中的诊断信息
- **THEN** 显示脱敏后的网络、WebView 与配置项摘要，不出现凭据或完整启动 URL

#### Scenario: 确认全量清理
- **WHEN** 用户选择清理全部连接数据并在确认框中确认
- **THEN** 连接配置与凭据被清除，取消确认时原数据保持不变

### Requirement: 工作台退出确认
Android 从 DSH Web 工作台返回连接列表时 SHALL 显示二次确认；取消 MUST 留在当前网页，确认后 MUST 退出工作台。返回键在网页有历史时 SHALL 先回退网页历史，到达历史起点后再触发退出确认。

#### Scenario: 历史起点返回
- **WHEN** 用户在 WebView 历史起点按系统返回键
- **THEN** 应用显示退出确认对话框，确认后返回连接列表

#### Scenario: 取消退出
- **WHEN** 用户在退出确认框选择取消
- **THEN** 用户停留在当前 DSH Web 页面，页面状态与 Cookie 不变

### Requirement: iOS 工具栏与标题取舍
iOS 工作区 SHALL 使用系统导航返回与系统工具栏；当工具栏被系统排到侧边时，标题可隐藏，返回与「更多」入口 MUST 保持可达；工具栏在顶部时 SHALL 保留标题。

#### Scenario: 侧边工具栏显示
- **WHEN** iPhone Duo 将工具栏移到侧边
- **THEN** 返回与「更多」按钮显示在侧边，标题隐藏，网页内容不被按钮覆盖
