//! Staged DSH version management.
//!
//! `dshctl dsh update` never installs into the live global npm prefix while the
//! service is running: a release is first installed into a private, versioned
//! directory under the state dir, verified, and only then does the service
//! switch over. The supervisor restarts only the upstream on the same gateway listener (a few
//! seconds), not the minutes an `npm install` can take.

use std::{
    fs,
    os::unix::fs::DirBuilderExt,
    path::{Path, PathBuf},
    time::Duration,
};

use anyhow::{Context, Result, bail, ensure};
use semver::Version;
use serde::{Deserialize, Serialize};
use tokio::process::Command;

use crate::{
    DSH_PACKAGE, service,
    state::{ActiveDsh, State},
};

const INSTALL_TIMEOUT: Duration = Duration::from_secs(15 * 60);
const GROUP_KILL_WAIT: Duration = Duration::from_secs(5);

/// Summary printed by `dshctl dsh update --json`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct UpdateReport {
    pub updated: bool,
    pub previous: Option<String>,
    pub version: String,
    pub restarted: bool,
}

struct ProcessGroupGuard {
    pgid: libc::pid_t,
    armed: bool,
}

impl ProcessGroupGuard {
    fn kill(&self) {
        if self.armed {
            // Negative pid addresses the whole process group. The tracked
            // command is its own session and process-group leader.
            unsafe {
                libc::kill(-self.pgid, libc::SIGKILL);
            }
        }
    }
}

impl Drop for ProcessGroupGuard {
    fn drop(&mut self) {
        self.kill();
    }
}

/// Run a command as its own session/process-group leader so a timeout kills
/// npm *and* any lifecycle scripts or other descendants it started. On timeout
/// the direct child is still reaped before returning; the guard retries the
/// group kill on every error/cancellation unwind path.
async fn run_grouped_command(
    mut command: Command,
    timeout: Duration,
    label: &str,
) -> Result<std::process::ExitStatus> {
    command.kill_on_drop(true);
    unsafe {
        command.pre_exec(|| {
            if libc::setsid() == -1 {
                Err(std::io::Error::last_os_error())
            } else {
                Ok(())
            }
        });
    }
    let mut child = command.spawn().with_context(|| format!("run {label}"))?;
    let pid = child.id().context("running command has no process id")?;
    let mut group = ProcessGroupGuard {
        pgid: pid as libc::pid_t,
        armed: true,
    };
    match tokio::time::timeout(timeout, child.wait()).await {
        Ok(result) => {
            let status = result.with_context(|| format!("wait for {label}"))?;
            group.armed = false;
            Ok(status)
        }
        Err(_) => {
            group.kill();
            let reaped = tokio::time::timeout(GROUP_KILL_WAIT, child.wait()).await;
            let suffix = if matches!(reaped, Ok(Ok(_))) {
                ""
            } else {
                " (direct child did not exit within 5s)"
            };
            // Keep the guard armed until function exit to retry the group kill
            // if a process appeared just after the first signal.
            bail!(
                "{label} timed out after {}s; killed its process group{suffix}",
                timeout.as_secs()
            );
        }
    }
}

fn runtimes_dir(state: &State) -> PathBuf {
    state.dir().join("runtimes")
}

fn runtime_dir(state: &State, version: &str) -> PathBuf {
    runtimes_dir(state).join(version)
}

pub(crate) fn runtime_binary(state: &State, version: &str) -> PathBuf {
    runtime_dir(state, version).join("node_modules/.bin/dsh")
}

/// The binary `dshctl` should use: an explicitly requested `--dsh-bin` wins,
/// then the runtime selected by `dshctl dsh install/update`, then `dsh` on PATH.
///
/// In container image mode the runtime is fixed inside the image; a saved
/// `runtime.json` from a host volume is ignored, and an explicit override is
/// only accepted when it points inside the image's fixed runtime root.
pub fn effective_dsh_bin(explicit: Option<&Path>, state: &State) -> Result<PathBuf> {
    if crate::container::enabled() {
        return crate::container::dsh_bin(explicit);
    }
    if let Some(explicit) = explicit {
        return Ok(explicit.to_path_buf());
    }
    match state.active_dsh()? {
        Some(active) => Ok(active.binary),
        None => Ok(PathBuf::from("dsh")),
    }
}

/// Latest version of `@deepseek-ai/dsh` published on the npm registry.
pub async fn latest_published() -> Result<Version> {
    let output = Command::new("npm")
        .args(["view", DSH_PACKAGE, "version"])
        .output()
        .await
        .context("run npm view")?;
    ensure!(
        output.status.success(),
        "npm view failed: {}",
        String::from_utf8_lossy(&output.stderr).trim()
    );
    let text = String::from_utf8(output.stdout)?;
    let text = text.trim();
    Version::parse(text).with_context(|| format!("unrecognized DSH version from npm: {text}"))
}

/// Install `version` into `runtimes/<version>` unless that directory already
/// holds a working binary for the same version. Existing runtimes and the
/// global npm prefix are never touched while an install is in flight.
pub async fn stage_runtime(state: &State, version: &Version) -> Result<PathBuf> {
    ensure!(
        !crate::container::enabled(),
        "{}",
        crate::container::RUNTIME_CHANGE_REJECTED
    );
    let version_text = version.to_string();
    let runtimes = runtimes_dir(state);
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(&runtimes)
        .context("create DSH runtimes directory")?;
    let binary = runtime_binary(state, &version_text);
    if binary.is_file()
        && service::version(&binary).await.ok().as_deref() == Some(version_text.as_str())
    {
        return Ok(binary);
    }

    let staging = runtimes.join(format!(".staging-{}-{}", version_text, std::process::id()));
    let _ = fs::remove_dir_all(&staging);
    fs::DirBuilder::new()
        .mode(0o700)
        .create(&staging)
        .context("create DSH staging directory")?;

    let installed = async {
        let mut command = Command::new("npm");
        command
            .args(["install", "--prefix"])
            .arg(&staging)
            .args(["--no-audit", "--no-fund"])
            .arg(format!("{DSH_PACKAGE}@{version_text}"));
        let status = run_grouped_command(command, INSTALL_TIMEOUT, "npm install").await?;
        ensure!(status.success(), "npm install failed ({status})");
        let staged = staging.join("node_modules/.bin/dsh");
        let actual = service::version(&staged)
            .await
            .context("verify the staged DSH binary")?;
        ensure!(
            actual == version_text,
            "npm installed DSH {actual}, expected {version_text}"
        );
        Ok::<(), anyhow::Error>(())
    }
    .await;
    if let Err(error) = installed {
        let _ = fs::remove_dir_all(&staging);
        return Err(error);
    }

    let destination = runtime_dir(state, &version_text);
    let _ = fs::remove_dir_all(&destination);
    fs::rename(&staging, &destination).context("move staged DSH runtime into place")?;
    Ok(runtime_binary(state, &version_text))
}

/// Make `version` the selected runtime for future starts without restarting
/// anything. Used by `dshctl dsh install` once the service is known stopped.
pub fn select_runtime(state: &State, version: &Version, binary: &Path) -> Result<()> {
    ensure!(
        !crate::container::enabled(),
        "{}",
        crate::container::RUNTIME_CHANGE_REJECTED
    );
    state.save_active_dsh(Some(&ActiveDsh {
        version: version.to_string(),
        binary: binary.to_path_buf(),
    }))
}

/// The worker only stages. Once handed off, the existing supervisor owns
/// shutdown, restart, health verification, rollback and the terminal job write.
pub async fn update(
    state: &State,
    effective_bin: &Path,
    target: Option<Version>,
    remote: Option<(&str, &str)>,
) -> Result<UpdateReport> {
    ensure!(
        !crate::container::enabled(),
        "{}",
        crate::container::RUNTIME_CHANGE_REJECTED
    );
    let _install = state
        .lock("dsh-install.lock", true)
        .context("another DSH install or update is already running")?;
    let running = service::status(state).await?;
    let _stopped = if running.is_none() {
        ensure!(
            remote.is_none(),
            "the original gateway is no longer running"
        );
        Some(
            state
                .lock("service.lock", true)
                .context("service is starting or stopping")?,
        )
    } else {
        None
    };
    let instance = if running.is_some() {
        let (instance, current) = service::update_instance(state).await?;
        ensure!(
            running
                .as_ref()
                .is_some_and(|initial| initial.upstream == current.upstream
                    && initial.listen == current.listen
                    && initial.dsh_version == current.dsh_version),
            "the original gateway changed"
        );
        if let Some((_, expected)) = remote {
            ensure!(instance == expected, "the original gateway changed");
        }
        Some(instance)
    } else {
        None
    };
    let target = match target {
        Some(version) => version,
        None => latest_published().await?,
    };
    let version = target.to_string();
    let previous = match running {
        Some(report) => Some(report.dsh_version),
        None => service::version(effective_bin).await.ok(),
    };
    if previous.as_deref() == Some(version.as_str()) {
        ensure!(remote.is_none(), "remote update requires a newer target");
        return Ok(UpdateReport {
            updated: false,
            previous,
            version,
            restarted: false,
        });
    }
    if let Some((id, _)) = remote {
        crate::update::set_job_state(state, id, crate::update::JobState::Staging)?;
    }
    if instance.is_some() && runtime_dir(state, &version).exists() {
        ensure!(
            service::version(&runtime_binary(state, &version))
                .await
                .ok()
                .as_deref()
                == Some(&version),
            "stop the service before repairing a damaged runtime"
        );
    }
    let binary = stage_runtime(state, &target).await?;
    let restarted = instance.is_some();
    if let Some(instance) = instance {
        let report =
            service::switch_runtime(state, instance, &version, remote.map(|(id, _)| id)).await?;
        ensure!(
            report.dsh_version == version,
            "gateway returned the wrong DSH version"
        );
    } else {
        select_runtime(state, &target, &binary)?;
    }
    Ok(UpdateReport {
        updated: true,
        previous,
        version,
        restarted,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{Duration, Instant};

    fn state() -> State {
        let dir = tempfile::tempdir().unwrap().keep();
        let mut permissions = fs::metadata(&dir).unwrap().permissions();
        use std::os::unix::fs::PermissionsExt;
        permissions.set_mode(0o700);
        fs::set_permissions(&dir, permissions).unwrap();
        State::open(dir).unwrap()
    }

    #[test]
    fn explicit_binary_wins_over_the_selected_runtime() {
        let state = state();
        let binary = runtime_binary(&state, "0.3.0-rc.3");
        if cfg!(feature = "container") {
            // 镜像管理模式忽略状态卷里的宿主运行时选择。
            state
                .save_active_dsh(Some(&ActiveDsh {
                    version: "0.3.0-rc.3".into(),
                    binary: binary.clone(),
                }))
                .unwrap();
            let fixed = crate::container::dsh_bin(None).unwrap();
            assert_eq!(effective_dsh_bin(None, &state).unwrap(), fixed);
            assert!(
                effective_dsh_bin(Some(Path::new("/custom/dsh")), &state).is_err(),
                "container mode rejects host paths"
            );
            let image_path = fixed.parent().unwrap().join("dsh-alt");
            assert_eq!(
                effective_dsh_bin(Some(&image_path), &state).unwrap(),
                image_path,
                "paths inside the image runtime root are allowed"
            );
            assert!(select_runtime(&state, &Version::parse("0.3.0-rc.3").unwrap(), &binary).is_err());
        } else {
            select_runtime(&state, &Version::parse("0.3.0-rc.3").unwrap(), &binary).unwrap();
            assert_eq!(
                effective_dsh_bin(None, &state).unwrap(),
                binary,
                "selected runtime is the default"
            );
            assert_eq!(
                effective_dsh_bin(Some(Path::new("/custom/dsh")), &state).unwrap(),
                PathBuf::from("/custom/dsh"),
                "--dsh-bin must win"
            );
        }
    }

    #[test]
    fn without_a_selected_runtime_falls_back_to_path_dsh() {
        let state = state();
        if cfg!(feature = "container") {
            assert_eq!(
                effective_dsh_bin(None, &state).unwrap(),
                crate::container::dsh_bin(None).unwrap()
            );
        } else {
            assert_eq!(
                effective_dsh_bin(None, &state).unwrap(),
                PathBuf::from("dsh")
            );
        }
    }

    #[test]
    fn active_runtime_roundtrips_and_can_be_cleared() {
        let state = state();
        assert!(state.active_dsh().unwrap().is_none());
        let active = ActiveDsh {
            version: "0.3.0-rc.3".into(),
            binary: runtime_binary(&state, "0.3.0-rc.3"),
        };
        state.save_active_dsh(Some(&active)).unwrap();
        assert_eq!(state.active_dsh().unwrap(), Some(active));
        state.save_active_dsh(None).unwrap();
        assert!(state.active_dsh().unwrap().is_none());
        // clearing twice is harmless
        state.save_active_dsh(None).unwrap();
    }

    #[test]
    fn runtime_lives_under_the_state_directory_by_version() {
        let state = state();
        let binary = runtime_binary(&state, "0.3.0-rc.3");
        assert!(binary.starts_with(state.dir().join("runtimes").join("0.3.0-rc.3")));
        assert!(binary.ends_with("node_modules/.bin/dsh"));
    }

    #[tokio::test]
    async fn grouped_command_returns_a_normal_exit_status() {
        let mut command = Command::new("sh");
        command.args(["-c", "exit 0"]);
        let status = run_grouped_command(command, Duration::from_secs(2), "test command")
            .await
            .unwrap();
        assert!(status.success());
    }

    #[tokio::test]
    async fn install_timeout_kills_the_whole_process_group() {
        let dir = tempfile::tempdir().unwrap();
        let pidfile = dir.path().join("grandchild.pid");
        let mut command = Command::new("sh");
        command
            .args(["-c", "sleep 30 & echo $! > \"$1\"; wait", "sh"])
            .arg(&pidfile);
        let error = run_grouped_command(command, Duration::from_millis(300), "test install")
            .await
            .unwrap_err();
        let message = format!("{error:#}");
        assert!(message.contains("timed out"), "{message}");
        assert!(message.contains("process group"), "{message}");

        let grandchild: i32 = fs::read_to_string(&pidfile)
            .unwrap()
            .trim()
            .parse()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(3);
        loop {
            if unsafe { libc::kill(grandchild, 0) } != 0 {
                break;
            }
            // The grandchild was reparented when its shell died; wait for the
            // OS to reap the killed process, accepting a brief zombie state.
            let stat = Command::new("ps")
                .args(["-o", "stat=", "-p", &grandchild.to_string()])
                .output()
                .await
                .unwrap();
            if String::from_utf8_lossy(&stat.stdout)
                .trim_start()
                .starts_with('Z')
            {
                break;
            }
            assert!(
                Instant::now() < deadline,
                "grandchild {grandchild} survived the process-group kill"
            );
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
    }
}
