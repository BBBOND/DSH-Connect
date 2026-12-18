# 第三方声明

本项目采用 [MIT License](LICENSE)。第三方组件按其自身许可证分发；发布包应保留对应版权与许可证声明。

## iOS / macOS

- **WireGuardKit / WireGuard Apple**：MIT License。源码与许可证见 `ios/Vendor/WireGuardKit/`，来源见 `ios/Vendor/WireGuardKit/UPSTREAM.md`。
- **WireGuard Go bridge**：由 `ios/build-wireguard-go.sh` 在构建时从 vendored Go 模块编译，许可证随上游源码保留。

## Android

依赖版本由 `android/gradle/libs.versions.toml` 与 Gradle 锁定文件管理，包括 AndroidX、Material 3、Compose、Kotlin、WireGuard Tunnel、ZXing 等。完整依赖清单见 [THIRD_PARTY_NOTICES_ANDROID](THIRD_PARTY_NOTICES_ANDROID.md)；各依赖许可证以其发布包内声明为准。

## CLI / 桌面端

依赖版本由 `cli/Cargo.lock` 与 `desktop/Cargo.lock` 锁定，包括 Tokio、rustls、GPUI、wry 等。完整 crate 清单与许可证字段见 [THIRD_PARTY_NOTICES_CARGO](THIRD_PARTY_NOTICES_CARGO.md)；各 crate 的版权声明以 crates.io 发布包及本地 Cargo 注册表缓存为准。

其中 `xattr 0.2.3` 使用本地补丁版（[third_party/xattr-0.2.3](third_party/xattr-0.2.3/PATCH.md)）：上游在 Linux 上引用了 `libc` 不提供的 `ENOATTR`，补丁仅把该平台改为 `ENODATA`。该 crate 仍为 MIT / Apache-2.0，许可证原文随补丁目录保留。

## Docker 镜像

网关镜像运行层使用官方 `node:24.22.3-bookworm-slim`（内含 Node.js 及其许可证声明），并通过 `docker/package-lock.json` 固定安装 `@deepseek-ai/dsh@0.3.0-rc.4`（MIT）及其 665 个传递依赖；安装脚本仅通过 `docker/package.json#allowScripts` 批准的四个精确版本运行。npm 依赖许可证清单与需在发布前核对的 LGPL/MPL 平台包说明见 [THIRD_PARTY_NOTICES_NPM](THIRD_PARTY_NOTICES_NPM.md)。镜像内 `/usr/share/doc/dsh-connect/` 同时携带 `LICENSE`、本仓库所有第三方声明文件。

## 设计资料（仅文档，不随安装包分发）

- **Smartisan OS UI Kit (Unofficial)**：`design/smartisan/` 中的参考截图与图标，作者 Paix Chan，**CC BY 4.0**，来源 <https://www.figma.com/community/file/1419385240874679870>。
- **smartisan-ui-skill**：同一目录下的规范文档与网页参考实现，上游 <https://github.com/lemonteaau/smartisan-ui-skill>，**MIT**（全文见 `design/smartisan/LICENSE`）。
- 这两份资料只用于设计说明，**不进入任何安装包**；Smartisan / 锤子 / T 字标志是其权利人商标，本项目与其无关联。详见 [`design/smartisan/ATTRIBUTION.md`](design/smartisan/ATTRIBUTION.md)。

## 发布检查

发布前必须：

1. 核对最终包内第三方许可证文件是否齐全；
2. 保留 `ios/Vendor/WireGuardKit/COPYING`；
3. 若移除或替换依赖，重新生成本声明；
4. 不要将本机签名材料、真实 VPN 配置、设备令牌或真实工作区地址打进发布包。
