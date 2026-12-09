# 移动端国际化

Android 和 iOS 支持简体中文与英文，首次运行遵循系统的语言优先级。其他语言回退到英文。用户输入的连接名称、地址、凭据、文件名及远程网页内容不经过翻译。

## Android

使用 Android 原生字符串资源、BCP 47 语言标记及 AndroidX AppCompat 应用语言 API：

- `android/app/src/main/res/values/strings.xml`：英文和默认回退资源。
- `android/app/src/main/res/values-zh/strings.xml`：简体中文资源。
- `res/xml/locales_config.xml`：向 Android 13+ 系统设置声明 `en` 和 `zh-Hans`。
- 设置页提供「跟随系统 / 简体中文 / English」，通过 `AppCompatDelegate.setApplicationLocales` 切换。空语言列表表示跟随系统。
- Android 13+ 由系统保存语言并同步应用语言设置；Android 12 及以前由 AppCompat `autoStoreLocales` 保存，并负责升级到新系统后的迁移。
- `MainActivity` 继承 `AppCompatActivity`。语言切换采用标准的 Activity 配置更新流程，导航状态按现有 Compose 保存机制恢复。
- Compose 界面使用 `stringResource`，事件回调等共用文案通过 `LocalResources.current` 的 `getString` 读取；共用的 `AppStrings` 只持有 Application Context，通过官方 `ContextCompat.getContextForLanguage` 读取当前应用语言。回调、后台错误和诊断同样使用原生资源，没有中文到英文的运行时查表替换。
- 主题色、图标方案、主题选项的文案在读取时解析，避免枚举或静态值缓存旧语言。更新失败状态保存分类，在展示时生成文案。
- ZXing 扫码页使用单独的 Context 适配，使 Android 12 及以前也遵守应用语言；扫码方向继续跟随系统。

新增文案应在两份 `strings.xml` 中使用同一个语义化资源名。可替换参数使用 `%1$s` 等带位置的格式，不将用户名、连接名称或令牌作为资源 key。语言设置不进入连接库，也不修改已有连接。

官方参考：[应用语言偏好设置](https://developer.android.com/guide/topics/resources/app-languages)。

## iOS

使用 Xcode String Catalog 与 Foundation `String(localized:)`，由 iOS 管理每个 App 的语言偏好：

- `ios/DSHApp/Resources/Localizable.xcstrings`：主应用原生界面、无障碍标签、校验、网络、VPN 和下载提示。
- `ios/ShareExtension/Resources/Localizable.xcstrings`：分享扩展文案。
- 两个 target 的 `InfoPlist.xcstrings`：应用名称以及摄像头、麦克风、局域网用途说明等系统界面文案。
- 工程与 Info.plist 声明英文、简体中文，英文为开发区域和不支持语言的回退语言。String Catalog 保留中文原文 key，并提供两种语言的完整翻译。
- 「设置 → 语言 → 更改应用语言」使用公开的 `UIApplication.openSettingsURLString` 跳转到本 App 的系统设置。用户在系统「语言」中选择，iOS 负责保存和重新应用。未指定应用语言时跟随系统。
- 不覆盖 `AppleLanguages`、不替换 Bundle、也不使用运行时方法交换。原生权限提示、分享扩展和应用内容由各自 target 的标准本地化资源解析。

新增文案使用 `String(localized:)` 并在对应 String Catalog 补充两种翻译。动态内容通过插值传入，不能把服务器内容拼成资源 key。当前格式化文案统一使用字符串插值，Catalog 中的 `%@` 必须保持一致。

官方参考：[使用 String Catalog 本地化文字](https://developer.apple.com/documentation/xcode/localizing-and-varying-text-with-a-string-catalog)。

## 验证

```sh
python3 scripts/check-localizations.py
./android/gradlew -p android :app:testDebugUnitTest
./android/gradlew -p android :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.bbbond.dshapp.LocalizationInstrumentedTest
```

资源检查覆盖 key 一致性、空翻译与占位符；Android 的本地化 JVM 测试覆盖 API 28 / 35 的资源解析与切换后枚举文案刷新，设备测试覆盖设置页选择、重开应用后的语言和连接保留。

iOS 的 `LocalizationTests` 验证两种语言的资源、格式化和系统权限用途说明；`LocalizationUITests` 分别以英文和中文启动，检查首页、保存按钮及设置入口，并保存界面截图。实际真机测试需要与其他 iOS 回归相同的签名和设备开发者信任配置。

## 本次验证（2026-12-09）

- 资源完整性、格式占位符和文档本地链接检查通过。
- Android：228 项 JVM 测试通过；Debug、Release 与设备测试包编译通过；`lintDebug` 无错误，仍有依赖版本、WebView 能力检查等警告。
- Android 真机：扫码、设置、连接管理和语言切换共 19 项回归通过。最终改为 `LocalResources` 后补跑语言切换、设置及 HTTP 授权 4 项，通过。HTTP 策略用例通过保存按钮的无障碍点击验证，避免依赖输入法关闭期间的屏幕坐标。英文首页与中英文设置页截图已人工检查。
- iOS：完整工程无签名设备构建通过；隔离测试包的 152 项真机单元测试通过，包含两种语言资源、动态格式化及权限用途说明。
- iOS 界面自动化未完成：应用可以启动，独立 UI 测试驱动仍被设备的开发者签名验证拦截。`LocalizationUITests` 已编译，不能将其记为已通过的真机界面验收。
