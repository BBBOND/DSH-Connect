# Proposal

## Why

移动端原生界面此前只有中文。项目已公开发布，系统语言为英文的用户看到的是中文界面，扫码、设置和错误提示都需要自行猜测含义。需要在 Android 与 iOS 上提供简体中文和英文两套原生界面，同时不改写 DSH Web 的页面内容。

## What Changes

- Android：默认资源改为英文，新增 `values-zh` 简体中文；通过 `AppCompatDelegate.setApplicationLocales` 提供「跟随系统 / 简体中文 / English」，Android 13+ 与系统应用语言设置双向同步，旧版本由 `autoStoreLocales` 保存并在升级后迁移。
- iOS：为主应用和分享扩展分别建立 String Catalog，Info.plist 使用独立的 Plist 本地化；设置页跳转系统的应用语言设置，由系统保存和应用语言。
- 两端将回调、仓库、更新检查、下载与诊断中的文案改为按当前语言解析：枚举标签用读取时解析的属性，更新失败保存分类、展示时生成文案，不再缓存已翻译字符串。
- ZXing 扫码页单独适配应用语言，覆盖 Android 12 及以前不自动跟随应用语言的路径。
- 新增资源检查脚本、Android 资源与设备测试、iOS 单元与界面测试；README 增加语言入口，新增 `docs/LOCALIZATION.md` 说明维护方式。

## Capabilities

### New Capabilities

- `native-localization`: 原生界面的语言选项、资源完整性、切换生效与系统语言回退行为。

### Modified Capabilities

（无 —— `openspec/specs/` 尚无已归档能力。）

## Impact

- Android：`res/values`、`res/values-zh`、`res/xml/locales_config.xml`、`localization/`、`DSHApplication`、`MainActivity`、设置与各页面文案来源。
- iOS：`DSHApp/Resources`、`ShareExtension/Resources` 的 String Catalog 与 InfoPlist 本地化，`AppPreferences`、`SettingsView` 及全部 `String(localized:)` 调用点，`project.yml` 的本地化声明。
- 测试与 CI：Android JVM/设备测试、iOS 单元与界面测试、`scripts/check-localizations.py`。
- 不改变连接数据、令牌格式和 DSH Web 页面内容；用户输入的连接名称、地址、凭据与网页正文不参与翻译。
