# iPad 适配记录（2026-11-24）

## 结论

原先工程只声明 iPhone（`TARGETED_DEVICE_FAMILY = 1`），iPad 以兼容窄窗口运行；现已开放原生 iPad 支持，iPad 全屏竖屏/横屏均使用主从双栏，编辑仍走 Push（符合 v2.2：iPad/非 Duo 不启用原位编辑）。

## 工程配置

- `TARGETED_DEVICE_FAMILY = "1,2"`，主 App 与分享扩展同步
- 主 App 改为使用手写 `Info.plist`（`GENERATE_INFOPLIST_FILE = NO`），避免构建阶段把 `LSRequiresIPhoneOS` 重新生成为 `true`
- 增加 `UIApplicationSceneManifest`（单场景）、`UILaunchScreen`、iPhone/iPad 方向声明
- `UISupportedInterfaceOrientations~ipad` 支持竖屏、倒置竖屏、左/右横屏

## 布局行为

| 场景 | 实测窗口 | 模式 |
|---|---:|---|
| iPad Pro 11 竖屏全屏 | 834×1052 | expandedDualPane，左 283 / 右 486 |
| iPad Pro 11 横屏全屏 | 1178×676 | expandedDualPane，左 340 / 右 774 |
| 窄窗口（约 417pt） | 417×676 | compact 单列 |
| Duo 内屏 | 669×783 / 951×669 | 保持原双栏与折痕逻辑 |

- iPad 宽屏启用主从双栏，但 `inlineEditing` 仍只对 Duo 内屏开放；iPad 的“编辑”按钮走 Push 编辑页
- `ConnectionsHomeLayoutReader` 只跟随当前窗口的 `GeometryReader` 提议；不借用其他 Scene 或整屏尺寸，避免台前调度下取错窗口
- 系统保留区附带观测尺寸；窗口尺寸变化尚未收到新 region 时整体降级，不用上一窗口的 occlusion 压缩新布局
- 全宽工具栏只扣高度、全高侧栏只扣宽度，覆盖整窗的临时窗口不产生四边 inset，避免缩放/切组后空白

## 台前调度

- 当前为单场景（`UIApplicationSupportsMultipleScenes = false`）：同一 App 只有一个窗口，符合现有单一工作区状态模型
- 实测窗口从 834×898 拖窄到 375×480 再拉宽：
  - 375pt：compact 单列，卡片完整
  - 834pt：expandedDualPane，左 283 / 右 486
- 切到系统设置再切回：
  - 未保存的连接草稿仍在
  - 网页保持在切换前的子页面，不重放 token 登录请求
- 编辑中窗口宽度不足时释放双栏焦点锁，回落到单列表单；仅键盘改变高度时保持原布局
- 未实现同 App 多窗口；Stage Manager 中同一 App 的多窗口/多实例不在本次范围

## 验证

- iPad Pro 11 英寸（M5，iOS 27.2）隔离模拟器
- 单元测试：98 PASS / 0 FAIL（iPad 宽窗口双栏、窄窗口单列）
- 台前调度最终回归：104 PASS / 1 SKIP / 0 FAIL（单元 + StageManagerUITests + ManageFlow）
- StageManagerUITests：2 PASS（草稿、网页子页面在切组后保留）
- 截图：`dist/dshapp-ipad-adaptation/ipad-portrait-dual.png`、`ipad-landscape-dual.png`、`stage-manager-wide.png`、`stage-manager-narrow.png`

## 未验证

- 真实 iPad 分屏 1/2、1/3 的系统拖拽需要人工操作；当前用 Stage Manager 窗口尺寸覆盖了宽/窄两种布局
- 同一 App 多窗口、外接显示器、跨 App 分组拖拽未验证
- 分享扩展在 iPad 上的实际分享面板未单独截图验证
