//! Checks for a newer release of the DSH Connect desktop app itself, downloads
//! and verifies the matching installer, and hands it to the platform installer.
//!
//! The update source is the GitHub Release for this repository. The version
//! check is delegated to `dshctl self check --json`, which owns the network
//! access and the release contract:
//!
//! ```json
//! {"current":"0.6.13","latest":"0.6.14","available":true,
//!  "release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
//!  "assets":["DSH-Connect-0.6.14-macos-universal.dmg",
//!            "DSH-Connect-0.6.14-macos-universal.dmg.sha256"]}
//! ```
//!
//! Check, download/verify and installation are separate observable states.
//! Nothing downloads until the user asks. On macOS the app downloads and
//! verifies the DMG, asks for confirmation, mounts it read-only, verifies the
//! bundle and opens Finder; only after Finder accepts the handoff does the app
//! quit, leaving the mounted image for the user to copy into Applications.
//! Linux keeps the manual release-page instructions.

use std::{
    process::Command,
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant, SystemTime},
};

use anyhow::{Context, Result, ensure};
use gpui::{App, Global};
use semver::Version;
use serde::Deserialize;
use url::Url;

use crate::locale::Language;
use crate::self_install::{
    self, BackupInfo, Candidate, DownloadState, InstallError, InstallErrorKind, InstallerPlan,
    ManualReason,
};

/// Displayed in the About section and used to compare against the release tag.
pub const CURRENT_VERSION: &str = env!("CARGO_PKG_VERSION");

/// Re-check automatically when the Settings page is opened after this delay.
pub const AUTO_CHECK_INTERVAL: Duration = Duration::from_secs(30 * 60);

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub enum Status {
    #[default]
    Idle,
    Checking,
    UpToDate,
    Available {
        latest: String,
        release_url: String,
        plan: InstallerPlan,
    },
    Failed {
        kind: CheckFailureKind,
        detail: String,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CheckFailureKind {
    Command,
    Reported,
    Output,
}

impl CheckFailureKind {
    pub fn from_error(error: &CheckError) -> Self {
        match error {
            CheckError::Command(_) => Self::Command,
            CheckError::Reported(_) => Self::Reported,
            CheckError::Output(_) => Self::Output,
        }
    }

    pub fn label(self, language: Language) -> &'static str {
        match self {
            Self::Command => language.text(
                "Update check failed: could not launch or run dshctl.",
                "检查更新失败：无法启动或运行 dshctl。",
            ),
            Self::Reported => language.text(
                "Update check failed: dshctl reported an error.",
                "检查更新失败：dshctl 返回了错误。",
            ),
            Self::Output => language.text(
                "Update check failed: dshctl returned an invalid response.",
                "检查更新失败：dshctl 输出不符合契约。",
            ),
        }
    }
}

/// 下载、校验与安装交接的状态；与检查状态分开显示。
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub enum InstallStatus {
    #[default]
    Idle,
    Downloading {
        latest: String,
        downloaded: u64,
        total: Option<u64>,
    },
    Ready {
        latest: String,
        release_url: String,
        candidate: Candidate,
    },
    Installing {
        latest: String,
    },
    HandedOff {
        latest: String,
    },
    /// 新版本实际启动后由启动对账确认成功；旧版备份仍保留供人工恢复。
    Installed {
        version: String,
    },
    Cancelled {
        latest: Option<String>,
    },
    Failed {
        latest: Option<String>,
        kind: InstallErrorKind,
        detail: String,
        release_url: Option<String>,
        retry_candidate: Option<Candidate>,
    },
}

impl InstallStatus {
    pub fn busy(&self) -> bool {
        matches!(self, Self::Downloading { .. } | Self::Installing { .. })
    }
}

/// Process-wide cache of the last self-update check and the current install
/// transaction. A global keeps state when the Settings page (or the window) is
/// closed and reopened.
#[derive(Default)]
pub struct AppUpdate {
    status: Status,
    checked_at: Option<SystemTime>,
    attempted_at: Option<Instant>,
    install: InstallStatus,
    generation: u64,
    cancel: Option<Arc<AtomicBool>>,
    install_candidate: Option<Candidate>,
    backup: Option<BackupInfo>,
}

impl Global for AppUpdate {}

impl AppUpdate {
    pub fn status(&self) -> &Status {
        &self.status
    }

    pub fn install(&self) -> &InstallStatus {
        &self.install
    }

    pub fn checking(&self) -> bool {
        matches!(self.status, Status::Checking)
    }

    pub fn backup(&self) -> Option<&BackupInfo> {
        self.backup.as_ref()
    }

    pub fn checked_text(&self, language: Language) -> Option<String> {
        let elapsed = self.checked_at?.elapsed().ok()?;
        Some(checked_ago(elapsed, language))
    }

    fn auto_check_due(&self, now: Instant) -> bool {
        if self.checking() {
            return false;
        }
        self.attempted_at
            .is_none_or(|attempted| now.saturating_duration_since(attempted) >= AUTO_CHECK_INTERVAL)
    }

    fn finish(&mut self, current: &str, result: std::result::Result<Report, CheckError>) {
        match result {
            Ok(report) => {
                self.checked_at = Some(SystemTime::now());
                match report.outcome(current) {
                    Outcome::UpToDate => {
                        self.status = Status::UpToDate;
                        self.reconcile_superseded(current);
                    }
                    Outcome::Available {
                        latest,
                        release_url,
                    } => {
                        let plan = self_install::plan_for_current_platform(
                            &release_url,
                            &latest,
                            &report.assets,
                        );
                        self.status = Status::Available {
                            latest: latest.clone(),
                            release_url,
                            plan,
                        };
                        self.reconcile_available(&latest);
                    }
                }
            }
            Err(error) => {
                self.status = Status::Failed {
                    kind: CheckFailureKind::from_error(&error),
                    detail: error.detail().to_owned(),
                };
            }
        }
    }

    fn reconcile_available(&mut self, latest: &str) {
        match &self.install {
            InstallStatus::Ready { candidate, .. } if candidate.version() != latest => {
                let candidate = candidate.clone();
                self.install = InstallStatus::Idle;
                self_install::discard_candidate(&candidate);
            }
            InstallStatus::Cancelled {
                latest: Some(known),
            }
            | InstallStatus::Failed {
                latest: Some(known),
                ..
            } if known != latest => {
                self.install = InstallStatus::Idle;
            }
            InstallStatus::Installed { .. } => {
                self.install = InstallStatus::Idle;
            }
            _ => {}
        }
    }

    fn reconcile_superseded(&mut self, current: &str) {
        if let InstallStatus::Ready { candidate, .. } = &self.install {
            let superseded = match (
                parse_version(candidate.version()),
                parse_version(current),
            ) {
                (Some(candidate), Some(current)) => candidate <= current,
                _ => false,
            };
            if superseded {
                let candidate = candidate.clone();
                self.install = InstallStatus::Idle;
                self_install::discard_candidate(&candidate);
            }
        }
    }

    fn begin_download(
        &mut self,
        candidate: self_install::ReleaseAssetCandidate,
        release_url: String,
    ) -> Option<(u64, Arc<AtomicBool>, Arc<Mutex<DownloadState>>)> {
        if matches!(
            self.install,
            InstallStatus::Downloading { .. } | InstallStatus::Installing { .. }
        ) {
            return None;
        }
        if let InstallStatus::Ready {
            candidate: existing,
            ..
        } = &self.install
        {
            if existing.version() == candidate.version
                && existing.asset.asset_name == candidate.asset_name
            {
                return None;
            }
            let existing = existing.clone();
            self_install::discard_candidate(&existing);
        }
        self.generation = self.generation.wrapping_add(1);
        let generation = self.generation;
        let cancel = Arc::new(AtomicBool::new(false));
        let progress = Arc::new(Mutex::new(DownloadState::default()));
        self.cancel = Some(Arc::clone(&cancel));
        self.install = InstallStatus::Downloading {
            latest: candidate.version.clone(),
            downloaded: 0,
            total: None,
        };
        let _ = release_url;
        Some((generation, cancel, progress))
    }

    fn apply_progress(
        &mut self,
        generation: u64,
        downloaded: u64,
        total: Option<u64>,
    ) -> bool {
        if self.generation != generation {
            return false;
        }
        if let InstallStatus::Downloading {
            downloaded: current,
            total: known,
            ..
        } = &mut self.install
        {
            *current = downloaded;
            *known = total;
        }
        true
    }

    fn apply_download_result(
        &mut self,
        generation: u64,
        result: std::result::Result<Candidate, InstallError>,
    ) -> bool {
        if self.generation != generation {
            return false;
        }
        self.cancel = None;
        match result {
            Ok(candidate) => {
                let latest = candidate.version().to_owned();
                let release_url = candidate.release_url.clone();
                self.install = InstallStatus::Ready {
                    latest,
                    release_url,
                    candidate,
                };
                self.refresh_backup();
            }
            Err(error) => {
                let latest = match &self.install {
                    InstallStatus::Downloading { latest, .. } => Some(latest.clone()),
                    _ => None,
                };
                let release_url = match &self.status {
                    Status::Available { release_url, .. } => Some(release_url.clone()),
                    _ => None,
                };
                self.install = if error.kind == InstallErrorKind::Cancelled {
                    InstallStatus::Cancelled { latest }
                } else {
                    InstallStatus::Failed {
                        latest,
                        kind: error.kind,
                        detail: error.detail,
                        release_url,
                        retry_candidate: None,
                    }
                };
            }
        }
        true
    }

    fn cancel_download(&mut self) {
        match &self.install {
            InstallStatus::Downloading { latest, .. } => {
                let latest = Some(latest.clone());
                if let Some(flag) = self.cancel.take() {
                    flag.store(true, Ordering::Relaxed);
                }
                self.generation = self.generation.wrapping_add(1);
                self.install = InstallStatus::Cancelled { latest };
            }
            InstallStatus::Ready {
                latest, candidate, ..
            } => {
                let latest = Some(latest.clone());
                let candidate = candidate.clone();
                self.install = InstallStatus::Cancelled { latest };
                self_install::discard_candidate(&candidate);
            }
            _ => {}
        }
    }

    fn begin_install(&mut self) -> Option<(u64, Candidate)> {
        let (candidate, latest) = match &mut self.install {
            InstallStatus::Ready { candidate, .. } => (candidate.clone(), candidate.version().to_owned()),
            InstallStatus::Failed {
                latest: Some(latest),
                retry_candidate: Some(candidate),
                ..
            } => (candidate.clone(), latest.clone()),
            _ => return None,
        };
        self.generation = self.generation.wrapping_add(1);
        let generation = self.generation;
        self.install_candidate = Some(candidate.clone());
        self.install = InstallStatus::Installing { latest };
        Some((generation, candidate))
    }

    fn apply_install_result(
        &mut self,
        generation: u64,
        result: std::result::Result<(), InstallError>,
    ) -> bool {
        if self.generation != generation {
            return false;
        }
        let latest = match &self.install {
            InstallStatus::Installing { latest } => Some(latest.clone()),
            _ => None,
        };
        let release_url = match &self.status {
            Status::Available { release_url, .. } => Some(release_url.clone()),
            _ => None,
        };
        match result {
            Ok(()) => {
                self.install_candidate = None;
                self.install = InstallStatus::HandedOff {
                    latest: latest.unwrap_or_default(),
                };
                self.refresh_backup();
                true
            }
            Err(error) => {
                let retry_candidate = match error.kind {
                    InstallErrorKind::Mount
                    | InstallErrorKind::Finder
                    | InstallErrorKind::Backup
                    | InstallErrorKind::Tooling
                    | InstallErrorKind::Busy
                    | InstallErrorKind::Internal => self.install_candidate.take(),
                    _ => {
                        if let Some(candidate) = self.install_candidate.take() {
                            self_install::discard_candidate(&candidate);
                        }
                        None
                    }
                };
                self.install = InstallStatus::Failed {
                    latest: latest.or_else(|| retry_candidate.as_ref().map(|c| c.version().to_owned())),
                    kind: error.kind,
                    detail: error.detail,
                    release_url,
                    retry_candidate,
                };
                false
            }
        }
    }

    fn refresh_backup(&mut self) {
        self.backup = self_install::updates_dir()
            .ok()
            .and_then(|dir| self_install::backup_info(&dir));
    }
}

/// Installs the global cache. Call once before opening the first window.
pub fn start(cx: &mut App) {
    let startup = self_install::reconcile_startup(CURRENT_VERSION);
    let mut update = AppUpdate {
        backup: startup.backup.clone(),
        ..AppUpdate::default()
    };
    if let Some(version) = startup.installed_version {
        update.install = InstallStatus::Installed { version };
    } else if let Some(candidate) = startup.candidate {
        let latest = candidate.version().to_owned();
        let release_url = candidate.release_url.clone();
        update.install = InstallStatus::Ready {
            latest,
            release_url,
            candidate,
        };
    }
    cx.set_global(update);
}

/// Starts a background check unless one is already running.
pub fn check(cx: &mut App) {
    if cx.global::<AppUpdate>().checking() {
        return;
    }
    {
        let update = cx.global_mut::<AppUpdate>();
        update.status = Status::Checking;
        update.attempted_at = Some(Instant::now());
    }
    // `read_report` launches `dshctl` and waits for it; run it off the UI thread.
    let task = cx.background_executor().spawn(async { read_report() });
    cx.spawn(async move |cx| {
        let result = task.await;
        let _ = cx.update_global::<AppUpdate, _>(|update, _| {
            update.finish(CURRENT_VERSION, result);
        });
    })
    .detach();
}

/// Checks automatically on the first visit to Settings and then at most once
/// per `AUTO_CHECK_INTERVAL`. A manual button press always checks immediately.
pub fn maybe_check(cx: &mut App) {
    if cx.global::<AppUpdate>().auto_check_due(Instant::now()) {
        check(cx);
    }
}

/// Starts downloading and verifying the available installer asset. Duplicate
/// calls while a download or installation is in progress are ignored.
pub fn start_download(cx: &mut App) {
    let Some((candidate, release_url)) = ({
        let update = cx.global::<AppUpdate>();
        match update.status() {
            Status::Available {
                latest,
                release_url,
                plan: InstallerPlan::Candidate(candidate),
            } if candidate.version == *latest => Some((candidate.clone(), release_url.clone())),
            _ => None,
        }
    }) else {
        return;
    };
    let Some((generation, cancel, progress)) = cx
        .global_mut::<AppUpdate>()
        .begin_download(candidate.clone(), release_url.clone())
    else {
        return;
    };
    let thread_progress = Arc::clone(&progress);
    let thread_cancel = Arc::clone(&cancel);
    let thread_candidate = candidate.clone();
    let thread_release = release_url.clone();
    std::thread::spawn(move || {
        let result = self_install::download_candidate(
            &thread_candidate,
            &thread_release,
            &thread_progress,
            &thread_cancel,
        );
        if let Ok(mut guard) = thread_progress.lock() {
            guard.finished = Some(result);
        }
    });
    let clock = cx.background_executor().clone();
    cx.spawn(async move |cx| {
        loop {
            clock.timer(Duration::from_millis(100)).await;
            let (downloaded, total, finished) = {
                let Ok(mut guard) = progress.lock() else {
                    break;
                };
                (guard.downloaded, guard.total, guard.finished.take())
            };
            let has_finished = finished.is_some();
            let mut applied = false;
            let _ = cx.update_global::<AppUpdate, _>(|update, _| {
                if update.generation != generation {
                    return;
                }
                applied = true;
                match finished {
                    Some(result) => {
                        update.apply_download_result(generation, result);
                    }
                    None => {
                        update.apply_progress(generation, downloaded, total);
                    }
                }
            });
            if has_finished || !applied {
                break;
            }
        }
    })
    .detach();
}

/// Cancels an in-progress download or discards a verified candidate that the
/// user chose not to install.
pub fn cancel_install(cx: &mut App) {
    cx.global_mut::<AppUpdate>().cancel_download();
}

/// Confirms installation of a verified candidate. On macOS this mounts the
/// DMG, verifies the app, opens Finder, and quits after the handoff succeeds.
pub fn confirm_install(cx: &mut App) {
    let Some((generation, candidate)) = cx.global_mut::<AppUpdate>().begin_install() else {
        return;
    };
    spawn_install(cx, generation, candidate);
}

/// Retries the installer handoff after a mount or Finder failure without
/// downloading the already verified candidate again.
pub fn retry_install(cx: &mut App) {
    let Some((generation, candidate)) = cx.global_mut::<AppUpdate>().begin_install() else {
        return;
    };
    spawn_install(cx, generation, candidate);
}

fn spawn_install(cx: &mut App, generation: u64, candidate: Candidate) {
    let task = cx
        .background_executor()
        .spawn(async move { self_install::install_with_finder(&candidate) });
    cx.spawn(async move |cx| {
        let result = task.await;
        let _ = cx.update(|cx| {
            let handed_off = {
                let update = cx.global_mut::<AppUpdate>();
                update.apply_install_result(generation, result)
            };
            if handed_off {
                // 已交给 Finder：完整退出桌面进程，已运行的 DSH 网关保持可用。
                cx.quit();
            }
        });
    })
    .detach();
}

fn checked_ago(elapsed: Duration, language: Language) -> String {
    let seconds = elapsed.as_secs();
    if seconds < 60 {
        language.text("Checked just now", "刚刚检查过").to_owned()
    } else if seconds < 60 * 60 {
        format!(
            "{}{}{}",
            language.text("Checked ", "上次检查于 "),
            seconds / 60,
            language.text(" min ago", " 分钟前"),
        )
    } else {
        format!(
            "{}{}{}",
            language.text("Checked ", "上次检查于 "),
            seconds / 3600,
            language.text(" hr ago", " 小时前"),
        )
    }
}

pub fn manual_reason_text(language: Language, reason: ManualReason) -> &'static str {
    match reason {
        ManualReason::Linux => language.text(
            "On Linux, download the release package from GitHub Releases and replace dshctl / dsh-desktop manually. In-app installation is not available.",
            "Linux 桌面端请从 GitHub Release 下载发行包并手工替换 dshctl / dsh-desktop，应用内不提供自动安装。",
        ),
        ManualReason::UnsupportedPlatform => language.text(
            "This platform does not support in-app installation. Open the release page for manual instructions.",
            "当前平台不支持应用内安装，请打开发布页查看手工安装说明。",
        ),
        ManualReason::Prerelease => language.text(
            "This release is a prerelease and has no verified install package. Open the release page for release notes.",
            "这是预发行版本，没有经过验证的安装包，请打开发布页查看发布说明。",
        ),
        ManualReason::InvalidVersion | ManualReason::VersionMismatch => language.text(
            "The release version does not match its installer package. Open the release page.",
            "发布版本与安装包不匹配，请打开发布页查看。",
        ),
        ManualReason::UntrustedReleaseUrl => language.text(
            "The release page is not a trusted repository address. Downloading is disabled.",
            "发布页不是可信的仓库地址，已禁用应用内下载。",
        ),
        ManualReason::MissingAsset => language.text(
            "This release has no installer package for this platform and architecture. Open the release page for manual installation.",
            "该版本没有适用于当前平台和架构的安装包，请打开发布页手工安装。",
        ),
        ManualReason::MissingChecksum => language.text(
            "This release is missing the installer's SHA-256 checksum file. Open the release page instead.",
            "该版本缺少安装包的 SHA-256 校验文件，请改用发布页手工安装。",
        ),
        ManualReason::DuplicateAsset | ManualReason::InvalidAssetName => language.text(
            "The release contains duplicate or invalid installer assets. Open the release page for manual installation.",
            "发行资产存在重复或异常文件，请打开发布页手工安装。",
        ),
    }
}

pub fn install_failure_text(language: Language, kind: InstallErrorKind) -> &'static str {
    match kind {
        InstallErrorKind::Cancelled => language.text("Download cancelled.", "已取消下载。"),
        InstallErrorKind::Network => language.text(
            "Download failed. Check your network and try again.",
            "下载失败，请检查网络后重试。",
        ),
        InstallErrorKind::Timeout => language.text(
            "The download timed out. Try again.",
            "下载超时，请重试。",
        ),
        InstallErrorKind::Http => language.text(
            "The installer asset is unavailable (HTTP 404). Open the release page instead.",
            "安装包暂不可用（HTTP 404），请改用发布页。",
        ),
        InstallErrorKind::TooLarge => language.text(
            "The installer exceeds the allowed size limit and was rejected.",
            "安装包超过允许的大小上限，已中止下载。",
        ),
        InstallErrorKind::Checksum => language.text(
            "Installer verification failed. The installed app and your data were not changed.",
            "安装包校验失败，已保留当前版本与数据。",
        ),
        InstallErrorKind::Redirect => language.text(
            "The download was redirected to an untrusted address and stopped.",
            "下载跳转到不受信任的地址，已中止。",
        ),
        InstallErrorKind::DiskFull => language.text(
            "There is not enough disk space to save the installer.",
            "磁盘空间不足，无法保存安装包。",
        ),
        InstallErrorKind::Io => language.text(
            "Could not save or read the installer file.",
            "无法保存或读取安装包文件。",
        ),
        InstallErrorKind::Mount => language.text(
            "Could not mount or verify the installer disk image.",
            "无法加载或校验安装器磁盘映像。",
        ),
        InstallErrorKind::BundleIdentity => language.text(
            "The installer app's bundle identity, version or architecture is invalid.",
            "安装器应用的身份、版本或架构校验失败。",
        ),
        InstallErrorKind::Signature => language.text(
            "The installer signature is missing, invalid, or does not match the installed app.",
            "安装器签名缺失、无效或与当前应用不符。",
        ),
        InstallErrorKind::Gatekeeper => language.text(
            "Gatekeeper did not accept the installer as a notarized Developer ID app.",
            "Gatekeeper 未接受该公证的 Developer ID 安装器。",
        ),
        InstallErrorKind::Finder => language.text(
            "Finder could not open the installer window. The current app is still running.",
            "Finder 无法打开安装器窗口，当前应用继续运行。",
        ),
        InstallErrorKind::Busy => language.text(
            "Another DSH Connect instance is already downloading or installing an update.",
            "另一个 DSH Connect 实例正在下载或安装更新，请稍后重试。",
        ),
        InstallErrorKind::Backup => language.text(
            "Could not back up the current app before installing. Nothing was changed.",
            "安装前无法备份当前应用，未做任何更改。",
        ),
        InstallErrorKind::Tooling => language.text(
            "A required macOS verification tool is unavailable. Install the Xcode Command Line Tools and retry.",
            "缺少必需的 macOS 校验工具，请安装 Xcode Command Line Tools 后重试。",
        ),
        InstallErrorKind::Unsupported => language.text(
            "In-app installation is not available on this system.",
            "当前系统不支持应用内安装。",
        ),
        InstallErrorKind::Internal => language.text(
            "The installer could not start. Try again.",
            "安装器启动失败，请重试。",
        ),
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Report {
    pub current: String,
    pub latest: String,
    pub available: bool,
    pub release_url: Option<String>,
    pub assets: Vec<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Outcome {
    UpToDate,
    Available { latest: String, release_url: String },
}

impl Report {
    /// Converts the CLI contract into one of the three success outcomes.
    /// `available` is only honoured when the release is really newer than the
    /// version compiled into this binary, so a stale or contradictory response
    /// can never offer a downgrade.
    pub fn outcome(&self, current: &str) -> Outcome {
        if !self.available || !version_is_newer(current, &self.latest) {
            return Outcome::UpToDate;
        }
        match &self.release_url {
            Some(release_url) => Outcome::Available {
                latest: self.latest.clone(),
                release_url: release_url.clone(),
            },
            None => Outcome::UpToDate,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum CheckError {
    /// `dshctl` could not be launched or exited unsuccessfully.
    Command(String),
    /// The CLI produced a `{"error":"…"}` payload.
    Reported(String),
    /// The CLI output did not match the documented contract.
    Output(String),
}

impl CheckError {
    pub fn detail(&self) -> &str {
        match self {
            Self::Command(detail) | Self::Reported(detail) | Self::Output(detail) => detail,
        }
    }

    pub fn kind(&self) -> CheckFailureKind {
        CheckFailureKind::from_error(self)
    }
}

impl std::fmt::Display for CheckError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.detail())
    }
}

#[derive(Deserialize)]
struct Payload {
    #[serde(default)]
    error: Option<String>,
    #[serde(default)]
    current: Option<String>,
    #[serde(default)]
    latest: Option<String>,
    #[serde(default)]
    available: Option<bool>,
    #[serde(default)]
    release_url: Option<String>,
    #[serde(default)]
    assets: Vec<String>,
}

fn required(value: Option<String>, field: &str) -> std::result::Result<String, CheckError> {
    value
        .map(|value| value.trim().to_owned())
        .filter(|value| !value.is_empty())
        .ok_or_else(|| CheckError::Output(format!("the update response is missing \"{field}\"")))
}

/// Pure parser for the `dshctl self check --json` contract. Kept separate from
/// `read_report` so it can be unit-tested without a network or a subprocess.
pub fn parse_response(raw: &str) -> std::result::Result<Report, CheckError> {
    let payload: Payload = serde_json::from_str(raw.trim())
        .map_err(|error| CheckError::Output(format!("invalid update response: {error}")))?;
    if let Some(error) = payload.error {
        return Err(CheckError::Reported(error));
    }
    let current = required(payload.current, "current")?;
    let latest = required(payload.latest, "latest")?;
    let available = payload
        .available
        .ok_or_else(|| CheckError::Output("the update response is missing \"available\"".into()))?;
    if available {
        if parse_version(&latest).is_none() {
            return Err(CheckError::Output(format!(
                "the update response contains an invalid version: {latest}"
            )));
        }
        let release_url = required(payload.release_url, "release_url")?;
        ensure_safe_release_url(&release_url)?;
        return Ok(Report {
            current,
            latest,
            available,
            release_url: Some(release_url),
            assets: payload.assets,
        });
    }
    Ok(Report {
        current,
        latest,
        available,
        release_url: payload.release_url,
        assets: payload.assets,
    })
}

fn parse_version(raw: &str) -> Option<Version> {
    let raw = raw.trim();
    let raw = raw.strip_prefix(['v', 'V']).unwrap_or(raw);
    Version::parse(raw).ok()
}

fn version_is_newer(current: &str, latest: &str) -> bool {
    matches!(
        (parse_version(current), parse_version(latest)),
        (Some(current), Some(latest)) if latest > current
    )
}

/// The release URL is supplied by a subprocess, so only allow this repository's
/// plain HTTPS release tag page with no embedded credentials, query or fragment.
fn safe_release_url(raw: &str) -> bool {
    self_install::parse_release_tag(raw).is_some()
        && Url::parse(raw).is_ok_and(|url| {
            url.username().is_empty() && url.password().is_none()
        })
}

fn ensure_safe_release_url(raw: &str) -> std::result::Result<(), CheckError> {
    if safe_release_url(raw) {
        Ok(())
    } else {
        Err(CheckError::Output(
            "the update response contains an invalid release_url".into(),
        ))
    }
}

fn parse_error_payload(raw: &str) -> Option<String> {
    for line in raw.lines().rev() {
        let line = line.trim();
        if line.is_empty() {
            continue;
        }
        let Ok(value) = serde_json::from_str::<serde_json::Value>(line) else {
            continue;
        };
        if let Some(error) = value.get("error").and_then(|error| error.as_str()) {
            let error = error.trim();
            if !error.is_empty() {
                return Some(error.to_owned());
            }
        }
    }
    None
}

/// 把 dshctl 子进程退出状态、stdout 与 stderr 映射为契约结果，明确区分：
/// - 启动失败/非零退出且无 JSON 错误：`Command`
/// - 非零退出但 stderr 为 `{"error":"…"}`：`Reported`
/// - 成功退出但输出不符合 JSON 契约：`Output`
pub fn classify_cli_output(
    success: bool,
    stdout: &str,
    stderr: &str,
    exit_code: Option<i32>,
) -> std::result::Result<Report, CheckError> {
    if success {
        return parse_response(stdout);
    }
    if let Some(error) = parse_error_payload(stderr).or_else(|| parse_error_payload(stdout)) {
        return Err(CheckError::Reported(error));
    }
    let detail = if stderr.trim().is_empty() {
        format!(
            "dshctl exited unsuccessfully{}",
            exit_code
                .map(|code| format!(" (status {code})"))
                .unwrap_or_default()
        )
    } else {
        stderr.trim().chars().take(300).collect()
    };
    Err(CheckError::Command(detail))
}

fn read_report() -> std::result::Result<Report, CheckError> {
    let output = crate::cli_output(&["self", "check", "--json"])
        .map_err(|error| CheckError::Command(error.to_string()))?;
    classify_cli_output(
        output.status.success(),
        &String::from_utf8_lossy(&output.stdout),
        &String::from_utf8_lossy(&output.stderr),
        output.status.code(),
    )
}

/// Opens the release page in the user's normal browser. The child process is
/// reaped on a detached thread so the UI thread never waits for it.
pub fn open_release_page(raw: &str) -> Result<()> {
    ensure!(safe_release_url(raw), "Unexpected release page address");
    let program = if cfg!(target_os = "macos") {
        "/usr/bin/open"
    } else {
        "xdg-open"
    };
    let mut child = Command::new(program)
        .arg(raw)
        .spawn()
        .context("Open the download page in the system browser")?;
    std::thread::spawn(move || {
        let _ = child.wait();
    });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::self_install::ReleaseAssetCandidate;
    use std::path::PathBuf;

    /// 由 CLI `derived_assets` 的实际序列化结果生成的契约黄金文件；CLI 单测
    /// `self_check_json_matches_desktop_contract_fixture` 保证两边同步，避免再出现
    /// 手工 fixture 包含 DMG 而真实 CLI 输出没有 DMG 的假阳性。
    const RELEASE: &str = include_str!("../tests/fixtures/self-check-v0.6.14.json");

    fn candidate(version: &str) -> Candidate {
        Candidate {
            asset: ReleaseAssetCandidate {
                version: version.into(),
                tag: format!("v{version}"),
                asset_name: format!("DSH-Connect-{version}-macos-universal.dmg"),
                checksum_name: format!("DSH-Connect-{version}-macos-universal.dmg.sha256"),
                download_url: format!(
                    "https://github.com/BBBOND/DSH-Connect/releases/download/v{version}/DSH-Connect-{version}-macos-universal.dmg"
                ),
                checksum_url: format!(
                    "https://github.com/BBBOND/DSH-Connect/releases/download/v{version}/DSH-Connect-{version}-macos-universal.dmg.sha256"
                ),
                arch: "universal".into(),
            },
            release_url: format!("https://github.com/BBBOND/DSH-Connect/releases/tag/v{version}"),
            path: PathBuf::from(format!("/tmp/{version}.dmg")),
            sha256: "0".repeat(64),
        }
    }

    #[test]
    fn parses_a_new_release_and_reports_the_download_page() {
        let report = parse_response(RELEASE).unwrap();
        assert_eq!(report.current, "0.6.13");
        assert_eq!(report.latest, "0.6.14");
        assert!(report.available);
        assert_eq!(report.assets.len(), 8);
        assert!(report.assets.iter().any(|name| name == "DSH-Connect-0.6.14-macos-universal.dmg"));
        assert!(report.assets.iter().any(|name| name == "DSH-Connect-0.6.14-macos-universal.dmg.sha256"));
        assert_eq!(
            report.outcome("0.6.13"),
            Outcome::Available {
                latest: "0.6.14".into(),
                release_url: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14".into(),
            }
        );
    }

    #[test]
    fn parses_the_up_to_date_response() {
        let report = parse_response(
            r#"{"current":"0.6.14","latest":"0.6.14","available":false,"assets":[]}"#,
        )
        .unwrap();
        assert!(!report.available);
        assert_eq!(report.outcome("0.6.14"), Outcome::UpToDate);
    }

    #[test]
    fn maps_error_payloads_and_broken_output_to_failures() {
        assert_eq!(
            parse_response(r#"{"error":"Could not reach GitHub"}"#),
            Err(CheckError::Reported("Could not reach GitHub".into()))
        );
        assert!(matches!(
            parse_response("not json"),
            Err(CheckError::Output(_))
        ));
        assert!(matches!(
            parse_response(r#"{"current":"0.6.13","latest":"0.6.14","available":true}"#),
            Err(CheckError::Output(_))
        ));
        assert!(matches!(
            parse_response(
                r#"{"current":"0.6.13","latest":"0.6.14","available":true,"release_url":"file:///tmp/app.dmg"}"#
            ),
            Err(CheckError::Output(_))
        ));
        assert!(matches!(
            parse_response(
                r#"{"current":"0.6.13","latest":"0.6.14","available":true,"release_url":"https://evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.14"}"#
            ),
            Err(CheckError::Output(_))
        ));
        assert_eq!(
            CheckError::Command("dshctl not found".into()).detail(),
            "dshctl not found"
        );
        assert_eq!(
            CheckError::Command("x".into()).kind(),
            CheckFailureKind::Command
        );
        assert_eq!(
            CheckError::Reported("x".into()).kind(),
            CheckFailureKind::Reported
        );
        assert_eq!(
            CheckError::Output("x".into()).kind(),
            CheckFailureKind::Output
        );
    }

    #[test]
    fn cli_exit_codes_and_error_payloads_are_classified_separately() {
        assert!(matches!(
            classify_cli_output(false, "", "", Some(1)),
            Err(CheckError::Command(_))
        ));
        assert!(matches!(
            classify_cli_output(false, "", "not found", Some(127)),
            Err(CheckError::Command(_))
        ));
        assert_eq!(
            classify_cli_output(
                false,
                "",
                "warning: web failed\n{\"error\":\"无法获取最新 Release\"}\n",
                Some(1)
            ),
            Err(CheckError::Reported("无法获取最新 Release".into()))
        );
        assert!(matches!(
            classify_cli_output(true, "not json", "", Some(0)),
            Err(CheckError::Output(_))
        ));
        let report = classify_cli_output(true, RELEASE, "", Some(0)).unwrap();
        assert!(report.available);
    }

    #[test]
    fn release_versions_must_be_strictly_newer() {
        assert!(version_is_newer("0.6.13", "0.6.14"));
        assert!(version_is_newer("v0.6.13", "0.6.14"));
        assert!(version_is_newer("0.6.13-beta.1", "0.6.13"));
        assert!(!version_is_newer("0.6.14", "0.6.14"));
        assert!(!version_is_newer("0.6.14", "0.6.13"));
        assert!(!version_is_newer("0.6.13", "0.6.13-beta.1"));
        assert!(!version_is_newer("not-a-version", "0.6.14"));

        let report = parse_response(
            r#"{"current":"0.6.14","latest":"0.6.13","available":true,"release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.13"}"#,
        )
        .unwrap();
        assert_eq!(report.outcome("0.6.14"), Outcome::UpToDate);
    }

    #[test]
    fn only_plain_https_release_pages_are_opened() {
        assert!(safe_release_url(
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
        ));
        assert!(!safe_release_url("http://github.com/BBBOND/DSH-Connect"));
        assert!(!safe_release_url("file:///Users/example/Downloads/app.dmg"));
        assert!(!safe_release_url("javascript:alert(1)"));
        assert!(!safe_release_url("https://github.com@evil.example/release"));
        assert!(!safe_release_url(
            "https://evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.14"
        ));
        assert!(!safe_release_url(
            "https://github.com/other/repo/releases/tag/v0.6.14"
        ));
        assert!(!safe_release_url("not a url"));
    }

    #[test]
    fn automatic_checks_are_throttled() {
        let now = Instant::now();
        let mut update = AppUpdate::default();
        assert!(update.auto_check_due(now));

        update.attempted_at = Some(now);
        assert!(!update.auto_check_due(now));

        update.attempted_at = Some(now - AUTO_CHECK_INTERVAL - Duration::from_secs(1));
        assert!(update.auto_check_due(now));

        update.status = Status::Checking;
        update.attempted_at = None;
        assert!(!update.auto_check_due(now));
    }

    #[test]
    fn completed_checks_cache_the_result_and_its_time() {
        let mut update = AppUpdate::default();
        update.status = Status::Checking;
        update.finish("0.6.13", Ok(parse_response(RELEASE).unwrap()));
        let (latest, release_url, plan) = match update.status() {
            Status::Available {
                latest,
                release_url,
                plan,
            } => (latest.clone(), release_url.clone(), plan.clone()),
            other => panic!("unexpected status {other:?}"),
        };
        assert_eq!(latest, "0.6.14");
        assert_eq!(
            release_url,
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14"
        );
        if cfg!(target_os = "macos") {
            assert!(matches!(plan, InstallerPlan::Candidate(_)), "{plan:?}");
        } else {
            assert_eq!(plan, InstallerPlan::Manual(ManualReason::Linux));
        }
        let checked_at = update.checked_at.expect("a successful check is timed");
        assert!(update.checked_text(Language::English).is_some());

        update.finish("0.6.13", Err(CheckError::Command("dshctl failed".into())));
        assert_eq!(
            update.status(),
            &Status::Failed {
                kind: CheckFailureKind::Command,
                detail: "dshctl failed".into()
            }
        );
        update.finish(
            "0.6.13",
            Err(CheckError::Reported("rate limited".into())),
        );
        assert_eq!(
            update.status(),
            &Status::Failed {
                kind: CheckFailureKind::Reported,
                detail: "rate limited".into()
            }
        );
        // A failed re-check keeps the time of the last successful check.
        assert_eq!(update.checked_at, Some(checked_at));

        update.finish(
            "0.6.13",
            Ok(
                parse_response(r#"{"current":"0.6.13","latest":"0.6.14","available":true,"release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14","assets":["DSH-Connect-0.6.14-macos-universal.dmg"]}"#)
                    .unwrap(),
            ),
        );
        assert!(matches!(
            update.status(),
            Status::Available {
                plan: InstallerPlan::Manual(ManualReason::MissingChecksum),
                ..
            }
        ));

        update.finish(
            "0.6.13",
            Ok(
                parse_response(r#"{"current":"0.6.13","latest":"0.6.13","available":false}"#)
                    .unwrap(),
            ),
        );
        assert_eq!(update.status(), &Status::UpToDate);
    }

    #[test]
    fn checked_time_is_rendered_in_both_languages() {
        assert_eq!(
            checked_ago(Duration::from_secs(20), Language::English),
            "Checked just now"
        );
        assert_eq!(
            checked_ago(Duration::from_secs(3 * 60), Language::English),
            "Checked 3 min ago"
        );
        assert_eq!(
            checked_ago(Duration::from_secs(2 * 60 * 60), Language::English),
            "Checked 2 hr ago"
        );
        assert_eq!(
            checked_ago(Duration::from_secs(3 * 60), Language::Chinese),
            "上次检查于 3 分钟前"
        );
    }

    fn candidate_asset(version: &str) -> ReleaseAssetCandidate {
        ReleaseAssetCandidate {
            version: version.into(),
            tag: format!("v{version}"),
            asset_name: format!("DSH-Connect-{version}-macos-universal.dmg"),
            checksum_name: format!("DSH-Connect-{version}-macos-universal.dmg.sha256"),
            download_url: format!(
                "https://github.com/BBBOND/DSH-Connect/releases/download/v{version}/DSH-Connect-{version}-macos-universal.dmg"
            ),
            checksum_url: format!(
                "https://github.com/BBBOND/DSH-Connect/releases/download/v{version}/DSH-Connect-{version}-macos-universal.dmg.sha256"
            ),
            arch: "universal".into(),
        }
    }

    #[test]
    fn duplicate_download_requests_are_ignored_while_in_progress() {
        let mut update = AppUpdate::default();
        let first = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .expect("first download starts");
        assert!(matches!(
            update.install(),
            InstallStatus::Downloading { latest, .. } if latest == "0.6.14"
        ));
        assert!(
            update
                .begin_download(candidate_asset("0.6.14"), "page".into())
                .is_none(),
            "a second download while running must be ignored"
        );
        let generation = first.0;
        update.apply_progress(generation, 128, Some(1024));
        match update.install() {
            InstallStatus::Downloading {
                downloaded, total, ..
            } => {
                assert_eq!(*downloaded, 128);
                assert_eq!(*total, Some(1024));
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn completed_download_enters_confirmation_and_cancel_discards_it() {
        let dir = tempfile::Builder::new().tempdir().unwrap();
        let mut installed_candidate = candidate("0.6.14");
        installed_candidate.path = dir.path().join("candidate.dmg");
        fs::write(&installed_candidate.path, b"dmg").unwrap();
        let mut update = AppUpdate::default();
        let (generation, _cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        assert!(update.apply_download_result(generation, Ok(installed_candidate.clone())));
        assert!(matches!(
            update.install(),
            InstallStatus::Ready { latest, .. } if latest == "0.6.14"
        ));
        // Duplicate download while Ready for the same asset is ignored.
        assert!(
            update
                .begin_download(candidate_asset("0.6.14"), "page".into())
                .is_none()
        );
        update.cancel_download();
        assert!(matches!(
            update.install(),
            InstallStatus::Cancelled { latest: Some(latest) } if latest == "0.6.14"
        ));
    }

    #[test]
    fn stale_download_results_are_ignored_after_cancel() {
        let mut update = AppUpdate::default();
        let (generation, cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        update.cancel_download();
        assert!(cancel.load(Ordering::Relaxed));
        assert!(!update.apply_download_result(
            generation,
            Err(InstallError::new(InstallErrorKind::Cancelled, "cancelled"))
        ));
        assert!(matches!(
            update.install(),
            InstallStatus::Cancelled { latest: Some(latest) } if latest == "0.6.14"
        ));
        assert!(!update.apply_progress(generation, 10, Some(20)));
    }

    #[test]
    fn installed_notice_is_cleared_when_a_newer_release_is_reported() {
        let mut update = AppUpdate::default();
        update.install = InstallStatus::Installed {
            version: "0.6.14".into(),
        };
        update.finish(
            "0.6.14",
            Ok(parse_response(
                r#"{"current":"0.6.14","latest":"0.6.15","available":true,"release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.15","assets":["DSH-Connect-0.6.15-macos-universal.dmg","DSH-Connect-0.6.15-macos-universal.dmg.sha256"]}"#,
            )
            .unwrap()),
        );
        assert!(matches!(update.status(), Status::Available { latest, .. } if latest == "0.6.15"));
        assert!(matches!(update.install(), InstallStatus::Idle));
    }

    #[test]
    fn failed_download_reports_kind_and_retry_without_claiming_success() {
        let mut update = AppUpdate::default();
        update.status = Status::Available {
            latest: "0.6.14".into(),
            release_url: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14".into(),
            plan: InstallerPlan::Candidate(candidate_asset("0.6.14")),
        };
        let (generation, _cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        assert!(update.apply_download_result(
            generation,
            Err(InstallError::new(InstallErrorKind::Checksum, "digest mismatch"))
        ));
        match update.install() {
            InstallStatus::Failed {
                kind,
                latest,
                release_url,
                retry_candidate,
                ..
            } => {
                assert_eq!(*kind, InstallErrorKind::Checksum);
                assert_eq!(latest.as_deref(), Some("0.6.14"));
                assert_eq!(
                    release_url.as_deref(),
                    Some("https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14")
                );
                assert!(retry_candidate.is_none());
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn single_handoff_and_finder_failure_keep_app_running() {
        let dir = tempfile::Builder::new().tempdir().unwrap();
        let mut installed_candidate = candidate("0.6.14");
        installed_candidate.path = dir.path().join("candidate.dmg");
        fs::write(&installed_candidate.path, b"dmg").unwrap();
        let mut update = AppUpdate::default();
        update.status = Status::Available {
            latest: "0.6.14".into(),
            release_url: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14".into(),
            plan: InstallerPlan::Candidate(candidate_asset("0.6.14")),
        };
        let (generation, _cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        assert!(update.apply_download_result(generation, Ok(installed_candidate.clone())));
        let (install_generation, selected) = update.begin_install().expect("install starts");
        assert_eq!(selected.path, installed_candidate.path);
        assert!(
            update.begin_install().is_none(),
            "only one installer handoff is allowed at a time"
        );

        let quit = update.apply_install_result(
            install_generation,
            Err(InstallError::new(InstallErrorKind::Finder, "open failed")),
        );
        assert!(!quit, "Finder failure must keep the app running");
        match update.install() {
            InstallStatus::Failed {
                kind,
                retry_candidate: Some(retry),
                ..
            } => {
                assert_eq!(*kind, InstallErrorKind::Finder);
                assert_eq!(retry.path, installed_candidate.path);
                assert!(retry.path.exists(), "candidate kept for retry");
            }
            other => panic!("unexpected {other:?}"),
        }

        // Retry after a mount/Finder failure reuses the verified candidate.
        let (retry_generation, _) = update.begin_install().expect("retry starts");
        let quit = update.apply_install_result(retry_generation, Ok(()));
        assert!(quit, "successful handoff asks the app to quit");
        assert!(matches!(update.install(), InstallStatus::HandedOff { .. }));
    }

    #[test]
    fn identity_failure_discards_candidate_and_does_not_quit() {
        let dir = tempfile::Builder::new().tempdir().unwrap();
        let mut installed_candidate = candidate("0.6.14");
        installed_candidate.path = dir.path().join("candidate.dmg");
        fs::write(&installed_candidate.path, b"dmg").unwrap();
        let mut update = AppUpdate::default();
        let (generation, _cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        assert!(update.apply_download_result(generation, Ok(installed_candidate.clone())));
        let (install_generation, _) = update.begin_install().unwrap();
        let quit = update.apply_install_result(
            install_generation,
            Err(InstallError::new(
                InstallErrorKind::Signature,
                "not Developer ID signed",
            )),
        );
        assert!(!quit);
        assert!(matches!(
            update.install(),
            InstallStatus::Failed {
                retry_candidate: None,
                kind: InstallErrorKind::Signature,
                ..
            }
        ));
    }

    use std::fs;

    #[test]
    fn new_release_check_discards_superseded_ready_candidate() {
        let dir = tempfile::Builder::new().tempdir().unwrap();
        let mut old_candidate = candidate("0.6.14");
        old_candidate.path = dir.path().join("old.dmg");
        fs::write(&old_candidate.path, b"old").unwrap();
        let mut update = AppUpdate::default();
        let (generation, _cancel, _progress) = update
            .begin_download(candidate_asset("0.6.14"), "page".into())
            .unwrap();
        assert!(update.apply_download_result(generation, Ok(old_candidate.clone())));
        update.finish("0.6.13", Ok(parse_response(RELEASE).unwrap()));
        assert_eq!(update.status().clone(), {
            let report = parse_response(RELEASE).unwrap();
            let plan = self_install::plan_for_current_platform(
                "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
                "0.6.14",
                &report.assets,
            );
            Status::Available {
                latest: "0.6.14".into(),
                release_url: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14".into(),
                plan,
            }
        });
        // Same version keeps the ready candidate.
        assert!(matches!(update.install(), InstallStatus::Ready { .. }));
        assert!(old_candidate.path.exists());

        // UpToDate for a version >= the candidate discards it.
        update.finish(
            "0.6.14",
            Ok(parse_response(
                r#"{"current":"0.6.14","latest":"0.6.14","available":false}"#,
            )
            .unwrap()),
        );
        assert_eq!(update.status(), &Status::UpToDate);
        assert!(matches!(update.install(), InstallStatus::Idle));
    }
}
