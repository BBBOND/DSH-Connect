# Tasks

## 1. Android 资源与语言切换

- [x] 1.1 建立英文默认资源与 `values-zh` 简体中文资源，统一 key 与占位符。验证：`python3 scripts/check-localizations.py` 通过，394 条字符串无缺失
- [x] 1.2 接入 AppCompat 应用语言 API：`MainActivity` 改父类、主题改 AppCompat、清单声明 `locales_config` 与 `autoStoreLocales`。验证：设置页切换后界面语言变化，重开应用仍保留
- [x] 1.3 设置页增加「跟随系统 / 简体中文 / English」。验证：`LocalizationInstrumentedTest` 在 MI 6 通过，切换后重开应用语言保持、连接保留
- [x] 1.4 扫码页改为 `LocalizedCaptureActivity` 并显式指定给两个入口。验证：扫码界面跟随应用语言，方向仍随系统

## 2. Android 文案解析

- [x] 2.1 新增 `AppStrings`，只持有 Application Context，调用时按当前语言解析。验证：JVM 测试确认切换语言后枚举标签与校验文案跟随变化
- [x] 2.2 将仓库、加密、下载、更新检查、失败分类与诊断的中文常量迁移到资源。验证：`grep` 主源码无中文硬编码字面量
- [x] 2.3 更新失败等状态改为保存分类、展示时取文案。验证：`UpdateFailuresTest` 等用例通过

## 3. iOS 本地化

- [x] 3.1 为主应用与分享扩展建立 `Localizable.xcstrings`、`InfoPlist.xcstrings`，声明 `CFBundleLocalizations` 与开发语言。验证：`LocalizationTests` 在模拟器两种语言下通过
- [x] 3.2 全部原生文案改用 `String(localized:)`，权限说明放入 InfoPlist Catalog。验证：iOS 全量单元测试通过，权限说明在英文下不含中文
- [x] 3.3 设置页增加「语言」入口，跳转系统应用设置。验证：模拟器可打开系统设置页面

## 4. 检查与文档

- [x] 4.1 新增 `scripts/check-localizations.py`，校验 key 一致性、空翻译、占位符与 Catalog 完整性。验证：脚本对当前资源通过
- [x] 4.2 新增 Android 资源单元测试（API 28/35）与设备测试、iOS 单元与界面测试。验证：Android 228 项 JVM 与设备用例通过；iOS 152 项真机单元测试通过；界面测试已编译，受签名限制未在真机执行
- [x] 4.3 更新 README 语言入口与 `docs/LOCALIZATION.md`。验证：文档描述与实现一致，链接可打开

## 5. 已知遗留

- [x] 5.1 记录 `values-zh` 对 `zh-Hant` 的回退行为、资源命名与 iOS 界面自动化缺口。验证：`design.md` 的 Risks 与 Open Questions 已列出
