//! Shared by dshctl and Desktop. Keep this module self-contained under cli/src
//! so the container's CLI-only build uses exactly the same release policy.

use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail, ensure};
use semver::Version;
use serde::Deserialize;
use ureq::{
    Body,
    http::{HeaderMap, Response},
};

const API: &str = "https://api.github.com/repos/BBBOND/DSH-Connect/releases";
// GitHub emits this repository's numeric API path in pagination headers.
const NUMERIC_API: &str = "https://api.github.com/repositories/1482298461/releases";
pub const TAG_PAGE: &str = "https://github.com/BBBOND/DSH-Connect/releases/tag/";
const DOWNLOAD: &str = "https://github.com/BBBOND/DSH-Connect/releases/download";
const API_TIMEOUT: Duration = Duration::from_secs(30);
const MAX_PAGES: usize = 20;
const MAX_PAGE_BYTES: u64 = 10 * 1024 * 1024;
pub const CDN_HOSTS: [&str; 3] = [
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
];

#[derive(Debug, Deserialize)]
struct Entry {
    tag_name: String,
    draft: bool,
    prerelease: bool,
    assets: Vec<Asset>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Asset {
    pub name: String,
    #[serde(rename = "browser_download_url")]
    pub url: String,
}

#[derive(Debug)]
pub struct Release {
    pub tag: String,
    pub version: Version,
    pub assets: Vec<Asset>,
}

impl Release {
    pub fn page(&self) -> String {
        format!("{TAG_PAGE}{}", self.tag)
    }
}

pub fn parse_tag(prefix: &str, tag: &str) -> Option<Version> {
    let raw = match tag {
        "v0.7.0" | "v0.6.18" => &tag[1..],
        _ => tag.strip_prefix(prefix)?,
    };
    let version = Version::parse(raw).ok()?;
    (version.pre.is_empty() && version.build.is_empty()).then_some(version)
}

#[derive(Debug, PartialEq, Eq)]
pub enum AssetError {
    Missing,
    Duplicate,
    Untrusted,
}

// Count by name before validating the URL. A second entry with an invalid
// URL must never turn a duplicate into a valid, apparently unique asset.
pub fn asset_url<'a>(assets: &'a [Asset], tag: &str, name: &str) -> Result<&'a str, AssetError> {
    let mut matches = assets.iter().filter(|asset| asset.name == name);
    let asset = matches.next().ok_or(AssetError::Missing)?;
    if matches.next().is_some() {
        return Err(AssetError::Duplicate);
    }
    if asset.url != format!("{DOWNLOAD}/{tag}/{name}") {
        return Err(AssetError::Untrusted);
    }
    Ok(&asset.url)
}

fn api_agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .https_only(true)
        .user_agent(concat!(
            env!("CARGO_PKG_NAME"),
            "/",
            env!("CARGO_PKG_VERSION")
        ))
        .max_redirects(0)
        .http_status_as_error(false)
        .build()
        .into()
}

// Only page numbers cross the trust boundary. Never send credentials to a
// URL supplied by Link, Location or an asset.
fn api_request(
    agent: &ureq::Agent,
    page: usize,
    token: Option<&str>,
) -> Result<ureq::RequestBuilder<ureq::typestate::WithoutBody>> {
    let mut request = agent
        .get(format!("{API}?per_page=100&page={page}"))
        .header("Accept", "application/vnd.github+json");
    if let Some(token) = token {
        let mut value = ureq::http::HeaderValue::from_str(&format!("Bearer {}", token.trim()))?;
        value.set_sensitive(true);
        request = request.header("Authorization", value);
    }
    Ok(request)
}

pub fn latest(prefix: &str) -> Result<Release> {
    let agent = api_agent();
    let token = ["GH_TOKEN", "GITHUB_TOKEN"]
        .into_iter()
        .filter_map(|name| std::env::var(name).ok())
        .find(|value| !value.trim().is_empty());
    let deadline = Instant::now() + API_TIMEOUT;
    scan(prefix, |page| {
        let remaining = deadline
            .checked_duration_since(Instant::now())
            .context("查询超时")?;
        api_request(&agent, page, token.as_deref())?
            .config()
            .timeout_global(Some(remaining))
            .build()
            .call()
            .context("请求 GitHub Releases 失败")
    })
    .context("无法确认最新稳定版，请稍后重试")
}

fn scan(prefix: &str, mut get: impl FnMut(usize) -> Result<Response<Body>>) -> Result<Release> {
    let mut component = None;
    let mut legacy = None;
    let mut last = None;
    for page in 1..=MAX_PAGES {
        let mut response = get(page)?;
        let status = response.status().as_u16();
        if matches!(status, 403 | 429) {
            let retry = response
                .headers()
                .get("retry-after")
                .and_then(|delay| delay.to_str().ok()?.parse::<u64>().ok());
            if let Some(seconds) = retry {
                bail!("GitHub API 限流 (HTTP {status})，请在 {seconds} 秒后重试");
            }
            bail!("GitHub API 限流或拒绝请求 (HTTP {status})");
        }
        ensure!(status == 200, "GitHub Releases HTTP {status}");
        let more = has_next(response.headers(), page, &mut last)?;
        let body = response
            .body_mut()
            .with_config()
            .limit(MAX_PAGE_BYTES)
            .read_to_vec()?;
        let entries: Vec<Entry> =
            serde_json::from_slice(&body).context("解析 GitHub Releases JSON")?;
        for entry in entries {
            if entry.draft || entry.prerelease {
                continue;
            }
            let Some(version) = parse_tag(prefix, &entry.tag_name) else {
                continue;
            };
            let best = if entry.tag_name.starts_with(prefix) {
                &mut component
            } else {
                &mut legacy
            };
            if best
                .as_ref()
                .is_none_or(|current: &Release| current.version < version)
            {
                *best = Some(Release {
                    tag: entry.tag_name,
                    version,
                    assets: entry.assets,
                });
            }
        }
        if !more {
            return component.or(legacy).context("未找到该组件的稳定版");
        }
    }
    bail!("GitHub Releases 分页超过 {MAX_PAGES} 页")
}

// Accept only GitHub's numbered release-list links. Require consecutive
// pages, including any pages promised by an earlier rel="last".
fn has_next(headers: &HeaderMap, page: usize, last: &mut Option<usize>) -> Result<bool> {
    let mut next = false;
    for value in headers.get_all("link") {
        for link in value.to_str()?.split(',') {
            let (target, rel) = link.trim().split_once(';').context("无效的 GitHub Link")?;
            let url = target
                .trim()
                .strip_prefix('<')
                .and_then(|s| s.strip_suffix('>'))
                .context("无效的 GitHub Link URL")?;
            let (endpoint, query) = url.split_once('?').context("GitHub Link 缺少分页参数")?;
            ensure!(
                matches!(endpoint, API | NUMERIC_API),
                "不可信的 GitHub Link"
            );
            let raw = query
                .strip_prefix("per_page=100&page=")
                .or_else(|| query.strip_prefix("page=")?.strip_suffix("&per_page=100"))
                .context("无效的 GitHub Link 分页参数")?;
            ensure!(!raw.starts_with(['+', '0']), "无效的分页页码");
            let number = raw.parse::<usize>().context("无效的分页页码")?;
            match rel.trim() {
                "rel=\"next\"" if !next && number == page + 1 => next = true,
                "rel=\"prev\"" if number == page - 1 => {}
                "rel=\"first\"" if number == 1 && page > 1 => {}
                "rel=\"last\"" if number >= page && last.is_none_or(|n| n == number) => {
                    *last = Some(number);
                }
                _ => bail!("GitHub Link 关系无效或页码不连续"),
            }
        }
    }
    if let Some(end) = *last {
        ensure!(next == (page < end), "GitHub Releases 分页不完整");
    }
    Ok(next)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn entry(tag: &str) -> Value {
        json!({"tag_name": tag, "draft": false, "prerelease": false, "assets": []})
    }

    fn page(entries: Value, links: &[&str]) -> Response<Body> {
        let mut response = Response::builder();
        for link in links {
            response = response.header("Link", *link);
        }
        response
            .body(Body::builder().data(entries.to_string()))
            .unwrap()
    }

    // Same API response exercised through both apps' status/installer logic.
    pub fn fixture(prefix: &str) -> Release {
        let releases = include_str!("../tests/fixtures/component-releases.json");
        scan(prefix, |n| {
            assert_eq!(n, 1);
            Ok(page(serde_json::from_str(releases)?, &[]))
        })
        .unwrap()
    }

    #[test]
    fn api_credentials_are_optional_and_pinned_to_the_repository() {
        let agent = api_agent();
        assert_eq!(agent.config().max_redirects(), 0);
        assert!(agent.config().https_only());
        let anonymous = api_request(&agent, 1, None).unwrap();
        assert!(
            !anonymous
                .headers_ref()
                .unwrap()
                .contains_key("authorization")
        );
        let request = api_request(&agent, 2, Some(" test-token ")).unwrap();
        assert_eq!(
            request.uri_ref().unwrap().to_string(),
            format!("{API}?per_page=100&page=2")
        );
        let auth = &request.headers_ref().unwrap()["authorization"];
        assert_eq!(auth, "Bearer test-token");
        assert!(auth.is_sensitive());
    }

    #[test]
    fn follows_github_links_and_takes_each_components_maximum_across_all_pages() {
        let replay = |n| {
            Ok(match n {
                1 => page(
                    json!([
                        entry("v0.7.0"),
                        entry("cli-v1.9.9"),
                        entry("desktop-v2.9.0")
                    ]),
                    &[
                        r#"<https://api.github.com/repositories/1482298461/releases?per_page=100&page=2>; rel="next", <https://api.github.com/repositories/1482298461/releases?per_page=100&page=3>; rel="last""#,
                    ],
                ),
                2 => page(
                    json!([
                        entry("cli-v1.10.0"),
                        entry("ios-v20.0.0"),
                        entry("cli-v1.0.0")
                    ]),
                    &[
                        r#"<https://api.github.com/repositories/1482298461/releases?per_page=100&page=1>; rel="prev", <https://api.github.com/repos/BBBOND/DSH-Connect/releases?page=3&per_page=100>; rel="next""#,
                        r#"<https://api.github.com/repositories/1482298461/releases?per_page=100&page=3>; rel="last", <https://api.github.com/repositories/1482298461/releases?per_page=100&page=1>; rel="first""#,
                    ],
                ),
                3 => page(
                    json!([
                        entry("cli-v1.8.0"),
                        entry("desktop-v2.11.0"),
                        entry("android-v9.0.0")
                    ]),
                    &[
                        r#"<https://api.github.com/repositories/1482298461/releases?per_page=100&page=2>; rel="prev", <https://api.github.com/repositories/1482298461/releases?per_page=100&page=1>; rel="first""#,
                    ],
                ),
                _ => panic!("unexpected page {n}"),
            })
        };
        assert_eq!(scan("cli-v", replay).unwrap().tag, "cli-v1.10.0");
        assert_eq!(scan("desktop-v", replay).unwrap().tag, "desktop-v2.11.0");
    }

    #[test]
    fn ignores_drafts_prereleases_unrecognized_legacy_tags_and_noncanonical_versions() {
        for prefix in ["cli-v", "desktop-v"] {
            let mut draft = entry(&format!("{prefix}8.0.0"));
            draft["draft"] = json!(true);
            let mut pre = entry(&format!("{prefix}9.0.0"));
            pre["prerelease"] = json!(true);
            let mut entries = vec![
                draft,
                pre,
                entry("v1.0.0"),
                entry("0.7.0"),
                entry("CLI-v9.0.0"),
            ];
            for suffix in [
                "9.0.0-rc.1",
                "9.0.0-beta",
                "9.0.0+build",
                "09.0.0",
                "9.0",
                "9.0.0 ",
                "v9.0.0",
            ] {
                entries.push(entry(&format!("{prefix}{suffix}")));
            }
            assert!(scan(prefix, |_| Ok(page(json!(entries), &[]))).is_err());
            for tag in ["v0.6.18", "v0.7.0"] {
                entries.push(entry(tag));
                let selected = scan(prefix, |_| Ok(page(json!(entries), &[]))).unwrap();
                assert_eq!(selected.tag, tag);
                assert_eq!(selected.version.to_string(), &tag[1..]);
                assert_eq!(selected.page(), format!("{TAG_PAGE}{tag}"));
            }
            // A component tag always wins, even below the migration version.
            let selected = scan(prefix, |n| {
                Ok(if n == 1 {
                    page(json!(entries), &[NEXT])
                } else {
                    page(json!([entry(&format!("{prefix}0.1.0"))]), &[])
                })
            })
            .unwrap();
            assert_eq!(selected.tag, format!("{prefix}0.1.0"));
        }
    }

    const NEXT: &str = r#"<https://api.github.com/repos/BBBOND/DSH-Connect/releases?per_page=100&page=2>; rel="next""#;

    #[test]
    fn failed_page_never_returns_an_earlier_component_or_legacy_result() {
        for tag in ["v0.6.18", "v0.7.0", "cli-v2.0.0"] {
            for status in [206, 301, 302, 304, 403, 404, 429, 500] {
                let err = scan("cli-v", |n| {
                    if n == 1 {
                        return Ok(page(json!([entry(tag)]), &[NEXT]));
                    }
                    Ok(Response::builder()
                        .status(status)
                        .header("Location", "https://evil.example/")
                        .header("Retry-After", "90")
                        .body(Body::builder().data("[]"))?)
                })
                .unwrap_err()
                .to_string();
                assert!(err.contains(&status.to_string()), "{err}");
                if matches!(status, 403 | 429) {
                    assert!(err.contains("90"), "{err}");
                }
            }
            for bad in ["[", "{}", r#"[{"tag_name":"v0.7.0"}]"#] {
                assert!(
                    scan("cli-v", |n| {
                        if n == 1 {
                            return Ok(page(json!([entry(tag)]), &[NEXT]));
                        }
                        Ok(Response::new(Body::builder().data(bad)))
                    })
                    .is_err()
                );
            }
            assert!(
                scan("cli-v", |n| {
                    if n == 1 {
                        return Ok(page(json!([entry(tag)]), &[NEXT]));
                    }
                    bail!("timeout")
                })
                .is_err()
            );
        }
    }

    #[test]
    fn rejects_unsafe_malformed_or_incomplete_pagination() {
        for link in [
            NEXT.replace("https:", "http:"),
            NEXT.replace("api.github.com", "api.github.com.evil.example"),
            NEXT.replace("api.github.com", "user@api.github.com"),
            NEXT.replace("api.github.com", "api.github.com:444"),
            NEXT.replace("BBBOND", "other"),
            NEXT.replace(API, "https://api.github.com/repositories/1/releases"),
            NEXT.replace("releases?", "releases/latest?"),
            NEXT.replace("page=2", "page=1"),
            NEXT.replace("page=2", "page=3"),
            NEXT.replace("page=2", "page=2#fragment"),
            NEXT.replace("page=2", "page=2&page=2"),
            NEXT.replace("per_page=100", "per_page=1"),
            NEXT.replace("rel=", "bad="),
            NEXT.replace("next", "last"),
            format!("{NEXT}, {NEXT}"),
            format!("{NEXT}, broken"),
            String::new(),
        ] {
            let result = scan("cli-v", |n| {
                assert_eq!(n, 1, "followed {link}");
                Ok(page(json!([entry("v0.7.0")]), &[&link]))
            });
            assert!(result.is_err(), "accepted {link}");
        }
        let last = NEXT.replace("page=2", "page=3").replace("next", "last");
        assert!(
            scan("cli-v", |n| Ok(if n == 1 {
                page(json!([entry("v0.7.0")]), &[NEXT, &last])
            } else {
                page(json!([entry("cli-v0.7.0")]), &[])
            }))
            .is_err()
        );
    }

    #[test]
    fn pagination_loop_and_budget_are_errors() {
        assert!(scan("desktop-v", |_| Ok(page(json!([entry("v0.7.0")]), &[NEXT]))).is_err());
        let mut requests = 0;
        let result = scan("desktop-v", |n| {
            requests += 1;
            let link = NEXT.replace("page=2", &format!("page={}", n + 1));
            Ok(page(json!([entry("desktop-v0.8.0")]), &[&link]))
        });
        assert!(result.is_err());
        assert_eq!(requests, MAX_PAGES);
    }

    #[test]
    fn assets_must_match_the_exact_repo_tag_and_file() {
        let mut release = fixture("cli-v");
        let asset = &mut release.assets[0];
        let url = asset.url.clone();
        let name = asset.name.clone();
        for wrong in [
            url.replace("https:", "http:"),
            url.replace("github.com", "github.com.evil.example"),
            url.replace("github.com", "user@github.com"),
            url.replace("BBBOND", "another-owner"),
            url.replace("DSH-Connect/", "other/"),
            url.replace("cli-v", "desktop-v"),
            url.replace("cli-v", "v"),
            url.replace("macos-universal", "linux-x86_64"),
            format!("{url}.sha256"),
            format!("{url}?query"),
            format!("{url}#fragment"),
        ] {
            release.assets[0].url = wrong;
            assert_eq!(
                asset_url(&release.assets, &release.tag, &name),
                Err(AssetError::Untrusted)
            );
        }
        release.assets.push(Asset {
            name: name.clone(),
            url,
        });
        assert_eq!(
            asset_url(&release.assets, &release.tag, &name),
            Err(AssetError::Duplicate)
        );
    }
}
