//! Checks for a newer release of the DSH Connect desktop app itself.
//!
//! The update source is the GitHub Release for this repository. The actual
//! check is delegated to `dshctl self check --json`, which owns the network
//! access and the release contract:
//!
//! ```json
//! {"current":"0.6.13","latest":"0.6.14","available":true,
//!  "release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
//!  "assets":["DSH-Connect-0.6.14-macos-universal.dmg"]}
//! ```
//!
//! This intentionally only checks and opens the download page in the system
//! browser. It never downloads, unpacks, or replaces the app bundle: replacing
//! a `.app` while macOS is running it is unsafe, so installation stays a
//! deliberate user action from the release page.

use std::{
    process::Command,
    time::{Duration, Instant, SystemTime},
};

use anyhow::{Context, Result, ensure};
use gpui::{App, Global};
use semver::Version;
use serde::Deserialize;
use url::Url;

use crate::locale::Language;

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
    },
    Failed {
        detail: String,
    },
}

/// Process-wide cache of the last self-update check. A global keeps the result
/// and its timestamp when the Settings page (or the window) is closed and
/// reopened, avoiding a new subprocess call every time the page is shown.
#[derive(Default)]
pub struct AppUpdate {
    status: Status,
    checked_at: Option<SystemTime>,
    attempted_at: Option<Instant>,
}

impl Global for AppUpdate {}

impl AppUpdate {
    pub fn status(&self) -> &Status {
        &self.status
    }

    pub fn checking(&self) -> bool {
        matches!(self.status, Status::Checking)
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
        self.status = match result {
            Ok(report) => {
                self.checked_at = Some(SystemTime::now());
                match report.outcome(current) {
                    Outcome::UpToDate => Status::UpToDate,
                    Outcome::Available {
                        latest,
                        release_url,
                    } => Status::Available {
                        latest,
                        release_url,
                    },
                }
            }
            Err(error) => Status::Failed {
                detail: error.detail().to_owned(),
            },
        };
    }
}

/// Installs the global cache. Call once before opening the first window.
pub fn start(cx: &mut App) {
    cx.set_global(AppUpdate::default());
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

/// The release URL is supplied by a subprocess, so only allow a plain HTTPS
/// address with a host and no embedded credentials. This rejects `file:` and
/// other schemes before handing the URL to the system browser.
fn safe_release_url(raw: &str) -> bool {
    Url::parse(raw).is_ok_and(|url| {
        url.scheme() == "https"
            && url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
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

fn read_report() -> std::result::Result<Report, CheckError> {
    let output = crate::cli(&["self", "check", "--json"])
        .map_err(|error| CheckError::Command(error.to_string()))?;
    parse_response(&output)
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

    const RELEASE: &str = r#"{
        "current": "0.6.13",
        "latest": "0.6.14",
        "available": true,
        "release_url": "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14",
        "assets": [
            "DSH-Connect-0.6.14-macos-universal.dmg",
            "DSH-Connect-0.6.14-linux-x86_64.tar.gz"
        ]
    }"#;

    #[test]
    fn parses_a_new_release_and_reports_the_download_page() {
        let report = parse_response(RELEASE).unwrap();
        assert_eq!(report.current, "0.6.13");
        assert_eq!(report.latest, "0.6.14");
        assert!(report.available);
        assert_eq!(report.assets.len(), 2);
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
        assert_eq!(
            CheckError::Command("dshctl not found".into()).detail(),
            "dshctl not found"
        );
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
        assert_eq!(
            update.status(),
            &Status::Available {
                latest: "0.6.14".into(),
                release_url: "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.14".into(),
            }
        );
        let checked_at = update.checked_at.expect("a successful check is timed");
        assert!(update.checked_text(Language::English).is_some());

        update.finish("0.6.13", Err(CheckError::Command("dshctl failed".into())));
        assert_eq!(
            update.status(),
            &Status::Failed {
                detail: "dshctl failed".into()
            }
        );
        // A failed re-check keeps the time of the last successful check.
        assert_eq!(update.checked_at, Some(checked_at));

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
}
