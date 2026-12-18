# 构建、测试与公开发布

## 准备公开源码

1. 从干净目录准备要公开的源码快照。核对 `android/`、`ios/`、`cli/`、`desktop/` 的源码与各自锁文件，包含需要发布的文档和许可声明。用 `git ls-files --others --exclude-standard` 检查仍未跟踪的交付内容，逐项核对后再加入候选快照。
2. 审查 `git ls-files` 或准备发布的新仓库文件清单。排除真实的 `.env`、Android 签名配置、证书私钥、本机 SDK 路径、VPN 配置、运行状态、旧的安装包、测试结果包和崩溃报告。现有 `.dsh/skills/` 下的 OpenSpec 模板与在本机运行产生的 `.dsh` 账户和会话数据分开检查。
3. 检查文字和图片。用示例域名和虚构设备数据重建截图，检查像素中的地址、令牌和二维码，也检查图片元数据。Android 和 iOS 测试目录的两份 PKCS#12 文件仅用于启动本地自签测试服务，保留时应维持测试专用范围。
4. 如果原有历史包含个人信息，保留私有历史，在新的目录以清理后的源码建立公开初始提交。检查新提交使用的公开作者名和提交地址。保留旧历史时，需要逐一审查拟公开的提交、分支与标签。已公开的真实凭据应在其签发处撤销或轮换。
5. 项目根目录 [LICENSE](../LICENSE) 采用 MIT；第三方组件清单见 [THIRD_PARTY_NOTICES](../THIRD_PARTY_NOTICES.md)。确认图标和其他素材的再分发授权，并为源码与对应安装包整理第三方声明。iOS 的 WireGuardKit 上游版本与许可见 [UPSTREAM](../ios/Vendor/WireGuardKit/UPSTREAM.md) 和 [COPYING](../ios/Vendor/WireGuardKit/COPYING)。现有图标素材的再分发授权仍需确认。

可在已经隔离出的候选发布目录本地运行扫描。在准备包含 Git 历史时也扫描拟公开的引用。扫描结果应与人工审查一起使用，工具不会识别所有私人域名、截图或签名字段。 [Gitleaks 用法](https://github.com/gitleaks/gitleaks#usage)

```sh
gitleaks dir --redact=100 .
gitleaks git --redact=100 --log-opts="--all" .
```

## 构建和回归

在根目录运行 Rust 测试。macOS 上的 GPUI 构建需要 Xcode 的 `libclang`，Linux 依赖见[桌面端构建说明](../desktop/README.md)。真实网关集成测试需要 `PATH` 中有 `dsh`，并使用临时目录启动服务。

```sh
cargo test --locked --manifest-path cli/Cargo.toml
cargo build --locked --manifest-path cli/Cargo.toml
python3 cli/tests/real_dsh.py
cargo test --locked --manifest-path desktop/Cargo.toml
```

Android 在 `android/` 中使用仓库的 Gradle Wrapper。默认测试使用独立的 debug 应用包。

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest
```

iOS 在 `ios/` 中运行 `xcodegen generate`，再以 `DSHApp` Scheme 构建并测试。用 `xcrun simctl list devices available` 选择本机模拟器，真机授权和共享容器配置见[根 README](../README.md#ios)。

建议用专门的测试连接验证扫码或粘贴链接、工作区登录、升级后连接数据，以及桌面端状态栏打开和关闭窗口后的行为。

## 检查安装包

- **macOS**：使用干净的构建账户或 CI 运行 `desktop/package-macos.sh`。脚本默认用 `DSH_MACOS_ARCH=universal` 同时构建 arm64 与 x86_64 并合成为通用二进制；也可指定 `arm64` 或 `x86_64` 出单一架构包。需要先 `rustup target add aarch64-apple-darwin x86_64-apple-darwin`。Rust 安装包中的程序可能保留源文件绝对路径，包括构建账户的主目录和 checkout 位置。检查最终 DMG 内的两个程序。需要重映射时，对工作树、Cargo 缓存和工具链路径配置 Rust 的 `--remap-path-prefix`，再检查实际产物。发行包必须设置 `DSH_CODE_SIGN_IDENTITY="Developer ID Application: …"`、`DSH_EXPECTED_TEAM_ID=<Apple Team ID>` 与 `DSH_NOTARY_PROFILE=<notarytool keychain profile>`，让脚本完成嵌套签名、Hardened Runtime、Team/designated requirement 核对、应用与 DMG 公证、staple、Gatekeeper 评估、最终 DMG 内完整 `.app` 两架构/签名/装订校验与 `.sha256` 校验；`CFBundleVersion` 按稳定 `X.Y.Z` 的 `major*1_000_000 + minor*1_000 + patch` 单调生成（拒绝预发布及 minor/patch ≥ 1000）。仅本地调试可用 `DSH_SKIP_NOTARIZATION=1`，ad hoc 签名包不得公开发布。应用内更新当前仅提供手工 Finder 路径（旧版备份/安装事务/启动核对），自动替换需后续独立变更。应用内更新与 DMG 校验规则见 [app-updates.md](app-updates.md)。
- **Linux**：在 GitHub Actions 手动运行 `Desktop package (Linux)` 工作流（`.github/workflows/desktop-linux.yml`），矩阵会分别在 `ubuntu-24.04` 与 `ubuntu-24.04-arm` 上原生构建 x86_64 与 aarch64，打成 tar.gz 并生成校验文件，产物在运行页的 Artifacts 中按架构下载。本地构建同样可行，但需要 GTK 3、WebKitGTK 4.1、AppIndicator 与 xdotool 的开发包。
- **Android**：从本机忽略的 `android/keystore.properties` 读取签名设置，用 `apksigner verify --print-certs` 核对发布 APK。证书主体随 APK 分发，使用维护者愿意公开的名称和组织信息。同包名升级需保持签名兼容；每次发布递增 `versionCode`（当前 25），`versionName` 与 Release tag 一致，资产名严格为 `DSH-Connect-<版本>-android-release.apk` 并附同名 `.sha256`。GitHub release 变体在 `src/release/AndroidManifest.xml` 声明 `REQUEST_INSTALL_PACKAGES`；未来商店构建用 `-PdshUpdateChannel=store`、移除该权限与 APK 交接入口。发布前用 `./gradlew :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`，并在一台最低支持 API 与一台当前真机上用相同测试签名做覆盖升级验证。详见 [app-updates.md](app-updates.md)。
- **iOS**：公开源码可以用模拟器测试。发行 IPA 应使用对应团队签名，主应用、分享扩展和 Packet Tunnel 的能力与共享权限要一并确认。检查描述文件和签名标识中的可见信息。默认 `DSH_UPDATE_CHANNEL=source` 只显示发布说明与重新签名安装指引；只有配置 App Store / TestFlight 构建时才设置 `DSH_UPDATE_CHANNEL=appstore|testflight` 与官方 HTTPS `DSH_UPDATE_CHANNEL_URL`（`apps.apple.com` / `testflight.apple.com`），并与签名、描述文件和 Apple 分发设置一致。详见 [app-updates.md](app-updates.md)。
- **CLI**：手动运行 `Desktop package (Linux)` 之外，还要运行 `CLI package` 工作流（`.github/workflows/cli-package.yml`），它产出 macOS Universal、Linux x86_64 与 aarch64 的独立 `dshctl` 包。这些包的命名必须与 `dshctl self update` 的推导规则一致：`DSH-Connect-<版本>-cli-<平台>.tar.gz`。
- **分发内容**：只上传审核后的包、校验文件和适用的第三方声明。检查压缩包内的文件列表、图片和构建元数据，使用空白测试环境做一次安装或覆盖升级。
- **Docker 镜像**：`Dockerfile` 固定 Node/Rust 基础镜像摘要与 `docker/package-lock.json`；发布矩阵覆盖 Linux amd64、arm64，必须在各架构实际构建并运行真实 DSH 启动、健康与鉴权验收后才列出支持目标。部署、备份与升级步骤见 [docker.md](docker.md)。
