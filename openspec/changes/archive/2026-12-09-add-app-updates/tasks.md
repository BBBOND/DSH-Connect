# Tasks

## 1. 比较与解析

- [x] 1.1 语义化版本比较，只有严格大于才提示更新。验证：`SemverTest`、`UpdateCheckTest` 覆盖 `v` 前缀、预发布与相等版本
- [x] 1.2 Release JSON 解析与字段校验，非法结构返回分类失败。验证：`ReleaseJsonTest` 覆盖缺字段、超大响应与非 JSON

## 2. Android

- [x] 2.1 主路径用 `releases/latest` 302 推导 tag 与资产，API 兜底。验证：`ReleaseRedirectTest` 覆盖非 302、畸形 Location、跨主机
- [x] 2.2 资产选择只接受本平台 APK，`.sha256` 存在时一并提供。验证：`ReleaseAssetsTest` 覆盖桌面/CLI 包被排除
- [x] 2.3 设置页「关于」展示版本与结果，发现新版本打开下载页。验证：`UpdateSettingsInstrumentedTest` 在 MI 6 通过

## 3. iOS

- [x] 3.1 使用 GitHub API 获取 latest release，限制重定向与发布页主机。验证：`ReleaseUpdateTests` 覆盖草稿、预发布、跨仓库地址
- [x] 3.2 设置页提供「检查更新」与结果提示。验证：模拟器手动走查，构建通过

## 4. 桌面端

- [x] 4.1 委托 `dshctl self check --json`，按分类展示结果并打开下载页。验证：`self_update` 单测覆盖解析、失败映射与 URL 校验
- [x] 4.2 进入设置页自动检查并按 30 分钟节流。验证：`automatic_checks_are_throttled` 用例通过

## 5. 文档

- [x] 5.1 在 README 与 CLI 文档说明检查更新与下载页行为。验证：文档描述与实现一致
