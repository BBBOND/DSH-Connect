//! Staged DSH version management.
//!
//! `dshctl dsh update` never installs into the live global npm prefix while the
//! service is running: a release is first installed into a private, versioned
//! directory under the state dir, verified, and only then does the service
//! switch over. The switch itself is a stop → start of the gateway (a few
//! seconds), not the minutes an `npm install` can take.

use std::{
    fs,
    os::unix::fs::DirBuilderExt,
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, anyhow, ensure};
use semver::Version;
use serde::{Deserialize, Serialize};
use tokio::process::Command;

use crate::{
    DSH_PACKAGE, service,
    state::{ActiveDsh, State},
};

/// Summary printed by `dshctl dsh update --json`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct UpdateReport {
    pub updated: bool,
    pub previous: Option<String>,
    pub version: String,
    pub restarted: bool,
}

fn runtimes_dir(state: &State) -> PathBuf {
    state.dir().join("runtimes")
}

fn runtime_dir(state: &State, version: &str) -> PathBuf {
    runtimes_dir(state).join(version)
}

fn runtime_binary(state: &State, version: &str) -> PathBuf {
    runtime_dir(state, version).join("node_modules/.bin/dsh")
}

/// The binary `dshctl` should use: an explicitly requested `--dsh-bin` wins,
/// then the runtime selected by `dshctl dsh install/update`, then `dsh` on PATH.
pub fn effective_dsh_bin(explicit: Option<&Path>, state: &State) -> Result<PathBuf> {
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
        let status = Command::new("npm")
            .args(["install", "--prefix"])
            .arg(&staging)
            .args(["--no-audit", "--no-fund"])
            .arg(format!("{DSH_PACKAGE}@{version_text}"))
            .status()
            .await
            .context("run npm install")?;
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
    state.save_active_dsh(Some(&ActiveDsh {
        version: version.to_string(),
        binary: binary.to_path_buf(),
    }))
}

/// Install (or reuse) `target`, switch the selected runtime, and restart the
/// service if it was running. On a failed start, the previous runtime is
/// restored and started again; an error is returned describing the rollback.
pub async fn update(
    state: &State,
    state_dir: &Path,
    effective_bin: &Path,
    target: Option<Version>,
) -> Result<UpdateReport> {
    let _lock = state
        .lock("dsh-install.lock", true)
        .context("another DSH install or update is already running")?;
    let target = match target {
        Some(version) => version,
        None => latest_published().await?,
    };
    let target_text = target.to_string();
    let running = service::status(state).await?;
    let previous_runtime = state.active_dsh()?;
    let previous_version = match &running {
        Some(service) => Some(service.dsh_version.clone()),
        None => service::version(effective_bin).await.ok(),
    };

    if running
        .as_ref()
        .is_some_and(|service| service.dsh_version == target_text)
    {
        return Ok(UpdateReport {
            updated: false,
            previous: previous_version,
            version: target_text,
            restarted: false,
        });
    }
    if running.is_none() && previous_version.as_deref() == Some(target_text.as_str()) {
        return Ok(UpdateReport {
            updated: false,
            previous: previous_version,
            version: target_text,
            restarted: false,
        });
    }

    // The slow part (network + unpacking into a private directory) happens
    // while the old DSH process keeps serving.
    let binary = stage_runtime(state, &target).await?;
    let was_running = running.is_some();
    if was_running {
        service::stop(state)
            .await
            .context("stop DSH before switching versions")?;
    }

    if let Err(error) = select_runtime(state, &target, &binary) {
        if was_running {
            let _ = service::start(state, state_dir, effective_bin, Default::default()).await;
        }
        return Err(error);
    }
    if !was_running {
        return Ok(UpdateReport {
            updated: true,
            previous: previous_version,
            version: target_text,
            restarted: false,
        });
    }

    match service::start(state, state_dir, &binary, Default::default()).await {
        Ok(_) => Ok(UpdateReport {
            updated: true,
            previous: previous_version,
            version: target_text,
            restarted: true,
        }),
        Err(error) => {
            // Never leave the user stopped because the new version could not boot.
            state
                .save_active_dsh(previous_runtime.as_ref())
                .context("restore previous DSH runtime selection")?;
            match service::start(state, state_dir, effective_bin, Default::default()).await {
                Ok(_) => Err(error).context(format!(
                    "DSH {target_text} failed to start; restored {}",
                    previous_version.as_deref().unwrap_or("the previous DSH")
                )),
                Err(rollback) => Err(anyhow!(
                    "DSH {target_text} failed to start ({error:#}); restoring the previous version also failed ({rollback:#})"
                )),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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

    #[test]
    fn without_a_selected_runtime_falls_back_to_path_dsh() {
        let state = state();
        assert_eq!(
            effective_dsh_bin(None, &state).unwrap(),
            PathBuf::from("dsh")
        );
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
}
