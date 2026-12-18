# Tasks

## 1. Android 地址隐私

- [x] 1.1 `UiPreferences` 增加 `hideConnectionAddresses`（默认 false）、DataStore key `hide_connection_addresses` 与 setter；`SettingsScreen` 隐私区增加开关与说明。验证：设置开关可持久化，默认关闭
- [x] 1.2 首页普通列表、FoldDualPane 侧栏与连接详情统一使用地址渲染辅助：开启后显示固定圆点 + blur，真实 URL 不进入 Text/无障碍（`clearAndSetSemantics` 为“连接地址已隐藏”）。验证：开启后 UI dump 不含真实 URL；关闭后恢复
- [x] 1.3 首页标题栏/折叠双栏标题增加小眼睛（仅开关开启时），内存 `revealAddresses` 临时显示/恢复，图标与无障碍描述随状态切换；复制地址与编辑页保持真实地址。验证：手动开启后点小眼睛显示/再次隐藏，离开页面恢复隐藏
- [x] 1.4 添加中英文文案并运行本地化检查与 Android 构建。验证：`scripts/check-localizations.py`、`:app:assembleRelease` 通过

## 2. iOS 地址隐私

- [x] 2.1 `ProfileListView` 增加 `@AppStorage("privacy.hideConnectionAddresses")` 和内存 `revealAddresses`；`connectionRow`、`sidebarRow`、`detailPanel` 使用 masked 值，真实地址不进入 Text/VoiceOver；添加 `addressEyeButton` 并接入 toolbar/侧栏标题。验证：开关开启后首页/详情显示模糊占位、VoiceOver 读“连接地址已隐藏”
- [x] 2.2 `SettingsView` 隐私区添加同一开关与说明；补齐 `Localizable.xcstrings` 中英文。验证：`DSHAppTests` 与本地化检查通过
- [x] 2.3 小眼睛状态不持久化；离开首页/重建视图恢复隐藏；编辑与复制仍使用真实地址。验证：切页重进后地址默认隐藏

## 3. 分屏选择器与文档

- [x] 3.1 Android `AddToSplitDialog` 与 iOS `picker(slot:)` 移除 URL 文本，只显示连接名称；候选行无障碍只暴露名称。验证：真机打开「添加到分屏」UI 树无 `http://`/`https://`
- [x] 3.2 更新 `README.md`、`README.en.md`、`CHANGELOG.md` 说明隐藏地址、小眼睛与分屏选择器行为，并补真机效果截图。验证：文档与实际 UI 文案一致


## 4. 代码审查加固（发布前）

- [x] 4.1 iOS 增加首页 onAppear/onDisappear、scenePhase 非 active、隐藏开关重新开启时复位 `revealAddresses`；返回首页/设置页不再保留明文。验证：DSHAppTests 通过
