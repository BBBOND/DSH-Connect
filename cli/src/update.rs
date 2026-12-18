//! Background DSH release checks and gateway-managed update tasks.
//!
//! The gateway keeps two small private JSON files in the state directory:
//! `update-status.json` (the last successful npm check, reconciled with the
//! running DSH version) and `update-job.json` (the newest remote update task).
//! A detached worker stages the runtime. The live gateway takes ownership
//! of the switch before its upstream can be stopped.

use std::{
    fs,
    os::unix::fs::OpenOptionsExt,
    path::Path,
    process::Stdio,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, Result, bail, ensure};
use semver::Version;
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use tokio::process::Command;

use crate::{
    DSH_PACKAGE, manage,
    state::{self, State},
};

pub const PROTOCOL: u32 = 1;
pub const CHECK_INTERVAL: Duration = Duration::from_secs(30 * 60);
pub const CONTROL_PATH: &str = "/__dshctl/v1/dsh/update";
pub const CONTROL_PREFIX: &str = "/__dshctl/";
pub const UNSUPPORTED_REASON: &str =
    "this gateway uses a custom dsh binary and cannot manage DSH runtimes";

const STATUS_FILE: &str = "update-status.json";
const JOB_FILE: &str = "update-job.json";
const WORKER_LOG: &str = "update-worker.log";
const WORKER_LOCK: &str = "dsh-update-worker.lock";
const INSTALL_LOCK: &str = "dsh-install.lock";
const REQUEST_LOCK: &str = "dsh-update-request.lock";
const UPDATE_FAILED: &str = "DSH update failed. Check the local gateway log.";
const INTERRUPTED: &str = "update process interrupted: 更新进程中断，请重试";
const WORKER_GRACE: Duration = Duration::from_secs(5);
const WORKER_LOCK_WAIT: Duration = Duration::from_secs(6);
const WATCHDOG_INTERVAL: Duration = Duration::from_secs(1);
const NPM_TIMEOUT: Duration = Duration::from_secs(120);

/// DSH prerelease channel, matching the desktop app's `Channel::of` rule.
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Channel {
    Stable,
    Rc,
    Beta,
    Alpha,
    Other,
}

impl Channel {
    pub fn of(version: &Version) -> Self {
        match version.pre.as_str().split(['.', '-']).next().unwrap_or("") {
            "" => Self::Stable,
            "rc" => Self::Rc,
            "beta" => Self::Beta,
            "alpha" => Self::Alpha,
            _ => Self::Other,
        }
    }

    #[cfg_attr(not(test), allow(dead_code))]
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Stable => "stable",
            Self::Rc => "rc",
            Self::Beta => "beta",
            Self::Alpha => "alpha",
            Self::Other => "other",
        }
    }
}

fn default_protocol() -> u32 {
    PROTOCOL
}

/// Contents of `<state>/update-status.json`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateStatus {
    #[serde(default = "default_protocol")]
    pub protocol: u32,
    pub current: String,
    pub channel: Channel,
    pub latest: Option<String>,
    pub update_available: bool,
    pub checked_at: Option<u64>,
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub enum JobState {
    Queued,
    Staging,
    Switching,
    Completed,
    Failed,
}

impl JobState {
    pub fn is_terminal(self) -> bool {
        matches!(self, Self::Completed | Self::Failed)
    }
}

/// Contents of `<state>/update-job.json`, also embedded in HTTP responses.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateJob {
    pub id: String,
    pub state: JobState,
    pub target: String,
    pub previous: Option<String>,
    pub updated: bool,
    pub restarted: bool,
    pub error: Option<String>,
    pub started_at: u64,
    pub finished_at: Option<u64>,
}

/// Runtime context the gateway passes to the HTTP layer.
#[derive(Clone, Debug)]
pub struct UpdateContext {
    pub current: String,
    pub supported: bool,
    pub reason: Option<String>,
    pub instance: String,
}

impl UpdateContext {
    pub fn for_running(state: &State, current: String, binary: &Path, instance: String) -> Self {
        if crate::container::enabled() {
            return Self {
                current,
                supported: false,
                reason: Some(crate::container::REMOTE_UPDATE_UNSUPPORTED.to_owned()),
                instance,
            };
        }
        let supported = supports_managed_update(state, binary);
        Self {
            current,
            supported,
            reason: (!supported).then(|| UNSUPPORTED_REASON.to_owned()),
            instance,
        }
    }
}

/// `GET /__dshctl/v1/dsh/update` payload.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateView {
    pub protocol: u32,
    pub supported: bool,
    pub current: String,
    pub channel: Channel,
    pub latest: Option<String>,
    pub update_available: bool,
    pub checked_at: Option<u64>,
    pub job: Option<UpdateJob>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

#[derive(Debug)]
pub enum UpdateOutcome {
    Accepted(UpdateJob),
    UpToDate {
        current: String,
        latest: Option<String>,
    },
    Conflict {
        job: Option<UpdateJob>,
        error: String,
    },
    Unsupported {
        reason: String,
    },
    Failed {
        job: Option<UpdateJob>,
        error: String,
    },
}

fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

fn read_json<T: DeserializeOwned>(path: &Path) -> Option<T> {
    fs::read(path)
        .ok()
        .and_then(|bytes| serde_json::from_slice(&bytes).ok())
}

pub fn read_status(state: &State) -> Option<UpdateStatus> {
    read_json(&state.dir().join(STATUS_FILE))
}

pub fn read_job(state: &State) -> Option<UpdateJob> {
    read_json(&state.dir().join(JOB_FILE))
}

fn write_status(state: &State, status: &UpdateStatus) -> Result<()> {
    state
        .write_json(state.dir().join(STATUS_FILE), status)
        .context("save DSH update status")
}

fn write_job(state: &State, job: &UpdateJob) -> Result<()> {
    state
        .write_json(state.dir().join(JOB_FILE), job)
        .context("save DSH update task")
}

/// The highest published version in the channel of `current`.
pub fn channel_latest(current: &Version, releases: &[Version]) -> Option<Version> {
    let channel = Channel::of(current);
    releases
        .iter()
        .filter(|version| Channel::of(version) == channel)
        .max()
        .cloned()
}

pub fn update_available(current: &Version, latest: Option<&Version>) -> bool {
    latest.is_some_and(|latest| latest > current)
}

fn default_status(current: &Version) -> UpdateStatus {
    UpdateStatus {
        protocol: PROTOCOL,
        current: current.to_string(),
        channel: Channel::of(current),
        latest: None,
        update_available: false,
        checked_at: None,
    }
}

fn successful_status(current: &Version, releases: &[Version], checked_at: u64) -> UpdateStatus {
    let latest = channel_latest(current, releases);
    UpdateStatus {
        protocol: PROTOCOL,
        current: current.to_string(),
        channel: Channel::of(current),
        update_available: update_available(current, latest.as_ref()),
        latest: latest.map(|version| version.to_string()),
        checked_at: Some(checked_at),
    }
}

/// Record one check attempt. Success replaces the cache; failure keeps the
/// last cached values, or writes an empty first-failure cache when none exists.
pub fn record_check_result(
    state: &State,
    current: &Version,
    result: Result<Vec<Version>>,
    checked_at: u64,
) -> Result<UpdateStatus> {
    match result {
        Ok(releases) => {
            let status = successful_status(current, &releases, checked_at);
            write_status(state, &status)?;
            Ok(status)
        }
        Err(_) => {
            if let Some(existing) = read_status(state) {
                return Ok(existing);
            }
            let status = default_status(current);
            write_status(state, &status)?;
            Ok(status)
        }
    }
}

/// Reconcile the cached check with the version this gateway is actually
/// running. This clears the update flag immediately after a successful switch
/// (before the new background npm check finishes) and keeps a rolled-back old
/// version eligible again.
pub fn reconcile_on_start(state: &State, current: &Version) -> Result<UpdateStatus> {
    let mut status = read_status(state).unwrap_or_else(|| default_status(current));
    let channel = Channel::of(current);
    if status.channel != channel {
        // The old `latest` belongs to another channel and cannot be reused.
        status.latest = None;
        status.checked_at = None;
    }
    status.protocol = PROTOCOL;
    status.current = current.to_string();
    status.channel = channel;
    let latest = status
        .latest
        .as_deref()
        .and_then(|text| Version::parse(text).ok());
    status.update_available = update_available(current, latest.as_ref());
    if status.checked_at.is_none() {
        status.latest = None;
        status.update_available = false;
    }
    write_status(state, &status)?;
    Ok(status)
}

fn parse_registry_versions(text: &str) -> Result<Vec<Version>> {
    let value: serde_json::Value =
        serde_json::from_str(text).context("parse npm view output as JSON")?;
    let published: Vec<String> = match value {
        serde_json::Value::Array(items) => items
            .into_iter()
            .filter_map(|item| item.as_str().map(str::to_owned))
            .collect(),
        serde_json::Value::String(single) => vec![single],
        _ => Vec::new(),
    };
    let mut versions: Vec<Version> = published
        .iter()
        .filter_map(|text| Version::parse(text).ok())
        .collect();
    ensure!(
        !versions.is_empty(),
        "the registry returned no parseable DSH versions"
    );
    versions.sort();
    versions.dedup();
    Ok(versions)
}

async fn fetch_published_versions() -> Result<Vec<Version>> {
    let output = Command::new("npm")
        .args(["view", DSH_PACKAGE, "versions", "--json"])
        .stdin(Stdio::null())
        .kill_on_drop(true)
        .output();
    let output = tokio::time::timeout(NPM_TIMEOUT, output)
        .await
        .context("timed out querying npm for DSH versions")?
        .context("run npm view")?;
    ensure!(
        output.status.success(),
        "npm view failed: {}",
        String::from_utf8_lossy(&output.stderr).trim()
    );
    let text = std::str::from_utf8(&output.stdout).context("npm view output is not UTF-8")?;
    parse_registry_versions(text)
}

/// Immediately check npm and then repeat every 30 minutes. Errors are
/// deliberately not logged: they keep the previous cache and never affect the
/// proxy.
pub async fn monitor(state: State, current: String) {
    if crate::container::enabled() {
        // 镜像管理模式不自动查询 npm，也不发布可用更新状态。
        return;
    }
    loop {
        if let Ok(current) = Version::parse(&current) {
            let result = fetch_published_versions().await;
            let _ = record_check_result(&state, &current, result, now());
        }
        tokio::time::sleep(CHECK_INTERVAL).await;
    }
}

pub fn supports_managed_update(state: &State, binary: &Path) -> bool {
    if crate::container::enabled() {
        return false;
    }
    if binary == Path::new("dsh") {
        return true;
    }
    let runtimes = state.dir().join("runtimes");
    match (runtimes.canonicalize(), binary.canonicalize()) {
        (Ok(runtimes), Ok(binary)) => binary.starts_with(runtimes),
        _ => false,
    }
}

pub fn view(state: &State, current: &str, supported: bool, reason: Option<&str>) -> UpdateView {
    view_for(state, current, supported, reason, crate::container::enabled())
}

/// `container == true` 时无论卷里残留什么任务或状态缓存，都报告镜像管理且不提供更新。
pub fn view_for(
    state: &State,
    current: &str,
    supported: bool,
    reason: Option<&str>,
    container: bool,
) -> UpdateView {
    let version = Version::parse(current).ok();
    let channel = version.as_ref().map(Channel::of).unwrap_or(Channel::Other);
    if container {
        return UpdateView {
            protocol: PROTOCOL,
            supported: false,
            current: current.to_owned(),
            channel,
            latest: None,
            update_available: false,
            checked_at: None,
            job: None,
            reason: Some(crate::container::REMOTE_UPDATE_UNSUPPORTED.to_owned()),
        };
    }
    let status = read_status(state).filter(|status| status.channel == channel);
    let latest = status
        .as_ref()
        .and_then(|status| status.latest.clone())
        .filter(|latest| Version::parse(latest).is_ok());
    let update_available = supported
        && version
            .as_ref()
            .zip(latest.as_deref().and_then(|text| Version::parse(text).ok()))
            .is_some_and(|(current, latest)| latest > *current);
    UpdateView {
        protocol: PROTOCOL,
        supported,
        current: current.to_owned(),
        channel,
        latest,
        update_available,
        checked_at: status.and_then(|status| status.checked_at),
        job: if supported {
            read_job(state).map(public_job)
        } else {
            None
        },
        reason: (!supported).then(|| reason.unwrap_or(UNSUPPORTED_REASON).to_owned()),
    }
}

fn is_would_block(error: &anyhow::Error) -> bool {
    error.chain().any(|cause| {
        cause
            .downcast_ref::<std::io::Error>()
            .is_some_and(|error| error.kind() == std::io::ErrorKind::WouldBlock)
    })
}

/// The job file can predate controlled errors. Never forward legacy diagnostics.
fn public_job(mut job: UpdateJob) -> UpdateJob {
    if let Some(message) = &job.error {
        let restored = job
            .previous
            .as_deref()
            .filter(|previous| {
                Version::parse(previous).is_ok() && Version::parse(&job.target).is_ok()
            })
            .map(|previous| format!("DSH {} failed to start; restored {previous}", job.target));
        if restored.as_ref() != Some(message) && message != INTERRUPTED {
            job.error = Some(UPDATE_FAILED.into());
        }
    }
    job
}

fn new_job_id() -> Result<String> {
    Ok(format!(
        "update-{}",
        state::hex(&state::random_bytes::<16>()?)
    ))
}

/// Accept a remote update request. The caller has already authenticated a
/// device token; target selection and concurrency checks live here so the
/// HTTP layer only maps outcomes to status codes.
pub async fn request_update(state: &State, context: &UpdateContext) -> UpdateOutcome {
    request_update_mode(state, context, crate::container::enabled()).await
}

async fn request_update_mode(
    state: &State,
    context: &UpdateContext,
    container: bool,
) -> UpdateOutcome {
    if container {
        return UpdateOutcome::Unsupported {
            reason: crate::container::REMOTE_UPDATE_UNSUPPORTED.to_owned(),
        };
    }
    if !context.supported {
        return UpdateOutcome::Unsupported {
            reason: context
                .reason
                .clone()
                .unwrap_or_else(|| UNSUPPORTED_REASON.to_owned()),
        };
    }
    let Ok(current) = Version::parse(&context.current) else {
        return UpdateOutcome::Unsupported {
            reason: "the running DSH version is not recognized".to_owned(),
        };
    };

    let _request_lock = match state.lock(REQUEST_LOCK, false) {
        Ok(lock) => lock,
        Err(_) => {
            return UpdateOutcome::Failed {
                job: None,
                error: UPDATE_FAILED.into(),
            };
        }
    };

    // A live task wins over a cached "no update" result: after the new
    // gateway has reconciled its version but before the worker writes its
    // terminal state, `updateAvailable` is already false while the job is
    // still `switching`. Callers must adopt that job instead of being told
    // there is nothing to track.
    if let Some(job) = read_job(state).filter(|job| !job.state.is_terminal()) {
        return UpdateOutcome::Conflict {
            job: Some(public_job(job)),
            error: "an update task is already in progress".to_owned(),
        };
    }

    let snapshot = view_for(
        state,
        &context.current,
        context.supported,
        context.reason.as_deref(),
        container,
    );
    if !snapshot.update_available {
        return UpdateOutcome::UpToDate {
            current: context.current.clone(),
            latest: snapshot.latest,
        };
    }
    let Some(target) = snapshot.latest else {
        return UpdateOutcome::UpToDate {
            current: context.current.clone(),
            latest: None,
        };
    };

    match state.lock(INSTALL_LOCK, true) {
        Ok(lock) => drop(lock),
        Err(error) if is_would_block(&error) => {
            return UpdateOutcome::Conflict {
                job: None,
                error: "another DSH install or update is already running".to_owned(),
            };
        }
        Err(_) => {
            return UpdateOutcome::Failed {
                job: None,
                error: UPDATE_FAILED.into(),
            };
        }
    }

    let id = match new_job_id() {
        Ok(id) => id,
        Err(_) => {
            return UpdateOutcome::Failed {
                job: None,
                error: UPDATE_FAILED.into(),
            };
        }
    };
    let job = UpdateJob {
        id,
        state: JobState::Queued,
        target,
        previous: Some(current.to_string()),
        updated: false,
        restarted: false,
        error: None,
        started_at: now(),
        finished_at: None,
    };
    if write_job(state, &job).is_err() {
        return UpdateOutcome::Failed {
            job: None,
            error: UPDATE_FAILED.into(),
        };
    }

    if spawn_worker(state, &job, &context.instance).is_err() {
        let mut failed = job.clone();
        failed.state = JobState::Failed;
        failed.error = Some(UPDATE_FAILED.to_owned());
        failed.finished_at = Some(now());
        let _ = write_job(state, &failed);
        return UpdateOutcome::Failed {
            job: Some(failed),
            error: UPDATE_FAILED.to_owned(),
        };
    }
    UpdateOutcome::Accepted(job)
}

fn spawn_worker(state: &State, job: &UpdateJob, instance: &str) -> Result<()> {
    let log = fs::OpenOptions::new()
        .create(true)
        .truncate(true)
        .write(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW)
        .open(state.dir().join(WORKER_LOG))
        .context("open private update worker log")?;
    use std::os::unix::fs::PermissionsExt as _;
    log.set_permissions(fs::Permissions::from_mode(0o600))
        .context("restrict update worker log permissions")?;
    let mut command = Command::new(std::env::current_exe()?);
    command
        .arg("--state-dir")
        .arg(state.dir())
        .arg("dsh")
        .arg("update-worker")
        .arg("--instance")
        .arg(instance)
        .arg(&job.id)
        .arg(&job.target);
    command
        .env_remove("DSHCTL_DSH_BIN")
        .env_remove("DSHCTL_STATE_DIR")
        .stdin(Stdio::null())
        .stdout(Stdio::from(log.try_clone()?))
        .stderr(Stdio::from(log));
    // Detach from the gateway's session so stopping the gateway cannot take
    // the worker (and its rollback path) down with it.
    unsafe {
        command.pre_exec(|| {
            if libc::setsid() == -1 {
                Err(std::io::Error::last_os_error())
            } else {
                Ok(())
            }
        });
    }
    let mut child = command.spawn().context("launch DSH update worker")?;
    tokio::spawn(async move {
        let _ = child.wait().await;
    });
    Ok(())
}

pub fn set_job_state(state: &State, id: &str, next: JobState) -> Result<()> {
    let Some(mut job) = read_job(state) else {
        bail!("the update task disappeared");
    };
    if job.id != id {
        bail!("the update task was replaced");
    }
    ensure!(
        matches!(
            (job.state, next),
            (JobState::Queued, JobState::Staging) | (JobState::Staging, JobState::Switching)
        ),
        "invalid update phase"
    );
    job.state = next;
    write_job(state, &job)
}

pub fn fail_job_if_current(state: &State, id: &str, error: &str) -> Result<()> {
    let Some(mut job) = read_job(state) else {
        return Ok(());
    };
    if job.id != id {
        return Ok(());
    }
    if job.state.is_terminal() {
        return Ok(());
    }
    job.state = JobState::Failed;
    job.updated = false;
    job.restarted = false;
    job.error = Some(error.to_owned());
    job.finished_at = Some(now());
    write_job(state, &job)
}

/// Stage under the install lock and hand off to the accepting supervisor.
pub async fn run_worker(state: &State, id: &str, target: &Version, instance: &str) -> Result<()> {
    run_worker_with_lock_wait(state, id, target, instance, WORKER_LOCK_WAIT).await
}

async fn acquire_worker_lock(state: &State, wait: Duration) -> Result<fs::File> {
    let deadline = Instant::now() + wait;
    loop {
        match state.lock(WORKER_LOCK, true) {
            Ok(lock) => return Ok(lock),
            Err(error) if is_would_block(&error) => {
                if Instant::now() >= deadline {
                    return Err(error).context("timed out waiting for the update worker lock");
                }
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
            Err(error) => return Err(error).context("acquire update worker lock"),
        }
    }
}

async fn run_worker_with_lock_wait(
    state: &State,
    id: &str,
    target: &Version,
    instance: &str,
    lock_wait: Duration,
) -> Result<()> {
    run_worker_mode(state, id, target, instance, lock_wait, crate::container::enabled()).await
}

async fn run_worker_mode(
    state: &State,
    id: &str,
    target: &Version,
    instance: &str,
    lock_wait: Duration,
    container: bool,
) -> Result<()> {
    ensure!(
        !container,
        "{}",
        crate::container::RUNTIME_CHANGE_REJECTED
    );
    // The lock belongs to the job, not to a particular worker invocation.
    // A second worker for the same job, or a worker launched while the
    // previous worker is still releasing its lock, must wait rather than
    // overwrite the live task as failed.
    let _worker_lock = acquire_worker_lock(state, lock_wait).await?;
    let Some(job) = read_job(state) else {
        bail!("the update task disappeared");
    };
    ensure!(job.id == id, "the update task was replaced");
    if job.state.is_terminal() {
        return Ok(());
    }
    ensure!(
        job.target == target.to_string(),
        "the update task target does not match the worker"
    );

    let result = manage::update(
        state,
        Path::new("dsh"),
        Some(target.clone()),
        Some((id, instance)),
    )
    .await;
    if let Err(error) = result {
        // Never race the supervisor if our reply socket was interrupted.
        if let Ok(_switch) = state.lock("switch.lock", true) {
            fail_job_if_current(state, id, UPDATE_FAILED)?;
        }
        return Err(error);
    }
    Ok(())
}

pub fn complete_switch(state: &State, id: &str, version: &str) -> Result<()> {
    let mut job = read_job(state).context("update task disappeared")?;
    ensure!(
        job.id == id && job.target == version && job.state == JobState::Switching,
        "update task changed during switch"
    );
    job.state = JobState::Completed;
    job.updated = true;
    job.restarted = true;
    job.error = None;
    job.finished_at = Some(now());
    write_job(state, &job)
}

fn job_is_stale(state: &State, now: SystemTime, grace: Duration) -> bool {
    let Ok(modified) = fs::metadata(state.dir().join(JOB_FILE)).and_then(|meta| meta.modified())
    else {
        return false;
    };
    now.duration_since(modified)
        .is_ok_and(|elapsed| elapsed >= grace)
}

/// Mark a non-terminal task failed when no worker holds the worker lock and
/// the task file has not been touched for the full hand-off grace period.
/// Returns whether a task was changed.
fn recover_stale_job(state: &State, check_time: SystemTime, grace: Duration) -> Result<bool> {
    let Some(job) = read_job(state) else {
        return Ok(false);
    };
    if job.state.is_terminal() || !job_is_stale(state, check_time, grace) {
        return Ok(false);
    }
    let Ok(_switch) = state.lock("switch.lock", true) else {
        return Ok(false);
    };
    let original_id = job.id;
    let _lock = match state.lock(WORKER_LOCK, true) {
        Ok(lock) => lock,
        Err(error) if is_would_block(&error) => return Ok(false),
        Err(error) => return Err(error).context("check update worker liveness"),
    };
    // Re-read under the lock. A worker may have completed, written progress,
    // or a new task may have replaced this one before we acquired the lock.
    let Some(mut job) = read_job(state) else {
        return Ok(false);
    };
    if job.state.is_terminal() || job.id != original_id || !job_is_stale(state, check_time, grace) {
        return Ok(false);
    }
    job.state = JobState::Failed;
    job.updated = false;
    job.restarted = false;
    job.error = Some(INTERRUPTED.to_owned());
    job.finished_at = Some(now());
    write_job(state, &job)?;
    Ok(true)
}

/// Called by a newly started gateway once; the continuous watchdog below
/// handles hand-offs and tasks whose worker dies later while this gateway
/// remains alive.
pub async fn recover_interrupted(state: &State) -> Result<()> {
    let _ = recover_stale_job(state, SystemTime::now(), WORKER_GRACE)?;
    Ok(())
}

async fn watchdog_loop(state: State, interval: Duration, grace: Duration) {
    loop {
        tokio::time::sleep(interval).await;
        if let Err(error) = recover_stale_job(&state, SystemTime::now(), grace) {
            eprintln!("Could not check DSH update worker liveness: {error:#}");
        }
    }
}

/// Runs for the lifetime of the gateway process. Unlike recovery at startup,
/// this also catches a worker that dies while the old gateway is still
/// serving `staging`, or after a replacement gateway has already started.
pub async fn watchdog(state: State) {
    watchdog_loop(state, WATCHDOG_INTERVAL, WORKER_GRACE).await;
}

#[cfg(test)]
mod tests {
    use super::*;
    use anyhow::anyhow;
    use std::os::unix::fs::{MetadataExt, PermissionsExt};

    fn version(text: &str) -> Version {
        Version::parse(text).expect("test version")
    }

    fn temp_state() -> State {
        let dir = tempfile::tempdir().unwrap().keep();
        let mut permissions = fs::metadata(&dir).unwrap().permissions();
        permissions.set_mode(0o700);
        fs::set_permissions(&dir, permissions).unwrap();
        State::open(dir).unwrap()
    }

    fn mode(path: &Path) -> u32 {
        fs::metadata(path).unwrap().mode() & 0o777
    }

    fn queued_job(id: &str) -> UpdateJob {
        UpdateJob {
            id: id.to_owned(),
            state: JobState::Queued,
            target: "0.3.0-rc.4".to_owned(),
            previous: Some("0.3.0-rc.3".to_owned()),
            updated: false,
            restarted: false,
            error: None,
            started_at: 1000,
            finished_at: None,
        }
    }

    #[test]
    fn channel_rule_matches_the_desktop_app() {
        for (text, expected) in [
            ("0.3.0", Channel::Stable),
            ("0.3.0-rc.3", Channel::Rc),
            ("0.3.0-beta.2", Channel::Beta),
            ("0.3.0-alpha.11", Channel::Alpha),
            ("0.3.0-preview.1", Channel::Other),
            ("0.3.0-rc1", Channel::Other),
            ("0.3.0-RC.1", Channel::Other),
        ] {
            assert_eq!(Channel::of(&version(text)), expected, "{text}");
        }
        assert_eq!(Channel::Rc.as_str(), "rc");
        assert_eq!(
            serde_json::to_string(&Channel::Stable).unwrap(),
            "\"stable\""
        );
    }

    #[test]
    fn only_the_current_channel_counts_and_versions_sort_semantically() {
        let releases: Vec<Version> = [
            "0.2.3-alpha.2",
            "0.2.3-alpha.11",
            "0.2.3-rc.1",
            "0.2.2",
            "0.2.3-beta.1",
            "0.2.3-preview.1",
            "0.4.0",
            "0.3.0-rc.4",
        ]
        .into_iter()
        .map(version)
        .collect();
        let current = version("0.3.0-rc.3");
        let latest = channel_latest(&current, &releases);
        assert_eq!(latest, Some(version("0.3.0-rc.4")));
        assert!(update_available(&current, latest.as_ref()));

        // A higher stable release does not move an rc installation.
        assert_eq!(
            channel_latest(&version("0.3.0-rc.4"), &releases),
            Some(version("0.3.0-rc.4"))
        );
        assert!(!update_available(
            &version("0.3.0-rc.4"),
            Some(&version("0.3.0-rc.4"))
        ));
        assert_eq!(
            channel_latest(
                &version("0.3.0-rc.3"),
                &[version("0.4.0"), version("0.2.2")]
            ),
            None
        );
        assert_eq!(
            channel_latest(&version("0.2.3-alpha.2"), &releases),
            Some(version("0.2.3-alpha.11"))
        );
        assert_eq!(
            channel_latest(&version("0.3.0"), &releases),
            Some(version("0.4.0"))
        );
        assert!(!update_available(
            &version("0.4.0"),
            channel_latest(&version("0.4.0"), &releases).as_ref()
        ));
        assert!(!update_available(
            &version("0.5.0"),
            channel_latest(&version("0.5.0"), &releases).as_ref()
        ));
    }

    #[test]
    fn registry_output_accepts_arrays_and_single_versions() {
        let parsed = parse_registry_versions("[\"0.3.0-rc.3\", \"0.3.0-rc.4\", \"bad\"]").unwrap();
        assert_eq!(parsed, vec![version("0.3.0-rc.3"), version("0.3.0-rc.4")]);
        assert_eq!(
            parse_registry_versions("\"0.3.0\"").unwrap(),
            vec![version("0.3.0")]
        );
        assert!(parse_registry_versions("[]").is_err());
        assert!(parse_registry_versions("not json").is_err());
    }

    #[test]
    fn failed_checks_keep_the_last_success_and_first_failure_is_empty() {
        let state = temp_state();
        let current = version("0.3.0-rc.3");
        let path = state.dir().join(STATUS_FILE);

        let first =
            record_check_result(&state, &current, Err(anyhow!("npm failed")), 1000).unwrap();
        assert_eq!(
            first,
            UpdateStatus {
                protocol: 1,
                current: "0.3.0-rc.3".to_owned(),
                channel: Channel::Rc,
                latest: None,
                update_available: false,
                checked_at: None,
            }
        );
        assert_eq!(mode(&path), 0o600);
        let text = fs::read_to_string(&path).unwrap();
        let saved: serde_json::Value = serde_json::from_str(&text).unwrap();
        assert_eq!(saved["protocol"], 1);
        assert_eq!(saved["latest"], serde_json::Value::Null);
        assert_eq!(saved["checkedAt"], serde_json::Value::Null);
        for forbidden in ["token", "cookie", "http://", "https://"] {
            assert!(!text.to_lowercase().contains(forbidden), "{forbidden}");
        }

        let releases = vec![
            version("0.3.0-rc.3"),
            version("0.3.0-rc.4"),
            version("0.4.0"),
        ];
        let success = record_check_result(&state, &current, Ok(releases), 2000).unwrap();
        assert_eq!(success.latest.as_deref(), Some("0.3.0-rc.4"));
        assert!(success.update_available);
        assert_eq!(success.checked_at, Some(2000));
        assert_eq!(mode(&path), 0o600);

        let kept = record_check_result(&state, &current, Err(anyhow!("offline")), 3000).unwrap();
        assert_eq!(kept, success);
        assert_eq!(read_status(&state).unwrap(), success);
    }

    #[test]
    fn startup_reconciles_the_running_version_before_the_next_check() {
        let state = temp_state();
        let old = version("0.3.0-rc.3");
        let new = version("0.3.0-rc.4");
        record_check_result(
            &state,
            &old,
            Ok(vec![old.clone(), new.clone(), version("0.4.0")]),
            2000,
        )
        .unwrap();

        let updated = reconcile_on_start(&state, &new).unwrap();
        assert_eq!(updated.current, "0.3.0-rc.4");
        assert_eq!(updated.latest.as_deref(), Some("0.3.0-rc.4"));
        assert!(!updated.update_available);
        assert_eq!(updated.checked_at, Some(2000));

        let rolled_back = reconcile_on_start(&state, &old).unwrap();
        assert!(rolled_back.update_available);
        assert_eq!(read_status(&state).unwrap(), rolled_back);
    }

    #[test]
    fn job_file_is_private_and_has_exactly_the_public_fields() {
        let state = temp_state();
        let mut job = queued_job("update-test");
        job.state = JobState::Staging;
        write_job(&state, &job).unwrap();
        let path = state.dir().join(JOB_FILE);
        assert_eq!(mode(&path), 0o600);
        assert_eq!(read_job(&state).unwrap(), job);
        let text = fs::read_to_string(&path).unwrap();
        let saved: serde_json::Value = serde_json::from_str(&text).unwrap();
        let object = saved.as_object().unwrap();
        let mut keys: Vec<_> = object.keys().map(String::as_str).collect();
        keys.sort_unstable();
        assert_eq!(
            keys,
            [
                "error",
                "finishedAt",
                "id",
                "previous",
                "restarted",
                "startedAt",
                "state",
                "target",
                "updated",
            ]
        );
        assert_eq!(saved["state"], "staging");
        assert_eq!(saved["previous"], "0.3.0-rc.3");
        assert_eq!(saved["error"], serde_json::Value::Null);
        assert_eq!(saved["finishedAt"], serde_json::Value::Null);
        for forbidden in ["token", "cookie", "http://", "https://"] {
            assert!(!text.to_lowercase().contains(forbidden), "{forbidden}");
        }
    }

    #[test]
    fn view_defaults_and_job_are_served_from_local_files_only() {
        let state = temp_state();
        let empty = view_for(&state, "0.3.0-rc.3", true, None, false);
        assert_eq!(empty.protocol, 1);
        assert!(empty.supported);
        assert_eq!(empty.channel, Channel::Rc);
        assert_eq!(empty.latest, None);
        assert!(!empty.update_available);
        assert_eq!(empty.checked_at, None);
        assert_eq!(empty.job, None);
        assert!(empty.reason.is_none());

        let job = queued_job("update-view");
        write_job(&state, &job).unwrap();
        let with_job = view_for(&state, "0.3.0-rc.3", true, None, false);
        assert_eq!(with_job.job, Some(job));
        let unsupported = view_for(&state, "0.3.0-rc.3", false, Some("custom"), false);
        assert!(!unsupported.supported);
        assert!(!unsupported.update_available);
        assert_eq!(unsupported.reason.as_deref(), Some("custom"));
        let json = serde_json::to_string(&unsupported).unwrap();
        assert!(json.contains("\"updateAvailable\":false"));
        assert!(!json.contains("\"reason\":null"));

        // 镜像模式忽略状态卷里的旧任务与状态缓存，返回镜像提示。
        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3"), version("0.3.0-rc.4")]),
            3000,
        )
        .unwrap();
        let container = view_for(&state, "0.3.0-rc.3", true, None, true);
        assert_eq!(container.protocol, 1);
        assert!(!container.supported);
        assert!(!container.update_available);
        assert_eq!(container.latest, None);
        assert_eq!(container.checked_at, None);
        assert_eq!(container.job, None);
        assert_eq!(
            container.reason.as_deref(),
            Some(crate::container::REMOTE_UPDATE_UNSUPPORTED)
        );
    }

    #[test]
    fn only_path_dsh_and_state_runtimes_are_managed() {
        let state = temp_state();
        let binary = state
            .dir()
            .join("runtimes/0.3.0-rc.3/node_modules/.bin/dsh");
        fs::create_dir_all(binary.parent().unwrap()).unwrap();
        fs::write(&binary, b"#!/bin/sh\n").unwrap();
        if cfg!(feature = "container") {
            assert!(!supports_managed_update(&state, Path::new("dsh")));
            assert!(!supports_managed_update(&state, &binary));
            assert!(!supports_managed_update(
                &state,
                Path::new("/custom/path/to/dsh")
            ));
            return;
        }
        assert!(supports_managed_update(&state, Path::new("dsh")));
        assert!(supports_managed_update(&state, &binary));
        assert!(!supports_managed_update(
            &state,
            Path::new("/custom/path/to/dsh")
        ));
    }

    #[test]
    fn running_context_pins_the_accepting_supervisor() {
        let state = temp_state();
        let binary = state
            .dir()
            .join("runtimes/0.3.0-rc.3/node_modules/.bin/dsh");
        fs::create_dir_all(binary.parent().unwrap()).unwrap();
        fs::write(&binary, b"#!/bin/sh\n").unwrap();

        let context =
            UpdateContext::for_running(&state, "0.3.0-rc.3".to_owned(), &binary, "fixture".into());
        assert_eq!(context.instance, "fixture");
        if cfg!(feature = "container") {
            assert!(!context.supported);
            assert_eq!(
                context.reason.as_deref(),
                Some(crate::container::REMOTE_UPDATE_UNSUPPORTED)
            );
        } else {
            assert!(context.supported);
        }
    }

    #[tokio::test]
    async fn request_returns_up_to_date_conflict_for_live_job_and_locked_install() {
        let state = temp_state();
        let context = UpdateContext {
            current: "0.3.0-rc.3".to_owned(),
            supported: true,
            reason: None,
            instance: "fixture".into(),
        };
        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3")]),
            1000,
        )
        .unwrap();
        match request_update_mode(&state, &context, false).await {
            UpdateOutcome::UpToDate { current, latest } => {
                assert_eq!(current, "0.3.0-rc.3");
                assert_eq!(latest.as_deref(), Some("0.3.0-rc.3"));
            }
            other => panic!("expected up_to_date, got {other:?}"),
        }
        assert!(read_job(&state).is_none());

        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3"), version("0.3.0-rc.4")]),
            2000,
        )
        .unwrap();
        let job = queued_job("update-active");
        write_job(&state, &job).unwrap();
        match request_update_mode(&state, &context, false).await {
            UpdateOutcome::Conflict {
                job: Some(active),
                error,
            } => {
                assert_eq!(active.id, "update-active");
                assert!(error.contains("already in progress"));
            }
            other => panic!("expected active-job conflict, got {other:?}"),
        }
        assert_eq!(read_job(&state).unwrap().state, JobState::Queued);
        assert_eq!(read_job(&state).unwrap().id, "update-active");

        // The live task check must happen before `up_to_date`: after the new
        // gateway reconciles its version, the cache may no longer advertise
        // an update while the worker still has to write the terminal state.
        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3")]),
            3000,
        )
        .unwrap();
        match request_update_mode(&state, &context, false).await {
            UpdateOutcome::Conflict {
                job: Some(active),
                error,
            } => {
                assert_eq!(active.id, "update-active");
                assert!(error.contains("already in progress"));
            }
            other => panic!("expected active-job conflict before up_to_date, got {other:?}"),
        }

        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3"), version("0.3.0-rc.4")]),
            4000,
        )
        .unwrap();
        fs::remove_file(state.dir().join(JOB_FILE)).unwrap();
        let _lock = state.lock(INSTALL_LOCK, false).unwrap();
        match request_update_mode(&state, &context, false).await {
            UpdateOutcome::Conflict { job: None, error } => {
                assert!(error.contains("already running"));
            }
            other => panic!("expected install-lock conflict, got {other:?}"),
        }
        assert!(read_job(&state).is_none());
    }

    #[tokio::test]
    async fn recovery_fails_a_queued_task_only_when_no_worker_holds_its_lock() {
        let state = temp_state();
        let mut job = queued_job("update-orphan");
        job.state = JobState::Staging;
        write_job(&state, &job).unwrap();
        let after_grace = SystemTime::now() + WORKER_GRACE + Duration::from_secs(1);

        let live_worker = state.lock(WORKER_LOCK, false).unwrap();
        assert!(
            !recover_stale_job(&state, after_grace, WORKER_GRACE).unwrap(),
            "a live worker lock must protect a task even after the grace period"
        );
        assert_eq!(read_job(&state).unwrap().state, JobState::Staging);
        drop(live_worker);

        assert!(recover_stale_job(&state, after_grace, WORKER_GRACE).unwrap());
        let failed = read_job(&state).unwrap();
        assert_eq!(failed.state, JobState::Failed);
        assert_eq!(failed.id, "update-orphan");
        assert_eq!(failed.target, "0.3.0-rc.4");
        assert_eq!(failed.previous.as_deref(), Some("0.3.0-rc.3"));
        assert!(failed.error.as_deref().unwrap().contains("interrupted"));
        assert!(failed.error.as_deref().unwrap().contains("更新进程中断"));
        assert!(failed.finished_at.is_some());
        assert!(!failed.updated && !failed.restarted);
    }

    #[test]
    fn fresh_job_is_not_reaped_before_the_worker_handoff_grace() {
        let state = temp_state();
        let job = queued_job("update-just-accepted");
        write_job(&state, &job).unwrap();

        assert!(!recover_stale_job(&state, SystemTime::now(), Duration::from_secs(60)).unwrap());
        assert_eq!(read_job(&state).unwrap(), job);
    }

    #[tokio::test]
    async fn busy_worker_lock_does_not_fail_or_overwrite_the_task() {
        let state = temp_state();
        let mut job = queued_job("update-busy");
        job.state = JobState::Staging;
        write_job(&state, &job).unwrap();
        let _other_worker = state.lock(WORKER_LOCK, false).unwrap();
        let result = run_worker_mode(
            &state,
            "update-busy",
            &version("0.3.0-rc.4"),
            "fixture",
            Duration::from_millis(80),
            false,
        )
        .await;
        assert!(result.is_err());
        assert_eq!(
            read_job(&state).unwrap(),
            job,
            "a second worker or a watchdog-held lock must not replace live progress with failed"
        );
    }

    #[tokio::test]
    async fn worker_lock_wait_acquires_after_the_previous_worker_releases() {
        let state = temp_state();
        let holder = state.lock(WORKER_LOCK, false).unwrap();
        let releaser = tokio::spawn(async move {
            tokio::time::sleep(Duration::from_millis(80)).await;
            drop(holder);
        });
        let lock = acquire_worker_lock(&state, Duration::from_secs(2))
            .await
            .expect("the worker should retry until the previous worker releases");
        drop(lock);
        releaser.await.unwrap();
    }

    #[tokio::test]
    async fn worker_for_a_terminal_job_does_not_overwrite_it() {
        let state = temp_state();
        let mut job = queued_job("update-already-finished");
        job.state = JobState::Completed;
        job.updated = true;
        job.restarted = true;
        job.finished_at = Some(2000);
        write_job(&state, &job).unwrap();

        run_worker_mode(
            &state,
            &job.id,
            &version("0.3.0-rc.4"),
            "fixture",
            Duration::from_millis(100),
            false,
        )
        .await
        .unwrap();
        assert_eq!(read_job(&state).unwrap(), job);
    }

    #[tokio::test]
    async fn watchdog_loop_reaps_an_orphan_without_a_gateway_restart() {
        let state = temp_state();
        let mut job = queued_job("update-watchdog-orphan");
        job.state = JobState::Staging;
        write_job(&state, &job).unwrap();

        let watching = tokio::spawn(watchdog_loop(
            state.clone(),
            Duration::from_millis(10),
            Duration::ZERO,
        ));
        let failed = tokio::time::timeout(Duration::from_secs(2), async {
            loop {
                let current = read_job(&state).unwrap();
                if current.state == JobState::Failed {
                    break current;
                }
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        })
        .await
        .expect("watchdog should reap a workerless task while the gateway stays alive");
        watching.abort();
        assert_eq!(failed.id, job.id);
        assert!(failed.error.as_deref().unwrap().contains("interrupted"));
        assert!(!failed.updated && !failed.restarted);
    }

    #[test]
    fn old_job_diagnostics_are_not_exposed() {
        let state = temp_state();
        let mut job = queued_job("fixture");
        job.state = JobState::Failed;
        job.error = Some("private path and local exception".into());
        write_job(&state, &job).unwrap();
        let response = view_for(&state, "1.0.0", true, None, false);
        assert_eq!(response.job.unwrap().error.as_deref(), Some(UPDATE_FAILED));
    }

    #[tokio::test]
    async fn container_request_and_worker_are_rejected_without_touching_state() {
        let state = temp_state();
        record_check_result(
            &state,
            &version("0.3.0-rc.3"),
            Ok(vec![version("0.3.0-rc.3"), version("0.3.0-rc.4")]),
            1000,
        )
        .unwrap();
        let context = UpdateContext {
            current: "0.3.0-rc.3".to_owned(),
            supported: true,
            reason: None,
            instance: "fixture".into(),
        };
        match request_update_mode(&state, &context, true).await {
            UpdateOutcome::Unsupported { reason } => {
                assert!(reason.contains("container image"), "{reason}");
            }
            other => panic!("expected container unsupported, got {other:?}"),
        }
        assert!(read_job(&state).is_none());
        let error = run_worker_mode(
            &state,
            "update-container",
            &version("0.3.0-rc.4"),
            "fixture",
            Duration::ZERO,
            true,
        )
        .await
        .unwrap_err();
        assert!(format!("{error:#}").contains("容器镜像"), "{error:#}");
        assert!(read_job(&state).is_none());
    }
}
