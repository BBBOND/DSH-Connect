use std::{
    fs::File,
    path::PathBuf,
    time::{Duration, Instant, SystemTime},
};

use anyhow::{Context, Result, ensure};
use gpui::{App, Global};
use semver::Version;
use serde::{Deserialize, Serialize};

use crate::locale::Language;

pub const CHECK_INTERVAL: Duration = Duration::from_secs(30 * 60);
pub const PAGE_SIZE: usize = 6;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Channel {
    Stable,
    Rc,
    Beta,
    Alpha,
    Other,
}

impl Channel {
    pub const ALL: [Self; 5] = [Self::Stable, Self::Rc, Self::Beta, Self::Alpha, Self::Other];

    pub fn of(version: &Version) -> Self {
        match version.pre.as_str().split(['.', '-']).next().unwrap_or("") {
            "" => Self::Stable,
            "rc" => Self::Rc,
            "beta" => Self::Beta,
            "alpha" => Self::Alpha,
            _ => Self::Other,
        }
    }

    pub fn label(self, language: Language) -> &'static str {
        match self {
            Self::Stable => language.text("Stable", "稳定版"),
            Self::Rc => language.text("RC", "RC 候选版"),
            Self::Beta => language.text("Beta", "Beta 测试版"),
            Self::Alpha => language.text("Alpha", "Alpha 预览版"),
            Self::Other => language.text("Other", "其他"),
        }
    }
}

#[derive(Default)]
pub struct Feed {
    releases: Vec<Version>,
    checked_at: Option<SystemTime>,
    attempted_at: Option<Instant>,
    pub checking: bool,
    pub failed: bool,
}

impl Global for Feed {}

impl Feed {
    pub fn versions(&self, channel: Channel) -> Vec<&Version> {
        self.releases
            .iter()
            .filter(|version| Channel::of(version) == channel)
            .collect()
    }

    pub fn status(&self, language: Language) -> String {
        if self.checking {
            return language
                .text("Checking for updates…", "正在检查更新…")
                .into();
        }
        if self.failed {
            return if self.checked_at.is_some() {
                language.text(
                    "Check failed. Showing the last known releases.",
                    "检查更新失败，显示上次获取的版本。",
                )
            } else {
                language.text(
                    "Couldn’t check for updates. Try again.",
                    "无法检查更新，请重试。",
                )
            }
            .into();
        }
        match self.checked_at.and_then(|time| time.elapsed().ok()) {
            Some(elapsed) if elapsed.as_secs() < 60 => {
                language.text("Checked just now", "刚刚检查过").into()
            }
            Some(elapsed) if elapsed.as_secs() < 60 * 60 => format!(
                "{}{}{}",
                language.text("Checked ", "上次检查于 "),
                elapsed.as_secs() / 60,
                language.text(" min ago", " 分钟前"),
            ),
            Some(elapsed) => format!(
                "{}{}{}",
                language.text("Checked ", "上次检查于 "),
                elapsed.as_secs() / 3600,
                language.text(" hr ago", " 小时前"),
            ),
            None => language
                .text("Checks every 30 min", "每 30 分钟自动检查")
                .into(),
        }
    }

    fn check_delay(&self) -> Duration {
        self.attempted_at.map_or_else(
            || self.checked_at.map_or(Duration::ZERO, cache_delay),
            |attempt| CHECK_INTERVAL.saturating_sub(attempt.elapsed()),
        )
    }
}

#[derive(Serialize, Deserialize)]
struct Cache {
    checked_at: SystemTime,
    published: Vec<String>,
}

impl Cache {
    fn path() -> Option<PathBuf> {
        let dir = std::env::var_os("DSHCTL_STATE_DIR")
            .map(PathBuf::from)
            .or_else(|| std::env::var_os("HOME").map(|home| PathBuf::from(home).join(".dshctl")))?;
        dir.is_absolute().then(|| dir.join("desktop-releases.json"))
    }

    fn load() -> Option<Self> {
        let path = Self::path()?;
        let file = File::open(path).ok()?;
        serde_json::from_reader(file).ok()
    }

    fn save(&self) -> Result<()> {
        let path = Self::path().context("locate DSH state directory")?;
        let dir = path.parent().context("locate release cache directory")?;
        let mut file = tempfile::NamedTempFile::new_in(dir)?;
        serde_json::to_writer(file.as_file_mut(), self)?;
        file.persist(path)?;
        Ok(())
    }
}

fn cache_delay(checked_at: SystemTime) -> Duration {
    checked_at.elapsed().ok().map_or(Duration::ZERO, |elapsed| {
        CHECK_INTERVAL.saturating_sub(elapsed)
    })
}

fn sorted_releases(published: &[String]) -> Result<Vec<Version>> {
    let mut versions: Vec<_> = published
        .iter()
        .filter_map(|value| Version::parse(value).ok())
        .collect();
    ensure!(
        !versions.is_empty(),
        "the registry returned no DSH versions"
    );
    versions.sort_unstable_by(|left, right| right.cmp(left));
    versions.dedup();
    Ok(versions)
}

fn read_releases() -> Result<(Vec<Version>, SystemTime)> {
    let published: Vec<String> = serde_json::from_str(&super::cli(&["dsh", "versions"])?)?;
    let releases = sorted_releases(&published)?;
    let checked_at = SystemTime::now();
    // An unavailable cache must not hide successfully checked releases.
    let _ = Cache {
        checked_at,
        published,
    }
    .save();
    Ok((releases, checked_at))
}

pub fn start(cx: &mut App) {
    let saved = Cache::load().and_then(|cache| {
        sorted_releases(&cache.published)
            .ok()
            .map(|releases| (releases, cache.checked_at))
    });
    cx.set_global(match saved {
        Some((releases, checked_at)) => Feed {
            releases,
            checked_at: Some(checked_at),
            ..Default::default()
        },
        None => Feed::default(),
    });
    let clock = cx.background_executor().clone();
    cx.spawn(async move |cx| {
        while let Ok(delay) = cx.update(|cx| {
            let feed = cx.global::<Feed>();
            let delay = feed.check_delay();
            if delay.is_zero() {
                check(cx);
                CHECK_INTERVAL
            } else {
                delay
            }
        }) {
            clock.timer(delay).await;
        }
    })
    .detach();
}

pub fn check(cx: &mut App) {
    if cx.global::<Feed>().checking {
        return;
    }
    let feed = cx.global_mut::<Feed>();
    feed.checking = true;
    feed.failed = false;
    feed.attempted_at = Some(Instant::now());
    let task = cx.background_executor().spawn(async { read_releases() });
    cx.spawn(async move |cx| {
        let result = task.await;
        let _ = cx.update_global::<Feed, _>(|feed, _| {
            feed.checking = false;
            match result {
                Ok((releases, checked_at)) => {
                    feed.releases = releases;
                    feed.checked_at = Some(checked_at);
                }
                Err(_) => feed.failed = true,
            }
        });
    })
    .detach();
}

#[cfg(target_os = "linux")]
pub fn check_without_window() {
    if Cache::load().is_some_and(|cache| {
        !cache_delay(cache.checked_at).is_zero()
            && cache
                .published
                .iter()
                .any(|value| Version::parse(value).is_ok())
    }) {
        return;
    }
    let _ = read_releases();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registry_versions_sort_numerically_and_stay_in_their_channel() {
        let versions = sorted_releases(
            &[
                "0.2.3-alpha.2",
                "0.2.3-alpha.11",
                "0.2.3-rc.1",
                "0.2.2",
                "0.2.3-beta.1",
                "0.2.3-preview.1",
                "0.2.3-alpha.2",
            ]
            .map(str::to_owned),
        )
        .unwrap();
        let feed = Feed {
            releases: versions,
            ..Default::default()
        };
        assert_eq!(
            feed.versions(Channel::Alpha)
                .iter()
                .map(ToString::to_string)
                .collect::<Vec<_>>(),
            ["0.2.3-alpha.11", "0.2.3-alpha.2"]
        );
        assert_eq!(feed.versions(Channel::Rc)[0].to_string(), "0.2.3-rc.1");
        assert_eq!(feed.versions(Channel::Stable)[0].to_string(), "0.2.2");
        assert_eq!(feed.versions(Channel::Beta).len(), 1);
        assert_eq!(feed.versions(Channel::Other).len(), 1);
    }

    #[test]
    fn a_recent_manual_check_postpones_the_automatic_check() {
        let feed = Feed {
            checked_at: Some(SystemTime::now() - 2 * CHECK_INTERVAL),
            ..Default::default()
        };
        assert!(feed.check_delay().is_zero());
        let feed = Feed {
            attempted_at: Some(Instant::now()),
            ..feed
        };
        assert!(!feed.check_delay().is_zero());
    }
}
