# staged-dsh-update Specification

## Purpose
`dshctl` 在旧服务运行时把新版本预装到独立运行时目录，校验后短暂停止、切换并重启，启动失败自动回滚到原版本；桌面端与 CLI 共用同一升级流程。
## Requirements
### Requirement: 运行期间预装新版本

`dshctl dsh update` SHALL 在旧服务继续运行时把目标版本安装到 state 目录下的 `runtimes/<version>/` 私有目录，MUST NOT 在更新过程中改写全局 npm 前缀或正在运行的旧版本文件。

#### Scenario: 运行中更新不阻塞旧服务
- **WHEN** DSH 正在运行，用户执行 `dshctl dsh update 0.3.0-rc.3`
- **THEN** 目标版本安装完成前旧服务保持可用，安装目录位于 `~/.dshctl/runtimes/0.3.0-rc.3/`

#### Scenario: 校验不一致中止
- **WHEN** 新装二进制报告版本与目标版本不一致
- **THEN** 安装失败且不切换运行时，旧服务不受影响

### Requirement: 短暂切换并重启

新版本校验通过后，`dshctl dsh update` SHALL 先停止旧服务、把选中的运行时设为新版本、再启动新服务；之前未运行时不自动启动。切换前后网关监听地址与已发布 URL SHALL 保持不变。

#### Scenario: 升级后状态
- **WHEN** 运行中升级成功
- **THEN** `status --json` 的 `dsh_version` 为目标版本，`listen` 与 `urls` 与升级前一致

#### Scenario: 未运行时的更新
- **WHEN** 服务未运行，用户执行 `dshctl dsh update <version>`
- **THEN** 命令安装并选中目标版本但不启动服务，报告 `restarted:false`

### Requirement: 新版本启动失败自动回滚

新版本在切换后启动失败时，`dshctl dsh update` MUST 恢复原来的选中运行时并用原二进制重新启动，错误信息 MUST 说明已回滚。

#### Scenario: 坏版本回滚
- **WHEN** target 能安装但启动时退出
- **THEN** 命令以非零状态结束、stderr 包含回滚说明，`status --json` 显示原版本仍在运行

### Requirement: 幂等与报告

目标版本已等于当前运行的版本时 SHALL 不重启并返回 `updated:false`。`--json` SHALL 输出 `{"updated","previous","version","restarted"}`。

#### Scenario: 重复更新
- **WHEN** 已运行目标版本时再次执行 `dshctl dsh update <version> --json`
- **THEN** 返回 `updated:false` 且服务没有被重启

### Requirement: 生效二进制解析

`dshctl dsh version`、`dshctl start`、`dshctl serve` SHALL 使用同一解析规则：显式 `--dsh-bin` 或 `DSHCTL_DSH_BIN` 优先，其次 `runtime.json` 选中的运行时，否则 PATH 上的 `dsh`。

#### Scenario: 选中运行时后版本查询
- **WHEN** `runtime.json` 选中 `0.3.0-rc.3` 且未传 `--dsh-bin`
- **THEN** `dshctl dsh version` 输出该运行时的版本，`dshctl start` 也使用它

### Requirement: 安装需停止服务

`dshctl dsh install <version>` SHALL 仍要求服务已停止；它把版本安装到同一运行时目录并设为选中版本。

#### Scenario: 运行中拒绝安装
- **WHEN** 服务正在运行时执行 `dshctl dsh install <version>`
- **THEN** 命令报错并提示先停止服务，不改变运行时

### Requirement: 更新期间互斥

同时只能进行一个安装或更新；第二个 `dshctl dsh install/update` SHALL 立即失败并提示已有安装或更新在进行。

#### Scenario: 并发更新被拒绝
- **WHEN** 一个更新占着安装锁时再次执行 install/update
- **THEN** 第二条命令失败，不修改任何运行时文件

### Requirement: 桌面端更新按钮

桌面端「DSH 更新」页 SHALL 在已安装版本低于当前渠道最新版本时显示「更新」按钮；点击调用 `dshctl dsh update <最新版本> --json`，忙时禁用，完成后刷新已安装版本与服务状态。逐版本「安装」保留且仍要求服务停止。

#### Scenario: 一键更新
- **WHEN** 服务运行中且存在更新的版本，用户点击「更新」
- **THEN** 桌面端通过 CLI 完成预装、切换、重启，页面显示新的已安装版本

#### Scenario: 已是最新
- **WHEN** 已安装版本不低于当前渠道最新版本
- **THEN** 不显示「更新」按钮

