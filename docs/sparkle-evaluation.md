# Sparkle 2 自动更新路径评估

## 结论

首期 **不启用** Sparkle 2 自动替换路径，macOS 使用已验证的 DMG + Finder 手工交接流程。原因：

- 仓库当前没有内嵌 Sparkle 2 框架，也没有签名的 Swift 桥接层（框架本身与内部 CLI 都需要随 `.app` 一起 Developer ID 签名并公证）。
- 没有可用的 HTTPS appcast、EdDSA 更新签名密钥和 Developer ID 公证签名链路；当前公开发行的 DMG 为 ad hoc 签名，无法用于自动更新身份校验。
- 设计要求的「先下载、验证完再确认」顺序、替换/首次启动失败的恢复路径，必须用真实签名预发行包和覆盖升级实测后才能启用；未实测前启用会违反恢复验收要求。

当前代码不保留未接线的 Sparkle 条件门或死代码；运行时始终走已验证的 DMG + Finder 手工路径（下载校验、Team/designated requirement 校验、旧版备份、安装事务记录、新版启动版本核对与手动恢复）。spec/design/proposal 已把本次桌面范围收敛为手工路径，不声称已实现自动替换。未来若立项启用 Sparkle 2，至少需要以下条件全部满足：

1. `framework_embedded`：Sparkle 2 框架已嵌入并随应用签名；
2. `developer_id_signed`：应用与嵌套层均由 Developer ID Application 签名并启用 Hardened Runtime；
3. `notarized`：应用与发行包已公证并装订；
4. `appcast_https`：HTTPS appcast；
5. `edsa_public_key`：配置了 EdDSA 公钥与更新签名；
6. `app_location_replaceable`：应用位于经验证可更新的位置（非只读映像、未被隔离重定位、目标目录可替换）；
7. `compatible_device`：设备与最低系统版本兼容。

未来启用必须另立变更，完成下面的验证并接入运行时能力探测与设置页；未满足条件前继续保持手工路径，不提供半成品自动更新开关。

## 启用前必须完成的验证（对应 tasks 4.3 / 4.4）

1. **框架与版本**：选定受维护的 Sparkle 2 版本，确认支持最低 macOS 版本（当前部署目标见 `desktop/package-macos.sh` 生成的 `LSMinimumSystemVersion`）、arm64 与 x86_64 Universal 以及当前 `.app` 打包/签名方式。
2. **签名覆盖**：验证 Sparkle 框架与 Swift 桥接层、`dsh-desktop`、`dshctl` 一并由 Developer ID 签名、Hardened Runtime 并公证；`codesign --verify --deep --strict`、`spctl` 与 `stapler validate` 通过。
3. **Appcast 与更新签名**：生成 HTTPS appcast，配置固定 `SUFeedURL` 与 `SUPublicEDKey`，用独立 EdDSA 私钥签名更新资产；验证签名异常、缺少公钥、非 HTTPS 或非预期主机时回落手工路径而不启动安装器。
4. **单调构建号**：跨版本使用严格递增的 `CFBundleVersion`（本仓库发布脚本已改为 `major*1_000_000 + minor*1_000 + patch`），验证升级与回退场景中不会误判版本。
5. **交互顺序**：验证 Sparkle 驱动支持「先下载并验证完再弹出确认」；确认后显示安装状态，安装器等待旧应用退出后替换并启动新版。若无法满足该顺序或恢复验收，保持手工路径。
6. **退出与进程行为**：验证菜单栏驻留模式下的正常退出、已运行 DSH 网关存活、连接资料与工作区文件可用，以及多实例/多安装位置时的行为（未验证前只允许单实例单交接）。
7. **失败与恢复**：用签名预发行包验证替换过程中失败、新版首次启动失败、旧 ad hoc 安装迁移；记录原包恢复、旧签名安装资产与数据兼容步骤。验证前不开放自动路径。
8. **状态核验**：独立于应用启动记录待安装事务，以新版本实际启动并读取 `CFBundleShortVersionString`/`CFBundleVersion` 确认成功后再清理待办。

完成全部验证后，再新增 Sparkle 配置/桥接层，接入运行时能力探测与设置页，并把 `start_download` / `confirm_install` 分流到经批准的 Sparkle 路径；手工 DMG 路径继续作为位置不可替换或缺少可信配置时的合法回落，现有手工路径的备份与事务核对继续保留。
