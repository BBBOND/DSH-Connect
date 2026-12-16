# Design

## Context

`dshctl serve` 是服务管家：持有 `service.lock`，启动 `dsh --profile web --host 127.0.0.1 --port 0`，解析启动 URL、bootstrap 上游 cookie，并在网关端口提供代理与控制 socket。`dshctl dsh install` 以非阻塞 `service.lock` 拒绝运行中的安装，`npm install -g` 覆盖全局前缀。桌面「DSH 更新」页在服务运行时禁用所有安装按钮。

实测：安装 `@deepseek-ai/dsh@0.3.0-rc.3` 到临时前缀耗时 370 s，占 751 MB；装好的 `node_modules/.bin/dsh --version` 正常。因此把安装与停服务串行是不可接受的。

## Goals / Non-Goals

**Goals**

- 一个「更新」按钮和一条 CLI 命令完成升级。
- 下载安装不占用停机窗口；停机只保留网关重启（受 DSH 启动时间约束）。
- 新版启动失败不把用户留在停止态。
- 已有全局 `dsh` 安装方式仍可用（未选运行时则回退 PATH）。

**Non-Goals**

- 不在运行中覆盖全局 npm 前缀的 `dsh`。
- 不做蓝绿热切换（gateway 不重启、旧连接保持）；那是后续可选项。
- 不支持并发更新或并发安装。

## Decisions

### D1. 版本化运行时目录

每次安装到 `<state>/runtimes/<version>/`（`npm install --prefix`），先写入 `<state>/runtimes/.staging-<version>-<pid>/`，校验 `--version` 后原子 rename 到位。选中版本记录在 `<state>/runtime.json`（`{version, binary}`），文件权限沿用 state 目录的 0700/0600 约束。

### D2. 二进制解析优先级

`effective_dsh_bin(explicit, state)`：显式 `--dsh-bin` / `DSHCTL_DSH_BIN` 优先；否则读 `runtime.json` 的 `binary`；否则 `dsh`（PATH）。`Cli.dsh_bin` 从带默认值的 `PathBuf` 改为 `Option<PathBuf>` 以区分显式与默认。`dsh install/update` 在显式指定二进制时拒绝执行（保持原 `install` 的限制语义）。

### D3. update 顺序

1. 获取 `dsh-install.lock`（非阻塞，避免两个安装/更新并行）。
2. 解析目标版本（参数或 `npm view @deepseek-ai/dsh version`）。
3. 读取运行状态；目标已等于运行中或选中版本则返回 `updated:false`。
4. `stage_runtime`：已有可用的同版本运行时直接复用，否则安装到 staging 并校验。
5. 若之前在运行：`service::stop`（发 control stop，等待 `service.lock` 释放，已有 8 秒上限）。
6. `save_active_dsh(Some(target))`。
7. 若之前在运行：用新二进制 `service::start(..., Default::default())`（读取已保存网关选项，端口与 URL 不变）。
8. 若第 7 步失败：`save_active_dsh(previous_runtime)` 并用原二进制重新 `start`；返回带回滚说明的错误。

### D4. 失败处理

- 停服务前的安装/校验失败：旧服务完全未受影响。
- 停服务后选择运行时写入失败：尝试用原二进制重启，返回错误。
- 新版本启动失败：恢复 `runtime.json` 并用原二进制重启；若原版本也起不来，错误同时包含两次原因。

### D5. 桌面端

`Work::Update(version)` → `dshctl dsh update <version> --json` → `snapshot`。失败也走 `snapshot(Some(error))` 刷新状态，前缀文案改为「操作未完成。」。更新页在已安装版本 >= 当前渠道最新时不显示按钮，否则显示 Primary 的「更新」按钮（`busy` 时禁用）。服务运行时按钮仍可用；逐版本「安装」保持原条件，header 提示改为「更新会自动重启 DSH；单独安装版本需先停止 DSH」。

## Risks / Trade-offs

- 切换仍会断开已有 WebSocket/页面，状态与服务重启前一致；用户页可能需要重新连接或刷新。
- 运行时目录每个版本约 750 MB，会随多次升级累积（旧运行时不会自动清理）。
- `dshctl dsh install` 不再更新 PATH 上的全局 `dsh`（只改 dshctl 管理的运行时）；依赖终端直接执行新版 `dsh` 的用户需继续使用 `npm install -g`。
- 两个实例共享 `~/.dsh` profile 的问题未涉及（方案不在旧进程仍在时启动新 DSH）。

## Migration Plan

没有 `runtime.json` 的现网状态保持原行为：继续使用 PATH 上的 `dsh`。运行 `dsh update` 或 `dsh install` 后开始由 dshctl 管理版本；`--dsh-bin` 显式路径不受影响。

## Open Questions

- 是否提供旧运行时清理命令（例如保留最近 N 个版本）。
- 是否在更新完成后自动刷新已打开的工作区窗口。
