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

## 安全问题

不要用公开 issue 报告漏洞，见 [SECURITY.md](SECURITY.md)。
