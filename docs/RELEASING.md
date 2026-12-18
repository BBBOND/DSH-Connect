# 构建、测试与公开发布

## 分组件发布（0.7.0 起）

从 0.7.0 起，CLI、Desktop、Android、iOS 使用各自的 tag 与 GitHub Release；`v0.7.0` 迁移卡仅作为旧客户端兼容入口，携带与 CLI/Desktop/Android 组件同批的旧命名 7 个二进制与 7 个 `.sha256` 供只认仓库级 latest 的老客户端迁移，新客户端忽略该卡。所有 tag 指向执行发布的 main 提交；组件版本均为稳定 `X.Y.Z`（不发布 `-rc`/`-beta` 等预发布资产）。本地没有 Docker 时不要声称镜像已发布：**Docker 只调研/提供本地部署文档，本次不发布 GHCR 或其它镜像仓库制品**。

### Tag、Release 与资产命名

| 组件 | Tag / Release | 0.7.0 版本/构建号 | 必须上传的资产（每个都配同名 `.sha256`） |
| --- | --- | --- | --- |
| CLI | `cli-v0.7.0` | `0.7.0` | `DSH-Connect-0.7.0-cli-macos-universal.tar.gz`、`DSH-Connect-0.7.0-cli-linux-x86_64.tar.gz`、`DSH-Connect-0.7.0-cli-linux-aarch64.tar.gz` |
| Desktop | `desktop-v0.7.0` | `desktop` 0.7.0 / macOS `CFBundleVersion=7000` | `DSH-Connect-0.7.0-macos-universal.dmg`、`DSH-Connect-0.7.0-linux-x86_64.tar.gz`、`DSH-Connect-0.7.0-linux-aarch64.tar.gz` |
| Android | `android-v0.7.0` | `versionName=0.7.0` / `versionCode=26` | `DSH-Connect-0.7.0-android-release.apk` |
| iOS（源码渠道） | `ios-v0.7.0` | `MARKETING_VERSION=0.7.0` / `CURRENT_PROJECT_VERSION=19` | 无二进制资产（仅源码与发布说明，不提供 IPA） |
| 旧版迁移 | `v0.7.0`（最后创建） | `0.7.0` | 与 CLI/Desktop/Android 组件同批的 7 个旧命名二进制 `DSH-Connect-0.7.0-*` + 7 个 `.sha256`（共 14 个，见 [迁移模板](releases/v0.7.0-migration.md)） |

资产名与 `docs/app-updates.md` 的客户端契约一致：CLI 包内只有 `dshctl`、`LICENSE`、`THIRD_PARTY_NOTICES.md`；Linux 桌面包顶层目录为 `DSH-Connect-0.7.0-linux-<arch>/`；macOS 通用包只发布 `macos-universal.dmg`（`arm64`/`x86_64` 单架构 DMG 只在确有需要时作为回退资产，且需逐项校验）；Android 包为四 ABI 通用签名 APK。

### 版本与构建号同步位置

发布前由对应组件提交同步版本文件，并用 tag 校验；发布基础设施不修改这些文件：

| 组件 | 权威版本来源 | 0.7.0 期望 |
| --- | --- | --- |
| CLI | `cli/Cargo.toml` + `cli/Cargo.lock`（`dshctl`） | `0.7.0` |
| Desktop | `desktop/Cargo.toml` + `desktop/Cargo.lock`（`dsh-desktop`）；内嵌 `dshctl` 沿用本提交 CLI 版本 | `0.7.0`；构建号 `major*1_000_000 + minor*1_000 + patch = 7000` |
| Android | `android/app/build.gradle.kts` 的 `versionName` / `versionCode` | `0.7.0` / `26`（下一次递增 at least 27） |
| iOS | `ios/project.yml` 的 `MARKETING_VERSION` / `CURRENT_PROJECT_VERSION` | `0.7.0` / `19` |

`scripts/verify-release.py` 在给出 `--repo` 时直接读取 tag 指向提交里的这些文件并核对，因此不要在 tag 之后改版本文件；需要修复版本时先更新提交并重新打 tag。

### 发布顺序

1. 确认版本/CHANGELOG/发布说明模板已提交到 `main`，工作树干净；运行构建与回归（见下）。
2. 先创建四组件 tag：`cli-v0.7.0`、`desktop-v0.7.0`、`android-v0.7.0`、`ios-v0.7.0`。标签会触发对应 workflow 的严格版本断言：`cli-package.yml`、`desktop-linux.yml`、`android.yml`、`ios.yml` 分别校验 `cli-v*`/`desktop-v*`/`android-v*`/`ios-v*` 与源码版本、tag 格式、发布说明模板存在性，并执行资产命名/文件清单/校验和断言；main 分支 push 与 PR 的原有路径行为保持不变。
3. 构建并收集资产：
   - CLI：`CLI package` 在 macOS Universal 与 Linux x86_64/aarch64 产出三个 tar.gz；tag 构建末尾的 `verify-release` job 会下载三份 artifact 并运行 `scripts/verify-release.py`。
   - Desktop：Linux 由 `Desktop package (Linux)` 产出两个 tar.gz；macOS 在已配置 Developer ID/公证的 Mac 上运行 `desktop/package-macos.sh`（0.7.0 不要用无签名的临时包冒充公开发布）。在当前没有发行凭据的环境，macOS 签名/公证只能保留为未验证事项，不能伪造结果。
   - Android：使用本机忽略的 `android/keystore.properties` 在受控环境构建 signed release APK（CI 只跑单测/清单断言与 tag 检查，不持有发布签名）；确认资产名与 `DSH-Connect-0.7.0-android-release.apk` 一致。
   - iOS：仅源码 tag/Release，不上传 IPA。
4. 在 GitHub 创建四个组件 Release 并按上表上传资产 + `.sha256`（iOS 只写发布说明，不传二进制）。发布说明可直接使用 [docs/releases/](releases/) 模板，并把 `<SHA-256>` 等占位替换为实际值。
5. 把 `docs/releases/*.md` 复制/填写为实际发布说明（替换 `<SHA-256>` 等占位，例如存为 `release-notes/<tag>.md`），然后分别校验每个组件 Release 的下载目录（脚本会在任一检查失败时以非零退出码失败）：
   ```sh
   # CLI（可在 Linux/macOS 运行；脚本内置 ELF/Mach-O 头解析）
   python3 scripts/verify-release.py --component cli --tag cli-v0.7.0 \
     --repo . --commit "$(git rev-parse cli-v0.7.0^{commit})" \
     --assets-dir release-assets/cli --release-notes release-notes/cli-v0.7.0.md

   # Desktop：DMG 内容校验需要 macOS 的 hdiutil，因此在 Mac 上执行
   python3 scripts/verify-release.py --component desktop --tag desktop-v0.7.0 \
     --repo . --commit "$(git rev-parse desktop-v0.7.0^{commit})" \
     --assets-dir release-assets/desktop --release-notes release-notes/desktop-v0.7.0.md

   # Android：需要 apksigner/aapt2（Android build-tools）
   python3 scripts/verify-release.py --component android --tag android-v0.7.0 \
     --repo . --commit "$(git rev-parse android-v0.7.0^{commit})" \
     --assets-dir release-assets/android --release-notes release-notes/android-v0.7.0.md \
     --android-cert-sha256 "$ANDROID_CERT_SHA256"

   # iOS 源码发布（无二进制资产）
   python3 scripts/verify-release.py --component ios --tag ios-v0.7.0 \
     --repo . --commit "$(git rev-parse ios-v0.7.0^{commit})" --source-only

   # 旧版迁移卡：与 CLI/Desktop/Android 同批的 7 个二进制 + 7 个 .sha256（共 14 个资产）
   python3 scripts/verify-release.py --component migration --tag v0.7.0 \
     --repo . --commit "$(git rev-parse v0.7.0^{commit})" \
     --assets-dir release-assets/migration --android-cert-sha256 "$ANDROID_CERT_SHA256" \
     --release-notes release-notes/v0.7.0-migration.md
   ```
   脚本还支持 `--source-only`（构建前只查 tag/提交/源码版本/构建号/发布说明模板）、`--json`（机器可读结果）、`--require-developer-id` / `--expected-team-id` / `--require-notarized`（Desktop DMG 的签名/公证门槛）；失败返回 1，参数错误返回 2。Desktop 在非 macOS 主机上无法挂载 DMG，应只在 macOS 做完整校验。
6. **最后**创建 `v0.7.0` 迁移 Release（非预发布、非 draft、正文用 `docs/releases/v0.7.0-migration.md`），并上传与 CLI/Desktop/Android 组件 Release **同一批**的 7 个旧命名二进制 `DSH-Connect-0.7.0-*` 及各自 `.sha256`（共 14 个；不要重新构建或使用 0.6.18 旧包）。这样旧客户端访问 `releases/latest` 会先看到迁移说明并可下载精确旧命名资产；四个组件 Release 已存在并可被新版组件发现逻辑按前缀找到。发布后核对 `releases/latest` 重定向到 `v0.7.0`、四个组件 tag 的 commit 与资产清单，以及迁移卡 14 个资产的摘要与组件卡同批文件一致。

### 旧版迁移 Release 与白名单

旧客户端（<=0.6.18）使用 `releases/latest` / `vX.Y.Z` 路径，无法理解 `cli-v0.7.0` 等组件 tag。迁移方案：

- **旧 tag 白名单**：`v0.7.0`（本次迁移卡）与 `v0.6.18`（最后历史稳定版）是旧版兼容入口；不使用其它 `v*` tag 承载组件包，0.7.0 之后不再发布新的 `v*` 资产 Release。
- `v0.7.0` 迁移 Release 携带**与 CLI/Desktop/Android 组件 Release 同批**的 7 个旧命名二进制 `DSH-Connect-0.7.0-*` 及 7 个同名 `.sha256`（共 14 个，不重新构建、不使用 0.6.18 旧包），供只认仓库级 latest 的旧客户端按自身平台/架构下载迁移；不包含 IPA。旧客户端缺少精确匹配资产/校验文件或校验不通过时只显示可信发布页/手工指引，不会下载错误包。用户也可按迁移说明到 `cli-v0.7.0` / `desktop-v0.7.0` / `android-v0.7.0` / `ios-v0.7.0` 手动安装。
- 新客户端只按 `cli-v` / `desktop-v` / `android-v` / `ios-v` 前缀读取组件 Release，忽略 `v0.7.0` 迁移卡、其它组件与预发布/draft；旧 tag 白名单用于限定的兼容回退。

### 更新发现与资产规则

各端通过 GitHub Releases API 分页读取本组件前缀的 Release，跳过 draft、prerelease、带 `-rc` 等预发布标识的 tag、错误前缀和版本不合法项，按 SemVer 取最大稳定版本；比较/显示使用去掉组件前缀的版本号，Release 链接与下载 URL 保留真实 tag。CLI 仍输出兼容的 `current/latest/available/release_url/assets` 字段；桌面端直接查询 `desktop-v` 组件 Release；Android 查询 `android-v` 并以 `ReleaseRedirect` 仅作旧版手工兼容；iOS 查询 `ios-v` 且保持源码渠道。详见 [app-updates.md](app-updates.md)。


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

- **macOS**：在干净的 Mac 构建账户或本地运行 `desktop/package-macos.sh`（产物属于 `desktop-v*` Desktop Release，不是 CLI Release）。脚本默认用 `DSH_MACOS_ARCH=universal` 同时构建 arm64 与 x86_64 并合成为通用二进制；也可指定 `arm64` 或 `x86_64` 出单一架构包。需要先 `rustup target add aarch64-apple-darwin x86_64-apple-darwin`。Rust 安装包中的程序可能保留源文件绝对路径，包括构建账户的主目录和 checkout 位置。检查最终 DMG 内的两个程序。需要重映射时，对工作树、Cargo 缓存和工具链路径配置 Rust 的 `--remap-path-prefix`，再检查实际产物。发行包必须设置 `DSH_CODE_SIGN_IDENTITY="Developer ID Application: …"`、`DSH_EXPECTED_TEAM_ID=<Apple Team ID>` 与 `DSH_NOTARY_PROFILE=<notarytool keychain profile>`，让脚本完成嵌套签名、Hardened Runtime、Team/designated requirement 核对、应用与 DMG 公证、staple、Gatekeeper 评估、最终 DMG 内完整 `.app` 两架构/签名/装订校验与 `.sha256` 校验；`CFBundleVersion` 按稳定 `X.Y.Z` 的 `major*1_000_000 + minor*1_000 + patch` 单调生成（0.7.0 为 `7000`，拒绝预发布及 minor/patch ≥ 1000）。仅本地调试可用 `DSH_SKIP_NOTARIZATION=1`，ad hoc 签名包不得作为公开发布验收。**0.7.0 当前已知限制：本仓库环境没有 Developer ID 证书/公证账号，真实签名、公证与跨 macOS 实测尚未验证。** 应用内更新当前仅提供手工 Finder 路径（旧版备份/安装事务/启动核对），自动替换需后续独立变更。应用内更新与 DMG 校验规则见 [app-updates.md](app-updates.md)。
- **Linux**：在 GitHub Actions 运行 `Desktop package (Linux)` 工作流（`.github/workflows/desktop-linux.yml`）；`desktop-v*` tag 也会触发同一构建并断言 tag 与 `desktop/Cargo.toml` 版本、资产命名、文件清单和 `.sha256`。矩阵会分别在 `ubuntu-24.04` 与 `ubuntu-24.04-arm` 上原生构建 x86_64 与 aarch64，打成 `DSH-Connect-<版本>-linux-<arch>.tar.gz` 并生成校验文件，产物在运行页的 Artifacts 中按架构下载（属于 Desktop Release）。本地构建同样可行，但需要 GTK 3、WebKitGTK 4.1、AppIndicator 与 xdotool 的开发包。
- **Android**：`android-v*` tag 触发 `Android` workflow 做 tag/源码版本断言、单测与 debug/store/GitHub release 清单断言；由于发布 keystore 不提交仓库，正式 signed release APK 需在本机/受控环境从 `android/keystore.properties` 构建并上传到 `android-v0.7.0` Release，资产名严格为 `DSH-Connect-0.7.0-android-release.apk` 并附同名 `.sha256`。用 `apksigner verify --print-certs` 核对证书摘要（与 `verify-release.py --android-cert-sha256` 一致），确认包名 `com.bbbond.dshapp`、versionName `0.7.0`、versionCode `26`、四 ABI（arm64-v8a/armeabi-v7a/x86/x86_64）与 minSdk 26。GitHub release 变体在 `src/release/AndroidManifest.xml` 声明 `REQUEST_INSTALL_PACKAGES`；未来商店构建用 `-PdshUpdateChannel=store`、移除该权限与 APK 交接入口。发布前用 `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin`，并在一台最低支持 API 与一台当前真机上用相同测试签名做覆盖升级验证。**0.7.0 已知限制：真机覆盖安装、授权拒绝/取消/策略阻止与进程替换回归尚未在本机验证。** 详见 [app-updates.md](app-updates.md)。
- **iOS**：0.7.0 为**源码渠道发布**（tag `ios-v0.7.0`，`MARKETING_VERSION=0.7.0` / `CURRENT_PROJECT_VERSION=19`），Release 不上传 IPA 或其它二进制资产；`ios-v*` tag 会触发 `iOS` workflow 校验源码版本/构建号和模拟器测试。公开源码可以用模拟器测试。发行 IPA 应使用对应团队签名，主应用、分享扩展和 Packet Tunnel 的能力与共享权限要一并确认。检查描述文件和签名标识中的可见信息。默认 `DSH_UPDATE_CHANNEL=source` 只显示发布说明与重新签名安装指引；只有配置 App Store / TestFlight 构建时才设置 `DSH_UPDATE_CHANNEL=appstore|testflight` 与官方 HTTPS `DSH_UPDATE_CHANNEL_URL`（`apps.apple.com` / `testflight.apple.com`），并与签名、描述文件和 Apple 分发设置一致。**0.7.0 已知限制：真实 App Store/TestFlight 渠道与签名真机验证不可用。** 详见 [app-updates.md](app-updates.md)。
- **CLI**：在 `cli-v*` tag 上由 `CLI package` 工作流产出 macOS Universal、Linux x86_64 与 aarch64 的独立 `dshctl` 包；tag 构建末尾的 `verify-release` job 会下载三份 artifact 并运行 `scripts/verify-release.py`。资产命名必须与 `dshctl self update` 的推导规则一致：`DSH-Connect-<版本>-cli-<平台>.tar.gz`，并与同名 `.sha256` 一起上传；包内文件清单严格为 `dshctl`、`LICENSE`、`THIRD_PARTY_NOTICES.md`。
- **分发内容**：只上传审核后的包、校验文件和适用的第三方声明。检查压缩包内的文件列表、图片和构建元数据，使用空白测试环境做一次安装或覆盖升级。
- **Docker 镜像**：**0.7.0 只调研与提供本地部署文档，不发布 GHCR/GitHub Docker 镜像或其它镜像仓库制品**，不新增 Docker 发布工作流。仓库内 `Dockerfile` 固定 Node/Rust 基础镜像摘要与 `docker/package-lock.json`；真实 linux/amd64、linux/arm64 `docker build` 与容器内 DSH 启动/健康/鉴权验收仍需 Docker 环境完成（本机无 Docker 时不得声称已验证）。部署、备份与升级步骤见 [docker.md](docker.md)。

## 0.7.0 已知未验证项（发布说明必须保留）

- **Docker**：多架构 `docker build`、`docker compose config/up/ps`、真实容器内 DSH/卷权限/健康探针/升级回退未在本机执行；不发布镜像制品。
- **Android 真机**：覆盖安装、安装授权、取消/失败/策略阻止、进程替换对账、最低 API 26 与当前真机实机验证未执行；instrumented APK fixture 测试仅编译未在设备运行。
- **macOS 发行**：Developer ID 证书、Hardened Runtime、公证/装订、Gatekeeper、真实 DMG 挂载+Finder 拖入/旧版备份恢复与菜单栏驻留退出未在发行凭据环境验证；当前公开仓库历史产物为 ad hoc 签名。
- **iOS Apple 渠道**：App Store/TestFlight 真实收据、签名真机渠道跳转与扩展权限未验证；0.7.0 只提供源码渠道，无预编译 IPA。
- **迁移 Release `v0.7.0`**：作为旧客户端白名单迁移卡，携带与 CLI/Desktop/Android 组件 Release 同一批的 7 个旧命名二进制与 7 个 `.sha256`（共 14 个，不重新构建）；iOS 无二进制资产，组件客户端忽略迁移卡。旧客户端缺少精确匹配资产或校验失败时仍需按发布页手工安装。
