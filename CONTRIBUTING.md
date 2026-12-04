# 贡献指南

感谢关注 DSH Connect。提交改动前请先阅读 [README](README.md) 了解项目范围，以及 [安全与隐私边界](docs/PRIVACY.md)。

## 开始

```sh
git clone <仓库地址> && cd <仓库名>

# Rust（CLI 与桌面端）
cargo test --locked --manifest-path cli/Cargo.toml
cargo test --locked --manifest-path desktop/Cargo.toml

# Android
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug

# iOS
cd ios && xcodegen generate
xcodebuild -project DSHApp.xcodeproj -scheme DSHApp \
  -destination 'platform=iOS Simulator,name=iPhone 16' test
```

详见 [RELEASING](docs/RELEASING.md) 的完整构建与验收说明。

## 提交规则

- 一个 PR 聚焦一个主题；保持改动最小、可回滚。
- 提交信息用中文祈使句（`fix(android): …`、`feat(ios): …`），不带签名或生成标记。
- 新增逻辑需带测试；安全相关改动需说明威胁模型。
- 不提交构建产物、签名材料、真实连接数据或截图中的真实地址。
- 改动 iOS Packet Tunnel、Android VPN、WebView Cookie 或加密存储时，先在描述中说明边界影响。

## 界面改动

做界面时先看 [`design/smartisan/`](design/smartisan/README.md)：那里内置了一套 Smartisan OS 风格的设计规范（颜色、字号、6dp 网格、按压时序、转场参数），并附带 Jetpack Compose 的落地指南 [`android-compose.md`](design/smartisan/android-compose.md)。

- 规范是第三方资料，署名与商标限制见 [`ATTRIBUTION.md`](design/smartisan/ATTRIBUTION.md)；**品牌素材不得进入产品**。
- 这套风格与 Material 3 体系互斥，不要在同一屏里混用；按页面逐步替换，先做设置页与连接列表。
- 改动样式层时不要顺手改业务逻辑（令牌、Cookie、WebView、认证协议）。

## 安全问题

不要用公开 issue 报告漏洞，见 [SECURITY.md](SECURITY.md)。
