# 0.7.0 分组件发布说明模板

从 0.7.0 起，DSH Connect 的四个组件分别在同一个 GitHub 仓库发布独立 tag 与 Release：

| 组件 | Tag | Release 标题 | 发布资产 |
| --- | --- | --- | --- |
| CLI | `cli-v0.7.0` | DSH Connect CLI 0.7.0 | macOS Universal、Linux x86_64、Linux aarch64 的 `dshctl` 包与 `.sha256` |
| Desktop | `desktop-v0.7.0` | DSH Connect Desktop 0.7.0 | macOS Universal DMG、Linux x86_64/aarch64 桌面包与 `.sha256` |
| Android | `android-v0.7.0` | DSH Connect Android 0.7.0 | 通用签名 APK 与 `.sha256` |
| iOS | `ios-v0.7.0` | DSH Connect iOS 0.7.0 | 仅源码发布，不提供 IPA/预编译包 |
| 旧版迁移 | `v0.7.0` | DSH Connect 0.7.0 迁移说明 | 与 CLI/Desktop/Android 同批的 7 个旧命名二进制 + 7 个 `.sha256`（共 14 个，旧客户端兼容） |

发布顺序：四个组件先完成 tag/Release，`v0.7.0` 迁移 Release **最后**创建（确保旧客户端访问 `releases/latest` 时看到迁移说明）。每份发布说明在发布前把 `<SHA-256>` 占位替换为实际摘要，并用 `scripts/verify-release.py` 校验。

- [CLI 发布说明模板](cli-v0.7.0.md)
- [Desktop 发布说明模板](desktop-v0.7.0.md)
- [Android 发布说明模板](android-v0.7.0.md)
- [iOS 发布说明模板](ios-v0.7.0.md)
- [v0.7.0 旧版迁移 Release 模板](v0.7.0-migration.md)

校验示例（完整参数见 [docs/RELEASING.md](../RELEASING.md)）：

```sh
# 先把模板中的 <SHA-256> 等占位替换为实际值，再作为 --release-notes 传入
python3 scripts/verify-release.py --component cli --tag cli-v0.7.0 \
  --repo . --commit "$(git rev-parse cli-v0.7.0^{commit})" --assets-dir release-assets \
  --release-notes release-notes-cli-v0.7.0.md
```
