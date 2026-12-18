# Design

## Context

移动端原生界面由 Android Compose 与 iOS SwiftUI 分别实现，DSH Web 作为远端页面承载在 WebView 中。此前所有用户可见文案都是中文硬编码，错误分类、更新检查与下载结果在仓库层生成中文文本，再直接显示。

本次改动的约束：只翻译原生界面；不改写 DSH Web 页面；不改变连接数据与令牌格式；语言设置不写入连接库。

## Goals / Non-Goals

**Goals**

- 简体中文与英文两套原生界面，首次运行遵循系统语言。
- 语言切换后原生界面立即生效，连接与凭据保持不变。
- 文案不再被枚举或静态值缓存，切换语言后不会残留旧语言。
- 资源缺失、占位符不一致能在提交前被发现。

**Non-Goals**

- 不翻译用户内容（连接名称、地址、令牌、网页正文）。
- 不在 iOS 应用内自绘语言选择器，也不覆盖 `AppleLanguages`。
- 不为桌面端与 CLI 增加新的语言能力（它们已有自己的语言切换）。

## Decisions

### D1. Android 用原生资源，默认英文，`values-zh` 为简体中文

默认资源放英文，`values-zh` 放简体中文，配合 `res/xml/locales_config.xml` 声明 `en` 与 `zh-Hans`。默认资源即回退资源，未支持的语言得到英文。

已知取舍：`values-zh` 是语言级限定符，`zh-Hant` 设备会匹配到简体中文而不是回退英文。当前接受该行为；若需要严格按文档回退，应改为 `values-b+zh+Hans`。

### D2. 语言切换用 AppCompat 应用语言 API

`MainActivity` 改为 `AppCompatActivity`，主题父类改为 `Theme.AppCompat.DayNight.NoActionBar`；设置页调用 `AppCompatDelegate.setApplicationLocales`。Android 13+ 由系统保存并与系统应用语言设置同步；更早版本由 `autoStoreLocales` 的元数据服务保存。

切换语言走标准配置更新流程，Activity 重建一次；连接数据来自 DataStore 与加密库，重建后保持不变。

### D3. 非 Compose 调用方通过 Application Context 取文案

仓库、下载、更新检查等非 Compose 代码不能使用 `stringResource`。`AppStrings` 只持有 Application Context，每次调用都用 `ContextCompat.getContextForLanguage` 解析当前应用语言，避免缓存 Resources 或已翻译的枚举标签。Compose 内部使用 `stringResource`，事件回调用 `LocalResources.current.getString`。

### D4. 状态保存分类，文案在展示时生成

更新检查失败、下载结果等状态只保存分类与参数，展示时再取资源文案，避免状态里留下旧语言字符串。

### D5. 扫码页单独适配

ZXing 的 `CaptureActivity` 不是 AppCompat Activity，Android 12 及以前不会自动跟随应用语言。新增 `LocalizedCaptureActivity`，在 `attachBaseContext` 中应用语言，两个扫码入口都显式指定该 Activity，并在清单中声明主题与方向。

### D6. iOS 用 String Catalog，语言交给系统

主应用与分享扩展各自维护 `Localizable.xcstrings`，两个 target 各有 `InfoPlist.xcstrings`；工程声明开发语言 `en`、支持 `en` 与 `zh-Hans`。源码以中文为 key、用 `String(localized:)` 取值，Catalog 提供英文翻译。设置页通过 `UIApplication.openSettingsURLString` 跳转系统设置，由 iOS 保存并应用应用语言。

## Risks / Trade-offs

- `zh-Hant` 设备得到简体中文（D1），与「其他语言回退英文」的说明不一致，需要在发布说明中确认或在后续改为精确限定符。
- 安卓资源 key 由英文文案生成，142 个 key 长度超过 52 字符并在超长时截断；改文案会导致 key 重命名，两份资源与调用点需要同步。
- 主题改为 DayNight 后，冷启动的窗口底色跟随系统深色，而应用内主题可独立选择，系统深色 + 应用浅色时会出现一次深色闪屏。
- iOS 界面自动化尚未接入 CI，语言切换的系统设置路径只有编译保障。

## Migration Plan

无数据迁移。升级后应用语言默认跟随系统；已保存的连接、令牌与偏好不受影响。Android 旧版本首次写入应用语言时使用 AppCompat 的本地存储，升级到 Android 13+ 后由系统设置接管。

## Open Questions

- 是否为繁体中文单独提供资源，或改为 `values-b+zh+Hans` 让 `zh-Hant` 回退英文。
- 是否将 iOS `LocalizationUITests` 接入 CI 的模拟器测试。
