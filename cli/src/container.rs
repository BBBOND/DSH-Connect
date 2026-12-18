//! 容器镜像管理模式。
//!
//! 发行镜像以 Cargo feature `container` 编译，运行层内的可执行文件与 DSH
//! 运行时都由镜像决定。该模式下：
//! - 只使用镜像内固定的 DSH 二进制（允许覆盖为镜像内的另一个固定路径）；
//! - 忽略状态卷里遗留的 `runtime.json`；
//! - 拒绝本地/远程运行时变更与 CLI 自更新；
//! - 不启动后台 npm 检查，远程更新接口报告镜像管理。
//!
//! `DSHCTL_CONTAINER_MODE=1` 供本地测试和隔离验证启用同一策略；发行镜像不依赖
//! 该环境变量，因为 feature 在编译期已打开。

use std::path::{Component, Path, PathBuf};

use anyhow::{Result, ensure};

/// 镜像内固定的 DSH 可执行文件。
pub const FIXED_DSH_BIN: &str = "/opt/dsh/bin/dsh";
/// 镜像内 DSH 安装前缀；显式 `--dsh-bin` / `DSHCTL_DSH_BIN` 只能指向这里。
pub const DSH_ROOT: &str = "/opt/dsh";
/// 工作区起始目录（与 Dockerfile / Compose 一致）。
pub const DEFAULT_WORKSPACE: &str = "/workspace";

pub const SELF_UPDATE_REJECTED: &str =
    "当前 dshctl 由容器镜像管理，不能自更新；请拉取或构建新镜像后重建容器（可用 dshctl self check 检查版本）";
pub const RUNTIME_CHANGE_REJECTED: &str =
    "当前 dshctl 由容器镜像管理，不能安装或切换 DSH 运行时；请更新镜像以更换 DSH 版本（可用 dshctl dsh version 查看当前版本）";
pub const REMOTE_UPDATE_UNSUPPORTED: &str =
    "this gateway runs from a container image; replace the image to upgrade DSH";

/// 当前进程是否运行在镜像管理模式。
pub fn enabled() -> bool {
    cfg!(feature = "container")
        || std::env::var_os("DSHCTL_CONTAINER_MODE").is_some_and(|value| value == "1")
}

/// 解析镜像管理模式下的 DSH 可执行文件。
///
/// 未显式指定时返回镜像固定路径。显式指定（`--dsh-bin` 或 `DSHCTL_DSH_BIN`）
/// 只允许指向镜像内的 `/opt/dsh` 前缀，不能借此切回宿主或可写卷里的路径。
///
/// debug 构建（单元/集成测试与本地开发）可用 `DSHCTL_CONTAINER_DSH_ROOT` 指定
/// 隔离测试根目录；发行镜像以 `--release --features container` 构建，
/// `debug_assertions` 关闭，始终使用固定的 `/opt/dsh`。
pub fn dsh_bin(explicit: Option<&Path>) -> Result<PathBuf> {
    let root = dsh_root();
    let fixed = root.join("bin/dsh");
    match explicit {
        None => Ok(fixed),
        Some(path) => {
            ensure!(
                path.is_absolute(),
                "容器镜像模式下 --dsh-bin/DSHCTL_DSH_BIN 必须是镜像内的绝对路径（{} 下）",
                root.display()
            );
            ensure!(
                !path
                    .to_string_lossy()
                    .split('/')
                    .any(|segment| segment == "." || segment == ".."),
                "容器镜像模式下 --dsh-bin/DSHCTL_DSH_BIN 不能包含相对路径片段"
            );
            ensure!(
                !path
                    .components()
                    .any(|component| matches!(component, Component::ParentDir | Component::CurDir)),
                "容器镜像模式下 --dsh-bin/DSHCTL_DSH_BIN 不能包含相对路径片段"
            );
            ensure!(
                path.starts_with(&root),
                "容器镜像模式下只允许使用镜像内的 DSH 固定路径（{}）；不能指向 {}",
                fixed.display(),
                path.display()
            );
            Ok(path.to_path_buf())
        }
    }
}

fn dsh_root() -> PathBuf {
    if cfg!(debug_assertions)
        && let Some(root) = std::env::var_os("DSHCTL_CONTAINER_DSH_ROOT")
            .map(PathBuf::from)
            .filter(|root| root.is_absolute())
    {
        return root;
    }
    PathBuf::from(DSH_ROOT)
}

/// 工作区起始目录：容器默认 `/workspace`，可用 `DSHCTL_WORKSPACE` 覆盖为绝对路径。
pub fn workspace_dir() -> Option<PathBuf> {
    let dir = std::env::var_os("DSHCTL_WORKSPACE")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .unwrap_or_else(|| PathBuf::from(DEFAULT_WORKSPACE));
    dir.is_dir().then_some(dir)
}

/// 统一的拒绝提示。
pub fn reject_runtime_change() -> anyhow::Error {
    anyhow::anyhow!(RUNTIME_CHANGE_REJECTED)
}

/// 启动时检查并提示卷内遗留的宿主运行时选择：不执行，只留诊断。
pub fn note_ignored_runtime(active: Option<&crate::state::ActiveDsh>) {
    if let Some(active) = active {
        eprintln!(
            "容器镜像管理模式：忽略状态目录中遗留的运行时选择 {}（{}），使用镜像固定运行时 {}",
            active.version,
            active.binary.display(),
            dsh_bin(None).map(|path| path.display().to_string()).unwrap_or_else(|_| FIXED_DSH_BIN.into())
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fixed_runtime_is_used_by_default() {
        assert_eq!(dsh_bin(None).unwrap(), PathBuf::from(FIXED_DSH_BIN));
    }

    #[test]
    fn overrides_must_stay_inside_the_image_runtime_root() {
        assert_eq!(
            dsh_bin(Some(Path::new("/opt/dsh/versions/0.3.0/bin/dsh"))).unwrap(),
            PathBuf::from("/opt/dsh/versions/0.3.0/bin/dsh")
        );
        for path in [
            "/usr/local/bin/dsh",
            "/home/dsh/.dshctl/runtimes/0.3.0/node_modules/.bin/dsh",
            "/opt/dsh-evil/bin/dsh",
            "/opt/dsh/../bin/dsh",
            "/opt/dsh/./bin/dsh",
            "dsh",
            "opt/dsh/bin/dsh",
        ] {
            assert!(dsh_bin(Some(Path::new(path))).is_err(), "{path}");
        }
    }
}