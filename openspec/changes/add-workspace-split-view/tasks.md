# Tasks

## 1. iOS 多会话管理

- [x] 1.1 新建 `WorkspaceManager`（ObservableObject）：有序持有至多 4 个 `WebSession`，提供加入、移除、交换主窗、按 id 查询；改造 `RootView` 单会话路径。验证：单元测试覆盖加入/交换/移除/容量替换；现有 RootView 相关测试通过
- [x] 1.2 迁移"销毁重建"路径：`changed`、`clearProfileSession`、`webDataCleared`、`inlineSaved` 改为窗口级退出与实例销毁。验证：现有连接管理、会话失效、清理登录状态设备用例通过
- [x] 1.3 `WebSession` 增加非活跃交互抑制开关（焦点拦截、权限与文件选择拒绝并回报提示）。验证：新增单测断言非活跃会话拒绝媒体权限与文件选择

## 2. iOS 分屏布局与手势

- [x] 2.1 分屏容器视图：主窗 + 三槽布局、安全区与 6dp 网格间距、等比缩放变换。验证：iPad 模拟器布局截图与计算比例一致
- [x] 2.2 切换动画：点击小窗交换几何参数，主窗/小窗缩放过渡。验证：模拟器切换动画流畅，无页面重载
- [x] 2.3 验证小窗遮罩与点击交换，点击空槽收纳当前网页并在主窗显示连接主页，小窗网页不收到触摸
- [x] 2.4 浮动菜单「分屏工作区」项与右上角轻划手势切换。验证：真机/模拟器手势可用，不与左边缘返回冲突

## 3. Android 多会话与布局

- [x] 3.1 新建 `WorkspaceManager`（Compose 状态 + ViewModel 生命周期），将 `WorkspaceState` 与 WebView 生命周期从 `WebViewScreen` 外提。验证：现有 `WebViewHosting` 设备用例通过
- [x] 3.2 分屏容器 Composable：主窗 + 三槽、缩放与位移、小窗遮罩层。验证：设备截图布局正确
- [x] 3.3 返回确认面板扩展「分屏工作区」项；`BackHandler` 行为保持网页历史优先。验证：现有返回相关设备用例通过
- [x] 3.4 小窗交互抑制：焦点、权限回调、文件选择在非活跃窗口拒绝并回报提示。验证：新增设备用例断言小窗不弹权限

## 4. 连接列表与状态恢复

- [x] 4.1 长按连接行菜单加「添加到分屏」；阵列满时替换最旧小窗并提示。验证：双端列表用例覆盖加入与替换
- [x] 4.2 连接列表顶部「分屏运行中 · N」状态条，点击回到分屏。验证：双端手动走查
- [x] 4.3 分屏阵列与布局偏好持久化；冷启动恢复分屏视图。验证：双端杀进程重启后恢复阵列
- [x] 4.4 直连限制：VPN 门禁连接拒绝入阵并提示。验证：双端用例覆盖拒绝分支

## 5. 内存降级与性能

- [x] 5.1 内存警告回调接入，副窗降级为最后帧预览 + 暂停角标；切主窗恢复实时。验证：低内存设备模拟触发降级与恢复
- [ ] 5.2 iPad Pro 11 与主流 Android 机型四窗实测：内存、渲染、切换流畅度记录到验收文档。验证：`docs/shared/acceptance.md` 补充数据

## 6. 文档

- [x] 6.1 更新 README 工作区章节与 `design/smartisan/android-ios-alignment.md` 的分屏说明。验证：文档与实现一致


## 7. 后续修正（已落地并回填）

- [x] 7.1 Android 分屏忽略 IME inset、键盘弹出时整页上移而不缩放；WebView 触摸按 `renderScale` 逆变换。验证：Android 真机回归与 CDP 坐标验证已通过
- [x] 7.2 iOS 分屏改为覆盖式等比缩放、去掉黑色底层并统一所有布局动画；小窗内容按连续圆角裁切。验证：DSHAppTests 通过，iPad 真机安装后走查
- [x] 7.3 iPad/宽屏详情连接管理增加「添加到分屏」，手机列表继续使用连接行菜单；不增加首页全局「进入分屏工作区」按钮。验证：iPad 真机安装后详情页可见入口，`DSHAppTests` 通过

- [x] 7.4 iPad/宽屏首页隐藏系统导航栏，改为内容顶部自绘固定单行标题栏（左「连接」、右操作）；右侧详情滚动不会折叠/溢出/穿出标题栏，也不再出现 `…` 工具栏省略号。验证：DSHAppTests 通过，iPad 真机重新安装后用截图核对


## 8. 代码审查加固（发布前）

- [x] 8.1 Android/iOS 分屏地址变化无条件失效 WebView（不依赖凭据变化）；Android 重复扫码不清窗口
- [x] 8.2 Android 持久化并恢复实际展示模式（Split/Fullscreen/List）与稳定窗口年龄；iOS 冷启动恢复不受默认连接限制；iOS promote/movePrimaryToSlot 刷新降级 age
- [x] 8.3 iOS 非主窗 VoiceOver 隔离；内存降级状态上移 WorkspaceManager、RootView 常驻监听并真正摘除非主窗 WebView；iOS homePane 使用 baseSize；空状态保留自绘 header
- [x] 8.4 Android 隐藏工作区恢复状态栏颜色
- [x] 8.5 整理验收：Android JVM 326 通过、release 构建成功；iOS 221 tests 通过（UI 套件已有偶发抖动，4 用例最终均通过）；OpenSpec strict validate 通过
