//! macOS / Linux 应用内更新的下载、校验与安装器交接逻辑。
//!
//! - 资产选择与校验规则是纯函数，便于用发行样本和异常 fixture 单测。
//! - 下载使用独立受限客户端：只接受 HTTPS、固定仓库的 GitHub 资产路径与白名单
//!   CDN 主机，限制大小/耗时/跳转次数，不携带任何工作区凭据或 Cookie。
//! - macOS 手工路径：用户确认后只读挂载 DMG 到私有挂载点，校验镜像内唯一的
//!   `.app`、签名身份、Gatekeeper、架构与版本，打开 Finder 后由桌面端退出。
//!   Finder 成功打开后保持挂载，由用户复制完成后自行推出；失败时只清理本次
//!   挂载并按设备标识卸载。

use std::{
    fs::{self, File},
    io::{Read, Write},
    os::unix::fs::{MetadataExt, PermissionsExt},
    path::{Path, PathBuf},
    sync::{
        Mutex,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use url::Url;

use crate::locale::config_dir;

pub const APP_BUNDLE_ID: &str = "com.bbbond.dsh-desktop";
pub const EXPECTED_APP_NAME: &str = "DSH Connect.app";
pub const EXPECTED_EXECUTABLE: &str = "dsh-desktop";
pub const EXPECTED_CLI: &str = "dshctl";
pub const REPO_OWNER_REPO: &str = "BBBOND/DSH-Connect";

/// 下载体积上限（DMG）。校验文件另有限制。
pub const MAX_DMG_BYTES: u64 = 512 * 1024 * 1024;
pub const MAX_CHECKSUM_BYTES: u64 = 4096;
pub const MAX_REDIRECTS: usize = 6;
pub const CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
pub const RESPONSE_TIMEOUT: Duration = Duration::from_secs(30);
pub const READ_TIMEOUT: Duration = Duration::from_secs(30);
pub const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(15 * 60);
pub const CHECKSUM_TIMEOUT: Duration = Duration::from_secs(30);
pub const CANDIDATE_TTL: Duration = Duration::from_secs(24 * 60 * 60);

const ALLOWED_ASSET_HOSTS: [&str; 4] = [
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
];
const PENDING_FILE: &str = "pending-update.json";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReleaseAssetCandidate {
    pub version: String,
    pub tag: String,
    pub asset_name: String,
    pub checksum_name: String,
    pub download_url: String,
    pub checksum_url: String,
    /// `universal`、`arm64` 或 `x86_64`
    pub arch: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Candidate {
    pub asset: ReleaseAssetCandidate,
    pub release_url: String,
    pub path: PathBuf,
    pub sha256: String,
}

impl Candidate {
    pub fn version(&self) -> &str {
        &self.asset.version
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ManualReason {
    Linux,
    UnsupportedPlatform,
    Prerelease,
    InvalidVersion,
    UntrustedReleaseUrl,
    VersionMismatch,
    MissingAsset,
    MissingChecksum,
    DuplicateAsset,
    InvalidAssetName,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum InstallerPlan {
    /// 应用内下载、校验后交给安装器。
    Candidate(ReleaseAssetCandidate),
    /// 只保留可信发布说明与手工安装指引。
    Manual(ManualReason),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InstallErrorKind {
    Cancelled,
    Network,
    Timeout,
    Http,
    TooLarge,
    Checksum,
    Redirect,
    DiskFull,
    Io,
    Mount,
    BundleIdentity,
    Signature,
    Gatekeeper,
    Finder,
    #[allow(dead_code)]
    Unsupported,
    Internal,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct InstallError {
    pub kind: InstallErrorKind,
    pub detail: String,
}

impl InstallError {
    pub fn new(kind: InstallErrorKind, detail: impl Into<String>) -> Self {
        Self {
            kind,
            detail: detail.into(),
        }
    }
}

impl std::fmt::Display for InstallError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.detail)
    }
}

impl std::error::Error for InstallError {}

fn cancelled() -> InstallError {
    InstallError::new(InstallErrorKind::Cancelled, "download cancelled")
}

fn check_cancel(cancel: &AtomicBool) -> Result<(), InstallError> {
    if cancel.load(Ordering::Relaxed) {
        Err(cancelled())
    } else {
        Ok(())
    }
}

fn io_error(error: std::io::Error, context: &str) -> InstallError {
    if error.raw_os_error() == Some(28) || error.to_string().to_lowercase().contains("no space") {
        InstallError::new(InstallErrorKind::DiskFull, format!("{context}: no space left"))
    } else {
        InstallError::new(
            InstallErrorKind::Io,
            format!("{context}: {}", error.kind()),
        )
    }
}

pub fn host_arch() -> &'static str {
    match std::env::consts::ARCH {
        "aarch64" => "arm64",
        "x86_64" => "x86_64",
        _ => "unknown",
    }
}

pub fn parse_release_tag(raw: &str) -> Option<String> {
    let url = Url::parse(raw).ok()?;
    if url.scheme() != "https"
        || url.host_str() != Some("github.com")
        || !matches!(url.port(), None | Some(443))
        || !url.username().is_empty()
        || url.password().is_some()
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return None;
    }
    let tag = url.path().strip_prefix("/BBBOND/DSH-Connect/releases/tag/")?;
    if tag.is_empty()
        || tag.contains('/')
        || tag == "."
        || tag == ".."
        || !tag
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'+' | b'-'))
    {
        return None;
    }
    Some(tag.to_owned())
}

fn parse_version(raw: &str) -> Option<semver::Version> {
    let raw = raw.trim();
    let raw = raw.strip_prefix(['v', 'V']).unwrap_or(raw);
    semver::Version::parse(raw).ok()
}

fn stable_version(raw: &str) -> Result<semver::Version, ManualReason> {
    let version = parse_version(raw).ok_or(ManualReason::InvalidVersion)?;
    if !version.pre.is_empty() {
        return Err(ManualReason::Prerelease);
    }
    if !version.build.is_empty() {
        return Err(ManualReason::InvalidVersion);
    }
    Ok(version)
}

fn safe_asset_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 128
        && !name.contains('/')
        && !name.contains('\\')
        && name != "."
        && name != ".."
        && name
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-'))
}

fn count_asset(assets: &[String], name: &str) -> usize {
    assets.iter().filter(|asset| asset.as_str() == name).count()
}

/// 按固定仓库、稳定版与平台/架构规则选择 macOS 安装包。
///
/// 优先 Universal；只有 Universal 完全不存在时才允许回退到当前架构的精确命名。
/// APK/DMG 都必须有同名 `.sha256`，缺失、重复或名称异常都退回手工说明。
pub fn select_macos_asset(
    release_url: &str,
    latest: &str,
    assets: &[String],
    arch: &str,
) -> Result<ReleaseAssetCandidate, ManualReason> {
    if arch != "arm64" && arch != "x86_64" {
        return Err(ManualReason::UnsupportedPlatform);
    }
    let tag = parse_release_tag(release_url).ok_or(ManualReason::UntrustedReleaseUrl)?;
    let version = stable_version(latest)?;
    let tag_version = parse_version(&tag).ok_or(ManualReason::UntrustedReleaseUrl)?;
    if tag_version != version {
        return Err(ManualReason::VersionMismatch);
    }
    let version_text = version.to_string();
    let universal = format!("DSH-Connect-{version_text}-macos-universal.dmg");
    let arch_name = format!("DSH-Connect-{version_text}-macos-{arch}.dmg");
    let (asset_name, kind) = if count_asset(assets, &universal) > 0 {
        (universal, "universal")
    } else if count_asset(assets, &arch_name) > 0 {
        (arch_name, arch)
    } else {
        return Err(ManualReason::MissingAsset);
    };
    if !safe_asset_name(&asset_name) {
        return Err(ManualReason::InvalidAssetName);
    }
    if count_asset(assets, &asset_name) != 1 {
        return Err(ManualReason::DuplicateAsset);
    }
    let checksum_name = format!("{asset_name}.sha256");
    match count_asset(assets, &checksum_name) {
        0 => return Err(ManualReason::MissingChecksum),
        1 => {}
        _ => return Err(ManualReason::DuplicateAsset),
    }
    let download_url = format!(
        "https://github.com/{REPO_OWNER_REPO}/releases/download/{tag}/{asset_name}"
    );
    let checksum_url = format!("{download_url}.sha256");
    Ok(ReleaseAssetCandidate {
        version: version_text,
        tag,
        asset_name,
        checksum_name,
        download_url,
        checksum_url,
        arch: kind.to_owned(),
    })
}

pub fn plan_for_platform(
    platform: &str,
    arch: &str,
    release_url: &str,
    latest: &str,
    assets: &[String],
) -> InstallerPlan {
    match platform {
        "macos" => match select_macos_asset(release_url, latest, assets, arch) {
            Ok(candidate) => InstallerPlan::Candidate(candidate),
            Err(reason) => InstallerPlan::Manual(reason),
        },
        "linux" => InstallerPlan::Manual(ManualReason::Linux),
        _ => InstallerPlan::Manual(ManualReason::UnsupportedPlatform),
    }
}

pub fn plan_for_current_platform(release_url: &str, latest: &str, assets: &[String]) -> InstallerPlan {
    let platform = if cfg!(target_os = "macos") {
        "macos"
    } else if cfg!(target_os = "linux") {
        "linux"
    } else {
        "other"
    };
    plan_for_platform(platform, host_arch(), release_url, latest, assets)
}

/// 解析 `<sha256>  <文件名>` 形式的校验文件，并确认它描述的就是预期资产。
pub fn parse_checksum_file(text: &str, expected_name: &str) -> Result<String, InstallError> {
    let line = text
        .lines()
        .find(|line| !line.trim().is_empty())
        .ok_or_else(|| InstallError::new(InstallErrorKind::Checksum, "checksum file is empty"))?;
    let mut fields = line.split_whitespace();
    let digest = fields
        .next()
        .ok_or_else(|| InstallError::new(InstallErrorKind::Checksum, "checksum digest is missing"))?;
    if digest.len() != 64 || !digest.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err(InstallError::new(
            InstallErrorKind::Checksum,
            "checksum file has an invalid SHA-256 digest",
        ));
    }
    let listed = fields
        .next()
        .ok_or_else(|| InstallError::new(InstallErrorKind::Checksum, "checksum file has no file name"))?;
    if fields.next().is_some() {
        return Err(InstallError::new(
            InstallErrorKind::Checksum,
            "checksum file format is invalid",
        ));
    }
    let listed = listed.strip_prefix('*').unwrap_or(listed);
    if Path::new(listed).file_name().and_then(|name| name.to_str()) != Some(expected_name) {
        return Err(InstallError::new(
            InstallErrorKind::Checksum,
            format!("checksum file describes {listed}, expected {expected_name}"),
        ));
    }
    Ok(digest.to_ascii_lowercase())
}

fn check_https_origin(url: &Url) -> Result<(), InstallError> {
    if url.scheme() != "https" {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download URL must use HTTPS",
        ));
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download URL must not contain embedded credentials",
        ));
    }
    if !matches!(url.port(), None | Some(443)) {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download URL uses an unexpected port",
        ));
    }
    Ok(())
}

fn expected_asset_path(candidate: &ReleaseAssetCandidate, checksum: bool) -> String {
    let name = if checksum {
        &candidate.checksum_name
    } else {
        &candidate.asset_name
    };
    format!(
        "/{REPO_OWNER_REPO}/releases/download/{}/{}",
        candidate.tag, name
    )
}

/// 校验下载起始地址：必须是固定仓库、固定 tag 与精确资产名。
pub fn validate_download_initial(
    url: &Url,
    candidate: &ReleaseAssetCandidate,
    checksum: bool,
) -> Result<(), InstallError> {
    check_https_origin(url)?;
    if url.host_str() != Some("github.com") {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download does not start on github.com",
        ));
    }
    if url.query().is_some() || url.fragment().is_some() {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download URL must not carry query or fragment",
        ));
    }
    let expected = expected_asset_path(candidate, checksum);
    if url.path() != expected {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download URL does not match the pinned release asset",
        ));
    }
    Ok(())
}

/// 校验一次跳转目标：只允许白名单主机、HTTPS、默认端口；GitHub 主站必须停留在
/// 固定资产路径，CDN 主机可携带签名查询串（但不得记录到日志）。
pub fn validate_download_hop(
    target: &Url,
    candidate: &ReleaseAssetCandidate,
    checksum: bool,
) -> Result<(), InstallError> {
    check_https_origin(target)?;
    if target.fragment().is_some() {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download redirect must not carry a fragment",
        ));
    }
    let Some(host) = target.host_str() else {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download redirect has no host",
        ));
    };
    if !ALLOWED_ASSET_HOSTS.contains(&host) {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download redirect targets an untrusted host",
        ));
    }
    if host == "github.com" {
        if target.query().is_some() {
            return Err(InstallError::new(
                InstallErrorKind::Redirect,
                "GitHub download redirect must not add a query",
            ));
        }
        let expected = expected_asset_path(candidate, checksum);
        if target.path() != expected {
            return Err(InstallError::new(
                InstallErrorKind::Redirect,
                "GitHub download redirect left the pinned asset path",
            ));
        }
    } else if target.path().is_empty() || target.path() == "/" {
        return Err(InstallError::new(
            InstallErrorKind::Redirect,
            "download redirect has no asset path",
        ));
    }
    Ok(())
}

fn download_agent(timeout: Duration) -> ureq::Agent {
    ureq::Agent::config_builder()
        .user_agent(concat!("DSH-Connect-Desktop/", env!("CARGO_PKG_VERSION")))
        .timeout_connect(Some(CONNECT_TIMEOUT))
        .timeout_recv_response(Some(RESPONSE_TIMEOUT))
        .timeout_per_read(Some(READ_TIMEOUT))
        .timeout_global(Some(timeout))
        .max_redirects(0)
        .http_status_as_error(false)
        .build()
        .into()
}

fn request_error(error: ureq::Error) -> InstallError {
    match error {
        ureq::Error::StatusCode(status) => {
            InstallError::new(InstallErrorKind::Http, format!("HTTP {status}"))
        }
        ureq::Error::Timeout(_) => {
            InstallError::new(InstallErrorKind::Timeout, "request timed out")
        }
        ureq::Error::HostNotFound => {
            InstallError::new(InstallErrorKind::Network, "cannot resolve host")
        }
        ureq::Error::Tls(_) => {
            InstallError::new(InstallErrorKind::Network, "TLS handshake failed")
        }
        ureq::Error::Io(error) => io_error(error, "network read"),
        _ => InstallError::new(InstallErrorKind::Network, "network request failed"),
    }
}

/// 打开受限下载流并把响应体交给 `consume`。每一跳都重新校验 URL，永不转发凭据。
fn with_restricted_response<T>(
    agent: &ureq::Agent,
    candidate: &ReleaseAssetCandidate,
    checksum: bool,
    accept: &str,
    cancel: &AtomicBool,
    deadline: Instant,
    consume: impl FnOnce(&mut dyn Read, Option<u64>) -> Result<T, InstallError>,
) -> Result<T, InstallError> {
    let initial = Url::parse(if checksum {
        &candidate.checksum_url
    } else {
        &candidate.download_url
    })
    .map_err(|_| InstallError::new(InstallErrorKind::Internal, "invalid expected asset URL"))?;
    validate_download_initial(&initial, candidate, checksum)?;
    let mut current = initial.clone();
    for hop in 0..=MAX_REDIRECTS {
        check_cancel(cancel)?;
        if Instant::now() >= deadline {
            return Err(InstallError::new(
                InstallErrorKind::Timeout,
                "download timed out",
            ));
        }
        let mut response = agent
            .get(current.as_str())
            .header("Accept", accept)
            .call()
            .map_err(request_error)?;
        let status = response.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            if hop == MAX_REDIRECTS {
                return Err(InstallError::new(
                    InstallErrorKind::Redirect,
                    "too many download redirects",
                ));
            }
            let location = response
                .headers()
                .get("location")
                .and_then(|value| value.to_str().ok())
                .ok_or_else(|| {
                    InstallError::new(InstallErrorKind::Redirect, "redirect has no Location header")
                })?;
            let next = current.join(location).map_err(|_| {
                InstallError::new(InstallErrorKind::Redirect, "redirect location is invalid")
            })?;
            validate_download_hop(&next, candidate, checksum)?;
            current = next;
            continue;
        }
        if status == 404 {
            return Err(InstallError::new(
                InstallErrorKind::Http,
                "release asset is unavailable (HTTP 404)",
            ));
        }
        if status != 200 {
            return Err(InstallError::new(
                InstallErrorKind::Http,
                format!("HTTP {status}"),
            ));
        }
        let content_length = response
            .headers()
            .get("content-length")
            .and_then(|value| value.to_str().ok())
            .and_then(|value| value.trim().parse::<u64>().ok());
        let mut reader = response.body_mut().as_reader();
        return consume(&mut reader, content_length);
    }
    Err(InstallError::new(
        InstallErrorKind::Redirect,
        "too many download redirects",
    ))
}

fn read_limited(
    reader: &mut dyn Read,
    limit: u64,
    cancel: &AtomicBool,
    deadline: Instant,
) -> Result<Vec<u8>, InstallError> {
    let mut data = Vec::new();
    let mut buffer = [0u8; 4096];
    loop {
        check_cancel(cancel)?;
        if Instant::now() >= deadline {
            return Err(InstallError::new(
                InstallErrorKind::Timeout,
                "download timed out",
            ));
        }
        let read = reader
            .read(&mut buffer)
            .map_err(|error| io_error(error, "read checksum"))?;
        if read == 0 {
            break;
        }
        if data.len() as u64 + read as u64 > limit {
            return Err(InstallError::new(
                InstallErrorKind::TooLarge,
                "checksum response exceeds the size limit",
            ));
        }
        data.extend_from_slice(&buffer[..read]);
    }
    Ok(data)
}

pub fn updates_dir() -> anyhow::Result<PathBuf> {
    Ok(config_dir()?.join("updates"))
}

fn ensure_updates_dir() -> Result<PathBuf, InstallError> {
    let dir = updates_dir().map_err(|error| {
        InstallError::new(
            InstallErrorKind::Io,
            format!("locate updates directory: {error:#}"),
        )
    })?;
    fs::create_dir_all(&dir).map_err(|error| io_error(error, "create updates directory"))?;
    fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))
        .map_err(|error| io_error(error, "restrict updates directory"))?;
    Ok(dir)
}

#[derive(Default)]
pub struct DownloadState {
    pub downloaded: u64,
    pub total: Option<u64>,
    pub finished: Option<Result<Candidate, InstallError>>,
}

pub fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        write!(output, "{byte:02x}").expect("write to String");
    }
    output
}

/// 下载校验文件与 DMG，验证 SHA-256 后在应用私有目录封存候选并登记待安装记录。
pub fn download_candidate(
    candidate: &ReleaseAssetCandidate,
    release_url: &str,
    state: &Mutex<DownloadState>,
    cancel: &AtomicBool,
) -> Result<Candidate, InstallError> {
    let updates = ensure_updates_dir()?;
    cleanup_stale(&updates);
    let agent = download_agent(CHECKSUM_TIMEOUT);
    let deadline = Instant::now() + CHECKSUM_TIMEOUT;
    let checksum_text = with_restricted_response(
        &agent,
        candidate,
        true,
        "text/plain",
        cancel,
        deadline,
        |reader, _| {
            let data = read_limited(reader, MAX_CHECKSUM_BYTES, cancel, deadline)?;
            String::from_utf8(data).map_err(|_| {
                InstallError::new(InstallErrorKind::Checksum, "checksum file is not UTF-8")
            })
        },
    )?;
    let expected = parse_checksum_file(&checksum_text, &candidate.asset_name)?;

    let agent = download_agent(DOWNLOAD_TIMEOUT);
    let deadline = Instant::now() + DOWNLOAD_TIMEOUT;
    let mut temp = tempfile::Builder::new()
        .prefix(".dsh-update-")
        .tempfile_in(&updates)
        .map_err(|error| io_error(error, "create temporary download file"))?;
    let actual = with_restricted_response(
        &agent,
        candidate,
        false,
        "application/octet-stream",
        cancel,
        deadline,
        |reader, content_length| {
            if content_length.is_some_and(|size| size > MAX_DMG_BYTES) {
                return Err(InstallError::new(
                    InstallErrorKind::TooLarge,
                    "installer exceeds the size limit",
                ));
            }
            if let Ok(mut guard) = state.lock() {
                guard.total = content_length;
            }
            let mut hasher = Sha256::new();
            let mut buffer = [0u8; 64 * 1024];
            let mut received = 0u64;
            loop {
                check_cancel(cancel)?;
                if Instant::now() >= deadline {
                    return Err(InstallError::new(
                        InstallErrorKind::Timeout,
                        "download timed out",
                    ));
                }
                let read = reader
                    .read(&mut buffer)
                    .map_err(|error| io_error(error, "read installer"))?;
                if read == 0 {
                    break;
                }
                received += read as u64;
                if received > MAX_DMG_BYTES {
                    return Err(InstallError::new(
                        InstallErrorKind::TooLarge,
                        "installer exceeds the size limit",
                    ));
                }
                hasher.update(&buffer[..read]);
                temp.write_all(&buffer[..read])
                    .map_err(|error| io_error(error, "write installer"))?;
                if let Ok(mut guard) = state.lock() {
                    guard.downloaded = received;
                }
            }
            temp.flush()
                .map_err(|error| io_error(error, "flush installer"))?;
            temp.as_file()
                .sync_all()
                .map_err(|error| io_error(error, "sync installer"))?;
            Ok(hex(&hasher.finalize()))
        },
    )?;
    check_cancel(cancel)?;
    if actual != expected {
        return Err(InstallError::new(
            InstallErrorKind::Checksum,
            format!("SHA-256 mismatch: expected {expected}, got {actual}"),
        ));
    }
    let final_path = updates.join(&candidate.asset_name);
    temp.persist(&final_path)
        .map_err(|error| io_error(error.error, "save verified installer"))?;
    if let Ok(dir) = File::open(&updates) {
        let _ = dir.sync_all();
    }
    let saved = Candidate {
        asset: candidate.clone(),
        release_url: release_url.to_owned(),
        path: final_path.clone(),
        sha256: expected,
    };
    if let Err(error) = write_pending(&updates, &saved) {
        let _ = fs::remove_file(&final_path);
        return Err(error);
    }
    Ok(saved)
}

#[derive(Serialize, Deserialize)]
struct PendingRecord {
    version: String,
    tag: String,
    asset_name: String,
    checksum_name: String,
    download_url: String,
    checksum_url: String,
    arch: String,
    sha256: String,
    path: PathBuf,
    release_url: String,
    created_at: u64,
}

fn now_epoch() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

fn write_pending(updates: &Path, candidate: &Candidate) -> Result<(), InstallError> {
    let record = PendingRecord {
        version: candidate.asset.version.clone(),
        tag: candidate.asset.tag.clone(),
        asset_name: candidate.asset.asset_name.clone(),
        checksum_name: candidate.asset.checksum_name.clone(),
        download_url: candidate.asset.download_url.clone(),
        checksum_url: candidate.asset.checksum_url.clone(),
        arch: candidate.asset.arch.clone(),
        sha256: candidate.sha256.clone(),
        path: candidate.path.clone(),
        release_url: candidate.release_url.clone(),
        created_at: now_epoch(),
    };
    let mut file = tempfile::NamedTempFile::new_in(updates)
        .map_err(|error| io_error(error, "create pending record"))?;
    serde_json::to_writer(file.as_file_mut(), &record)
        .map_err(|error| InstallError::new(InstallErrorKind::Io, format!("write pending record: {error}")))?;
    file.write_all(b"\n")
        .map_err(|error| io_error(error, "write pending record"))?;
    file.as_file()
        .sync_all()
        .map_err(|error| io_error(error, "sync pending record"))?;
    file.persist(updates.join(PENDING_FILE))
        .map_err(|error| io_error(error.error, "save pending record"))?;
    Ok(())
}

fn path_inside(dir: &Path, path: &Path) -> bool {
    let Ok(dir) = fs::canonicalize(dir) else {
        return false;
    };
    let Ok(path) = fs::canonicalize(path) else {
        return false;
    };
    path.parent() == Some(dir.as_path())
}

/// 启动或回前台时对账待安装记录：清理过期临时文件和已被当前版本取代的候选。
pub fn load_pending(current_version: &str) -> Option<Candidate> {
    let dir = updates_dir().ok()?;
    if !dir.is_dir() {
        return None;
    }
    cleanup_stale(&dir);
    let text = fs::read_to_string(dir.join(PENDING_FILE)).ok()?;
    let record: PendingRecord = serde_json::from_str(&text).ok()?;
    let record_version = parse_version(&record.version)?;
    let current = parse_version(current_version);
    let superseded = current.is_some_and(|current| record_version <= current);
    let expired = now_epoch().saturating_sub(record.created_at) > CANDIDATE_TTL.as_secs();
    let valid_path = path_inside(&dir, &record.path)
        && record.path.file_name().and_then(|name| name.to_str()) == Some(record.asset_name.as_str())
        && safe_asset_name(&record.asset_name)
        && record.path.metadata().is_ok_and(|meta| meta.is_file() && meta.len() > 0);
    if superseded || expired || !valid_path {
        let _ = fs::remove_file(&record.path);
        let _ = fs::remove_file(dir.join(PENDING_FILE));
        return None;
    }
    Some(Candidate {
        asset: ReleaseAssetCandidate {
            version: record.version,
            tag: record.tag,
            asset_name: record.asset_name,
            checksum_name: record.checksum_name,
            download_url: record.download_url,
            checksum_url: record.checksum_url,
            arch: record.arch,
        },
        release_url: record.release_url,
        path: record.path,
        sha256: record.sha256,
    })
}

pub fn discard_candidate(candidate: &Candidate) {
    let _ = fs::remove_file(&candidate.path);
    if let Ok(dir) = updates_dir() {
        let pending = dir.join(PENDING_FILE);
        if let Ok(text) = fs::read_to_string(&pending)
            && serde_json::from_str::<PendingRecord>(&text)
                .is_ok_and(|record| record.path == candidate.path)
        {
            let _ = fs::remove_file(pending);
        }
    }
}

/// 清理超过保留期的临时下载文件、待安装记录与候选。不触碰正在挂载的目录。
pub fn cleanup_stale(updates: &Path) {
    let Ok(entries) = fs::read_dir(updates) else {
        return;
    };
    let now = SystemTime::now();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let path = entry.path();
        let metadata = match entry.metadata() {
            Ok(metadata) => metadata,
            Err(_) => continue,
        };
        if !metadata.is_file() {
            continue;
        }
        let age = metadata
            .modified()
            .ok()
            .and_then(|modified| now.duration_since(modified).ok())
            .unwrap_or_default();
        let stale = if name.starts_with(".dsh-update-") {
            age >= Duration::from_secs(60 * 60)
        } else if name == PENDING_FILE || name.ends_with(".dmg") {
            age >= CANDIDATE_TTL
        } else {
            false
        };
        if stale {
            let _ = fs::remove_file(path);
        }
    }
    let pending = updates.join(PENDING_FILE);
    if let Ok(text) = fs::read_to_string(&pending)
        && let Ok(record) = serde_json::from_str::<PendingRecord>(&text)
        && now_epoch().saturating_sub(record.created_at) > CANDIDATE_TTL.as_secs()
    {
        let _ = fs::remove_file(&record.path);
        let _ = fs::remove_file(pending);
    }
}

pub fn verify_file_digest(path: &Path, expected: &str) -> Result<(), InstallError> {
    let mut file =
        File::open(path).map_err(|error| io_error(error, "open verified installer"))?;
    let mut hasher = Sha256::new();
    let mut buffer = [0u8; 64 * 1024];
    let mut total = 0u64;
    loop {
        let read = file
            .read(&mut buffer)
            .map_err(|error| io_error(error, "read verified installer"))?;
        if read == 0 {
            break;
        }
        total += read as u64;
        if total > MAX_DMG_BYTES {
            return Err(InstallError::new(
                InstallErrorKind::TooLarge,
                "installer exceeds the size limit",
            ));
        }
        hasher.update(&buffer[..read]);
    }
    let actual = hex(&hasher.finalize());
    if actual != expected {
        return Err(InstallError::new(
            InstallErrorKind::Checksum,
            "saved installer no longer matches its recorded SHA-256",
        ));
    }
    Ok(())
}

// ------------------------------------------------------------------ 纯解析与校验逻辑

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AttachedImage {
    pub device: String,
    pub mount_point: String,
}

pub fn parse_attach_plist(json: &serde_json::Value, expected_mount: &Path) -> Result<AttachedImage, InstallError> {
    let entities = json
        .get("system-entities")
        .and_then(|value| value.as_array())
        .ok_or_else(|| InstallError::new(InstallErrorKind::Mount, "hdiutil output has no system-entities"))?;
    let expected = expected_mount.to_string_lossy();
    let mut matches = entities.iter().filter_map(|entity| {
        let mount = entity.get("mount-point")?.as_str()?;
        let device = entity.get("dev-entry")?.as_str()?;
        (!mount.is_empty() && !device.is_empty() && mount == expected).then(|| AttachedImage {
            device: device.to_owned(),
            mount_point: mount.to_owned(),
        })
    });
    let image = matches
        .next()
        .ok_or_else(|| InstallError::new(InstallErrorKind::Mount, "hdiutil did not report the private mount point"))?;
    if matches.next().is_some() {
        return Err(InstallError::new(
            InstallErrorKind::Mount,
            "hdiutil reported multiple mounted devices for the private mount point",
        ));
    }
    Ok(image)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BundleInfo {
    pub bundle_id: String,
    pub short_version: String,
    pub bundle_version: u64,
    pub minimum_macos: String,
    pub executable: String,
}

fn plist_string(json: &serde_json::Value, key: &str) -> Option<String> {
    json.get(key).and_then(|value| match value {
        serde_json::Value::String(text) => Some(text.trim().to_owned()),
        serde_json::Value::Number(number) => Some(number.to_string()),
        _ => None,
    })
}

pub fn parse_bundle_info(json: &serde_json::Value) -> Result<BundleInfo, InstallError> {
    let bundle_id = plist_string(json, "CFBundleIdentifier")
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "Info.plist has no CFBundleIdentifier"))?;
    let short_version = plist_string(json, "CFBundleShortVersionString")
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "Info.plist has no CFBundleShortVersionString"))?;
    let bundle_version_text = plist_string(json, "CFBundleVersion")
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "Info.plist has no CFBundleVersion"))?;
    let bundle_version = bundle_version_text.parse::<u64>().map_err(|_| {
        InstallError::new(
            InstallErrorKind::BundleIdentity,
            "Info.plist CFBundleVersion is not a monotonic integer",
        )
    })?;
    let minimum_macos = plist_string(json, "LSMinimumSystemVersion")
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "Info.plist has no LSMinimumSystemVersion"))?;
    let executable = plist_string(json, "CFBundleExecutable")
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "Info.plist has no CFBundleExecutable"))?;
    Ok(BundleInfo {
        bundle_id,
        short_version,
        bundle_version,
        minimum_macos,
        executable,
    })
}

pub fn parse_os_version(raw: &str) -> Option<(u64, u64, u64)> {
    let mut parts = raw.trim().split('.');
    let major = parts.next()?.parse().ok()?;
    let minor = parts.next().unwrap_or("0").parse().ok()?;
    let patch = parts.next().unwrap_or("0").parse().ok()?;
    if parts.next().is_some() {
        return None;
    }
    Some((major, minor, patch))
}

pub struct ExpectedApp<'a> {
    pub version: &'a str,
    pub current_bundle_version: Option<u64>,
    pub macos_version: Option<(u64, u64, u64)>,
}

pub fn validate_bundle_info(info: &BundleInfo, expected: &ExpectedApp<'_>) -> Result<(), InstallError> {
    if info.bundle_id != APP_BUNDLE_ID {
        return Err(InstallError::new(
            InstallErrorKind::BundleIdentity,
            format!("unexpected bundle identifier {}", info.bundle_id),
        ));
    }
    let expected_version = parse_version(expected.version)
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "expected version is invalid"))?;
    let actual_version = parse_version(&info.short_version)
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "bundle version string is invalid"))?;
    if actual_version != expected_version {
        return Err(InstallError::new(
            InstallErrorKind::BundleIdentity,
            format!(
                "bundle version {} does not match release {}",
                info.short_version, expected.version
            ),
        ));
    }
    let previous = expected.current_bundle_version.unwrap_or(0);
    if info.bundle_version <= previous {
        return Err(InstallError::new(
            InstallErrorKind::BundleIdentity,
            format!(
                "bundle build {} is not newer than installed build {previous}",
                info.bundle_version
            ),
        ));
    }
    let minimum = parse_os_version(&info.minimum_macos)
        .ok_or_else(|| InstallError::new(InstallErrorKind::BundleIdentity, "LSMinimumSystemVersion is invalid"))?;
    let current = expected.macos_version.ok_or_else(|| {
        InstallError::new(InstallErrorKind::BundleIdentity, "cannot determine current macOS version")
    })?;
    if minimum > current {
        return Err(InstallError::new(
            InstallErrorKind::BundleIdentity,
            format!(
                "bundle requires macOS {}+, current is {}.{}.{}",
                info.minimum_macos, current.0, current.1, current.2
            ),
        ));
    }
    if info.executable != EXPECTED_EXECUTABLE {
        return Err(InstallError::new(
            InstallErrorKind::BundleIdentity,
            format!("unexpected main executable {}", info.executable),
        ));
    }
    Ok(())
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct CodeSignDetails {
    pub identifier: Option<String>,
    pub team_identifier: Option<String>,
    pub authorities: Vec<String>,
    pub hardened_runtime: bool,
}

impl CodeSignDetails {
    pub fn is_developer_id(&self) -> bool {
        self.authorities
            .iter()
            .any(|authority| authority.starts_with("Developer ID Application:"))
    }

    pub fn team(&self) -> Option<&str> {
        self.team_identifier.as_deref()
    }
}

pub fn parse_codesign_details(output: &str) -> CodeSignDetails {
    let mut details = CodeSignDetails::default();
    for line in output.lines() {
        let line = line.trim();
        if let Some(value) = line.strip_prefix("Identifier=") {
            if details.identifier.is_none() {
                details.identifier = Some(value.trim().to_owned());
            }
        } else if let Some(value) = line.strip_prefix("TeamIdentifier=") {
            let value = value.trim();
            if !value.is_empty() && value != "not set" {
                details.team_identifier = Some(value.to_owned());
            }
        } else if let Some(value) = line.strip_prefix("Authority=") {
            let value = value.trim();
            if !details.authorities.iter().any(|existing| existing == value) {
                details.authorities.push(value.to_owned());
            }
        } else if let Some(value) = line.strip_prefix("flags=") {
            if value.contains("runtime") {
                details.hardened_runtime = true;
            }
        }
    }
    details
}

/// 候选应用必须是 Developer ID 签名、启用 Hardened Runtime；当前安装若是同一
/// Developer ID 签名则要求 Team 一致，ad hoc 旧安装允许迁移到可信签名版。
pub fn validate_candidate_identity(
    candidate: &CodeSignDetails,
    current: Option<&CodeSignDetails>,
) -> Result<(), InstallError> {
    if !candidate.is_developer_id() {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer is not signed with a Developer ID Application certificate",
        ));
    }
    if candidate.identifier.as_deref() != Some(APP_BUNDLE_ID) {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer signature identifier does not match the app bundle",
        ));
    }
    let team = candidate.team().ok_or_else(|| {
        InstallError::new(
            InstallErrorKind::Signature,
            "installer signature has no Developer ID team",
        )
    })?;
    if !candidate.hardened_runtime {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer does not enable the Hardened Runtime",
        ));
    }
    if let Some(current_team) = current.and_then(CodeSignDetails::team)
        && current_team != team
    {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer Developer ID team does not match the installed app",
        ));
    }
    Ok(())
}

pub fn gatekeeper_accepted(success: bool, output: &str) -> bool {
    success
        && output.contains("accepted")
        && (output.contains("Notarized Developer ID") || output.contains("source=Notarized"))
}

pub fn lipo_archs(output: &str) -> Vec<String> {
    output
        .split_whitespace()
        .map(|arch| arch.trim().to_owned())
        .filter(|arch| !arch.is_empty())
        .collect()
}

pub fn expected_arches(asset_arch: &str) -> Vec<&'static str> {
    match asset_arch {
        "universal" => vec!["arm64", "x86_64"],
        "arm64" => vec!["arm64"],
        "x86_64" => vec!["x86_64"],
        _ => Vec::new(),
    }
}

pub fn arches_satisfied(actual: &[String], expected: &[&str]) -> bool {
    !expected.is_empty()
        && expected
            .iter()
            .all(|wanted| actual.iter().any(|arch| arch == wanted))
}

/// Sparkle 2 自动替换路径的启用条件。首期未内嵌 Sparkle 框架与签名 appcast，
/// 因此实际运行始终落到手工 DMG 路径；条件全部满足后才会启用自动路径。
#[allow(dead_code)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SparkleConfig {
    pub framework_embedded: bool,
    pub developer_id_signed: bool,
    pub notarized: bool,
    pub appcast_https: bool,
    pub edsa_public_key: bool,
    pub app_location_replaceable: bool,
    pub compatible_device: bool,
}

#[allow(dead_code)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum InstallPath {
    Sparkle,
    ManualDmg,
}

#[allow(dead_code)]
pub fn choose_install_path(config: &SparkleConfig) -> InstallPath {
    if config.framework_embedded
        && config.developer_id_signed
        && config.notarized
        && config.appcast_https
        && config.edsa_public_key
        && config.app_location_replaceable
        && config.compatible_device
    {
        InstallPath::Sparkle
    } else {
        InstallPath::ManualDmg
    }
}

// ------------------------------------------------------------------ macOS 系统交接

#[cfg(target_os = "macos")]
mod macos {
    use super::*;
    use std::process::Command;

    fn command_output(program: &str, args: &[&str]) -> Result<(bool, String), InstallError> {
        let output = Command::new(program)
            .args(args)
            .output()
            .map_err(|error| {
                InstallError::new(
                    InstallErrorKind::Internal,
                    format!("run {program}: {}", error.kind()),
                )
            })?;
        let mut text = String::from_utf8_lossy(&output.stdout).into_owned();
        if !output.stderr.is_empty() {
            if !text.is_empty() && !text.ends_with('\n') {
                text.push('\n');
            }
            text.push_str(&String::from_utf8_lossy(&output.stderr));
        }
        Ok((output.status.success(), text))
    }

    fn plist_json(path: &Path) -> Result<serde_json::Value, InstallError> {
        let path_text = path.to_string_lossy();
        let (success, text) = command_output(
            "/usr/bin/plutil",
            &["-convert", "json", "-o", "-", &path_text],
        )?;
        if !success {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                "cannot read property list",
            ));
        }
        serde_json::from_str(&text).map_err(|_| {
            InstallError::new(
                InstallErrorKind::BundleIdentity,
                "property list is not valid JSON",
            )
        })
    }

    fn current_app_bundle() -> Option<PathBuf> {
        let exe = std::env::current_exe().ok()?;
        let exe = fs::canonicalize(exe).ok()?;
        exe.ancestors()
            .find(|path| {
                path.extension()
                    .is_some_and(|ext| ext.to_string_lossy().eq_ignore_ascii_case("app"))
            })
            .map(Path::to_path_buf)
    }

    fn current_bundle_info() -> (Option<u64>, Option<CodeSignDetails>) {
        let Some(bundle) = current_app_bundle() else {
            return (None, None);
        };
        let version = plist_json(&bundle.join("Contents/Info.plist"))
            .ok()
            .and_then(|json| parse_bundle_info(&json).ok())
            .map(|info| info.bundle_version);
        let identity = command_output(
            "/usr/bin/codesign",
            &["-dv", "--verbose=4", &bundle.to_string_lossy()],
        )
        .ok()
        .map(|(_, text)| parse_codesign_details(&text));
        (version, identity)
    }

    fn current_macos_version() -> Option<(u64, u64, u64)> {
        let (success, text) = command_output("/usr/bin/sw_vers", &["-productVersion"]).ok()?;
        success.then(|| parse_os_version(&text)).flatten()
    }

    struct MountGuard {
        device: String,
        mount_point: PathBuf,
        keep: bool,
    }

    impl Drop for MountGuard {
        fn drop(&mut self) {
            if !self.keep {
                let _ = command_output("/usr/bin/hdiutil", &["detach", &self.device]);
                let _ = fs::remove_dir(&self.mount_point);
            }
        }
    }

    fn validate_nested_binary(app: &Path, relative: &str, expected_arches: &[&str]) -> Result<(), InstallError> {
        let path = app.join("Contents/MacOS").join(relative);
        let metadata = fs::symlink_metadata(&path).map_err(|_| {
            InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!("installer is missing Contents/MacOS/{relative}"),
            )
        })?;
        if !metadata.file_type().is_file() {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!("Contents/MacOS/{relative} is not a regular file"),
            ));
        }
        if metadata.mode() & 0o111 == 0 {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!("Contents/MacOS/{relative} is not executable"),
            ));
        }
        let canonical_app = fs::canonicalize(app).map_err(|error| io_error(error, "resolve app bundle"))?;
        let canonical_binary = fs::canonicalize(&path).map_err(|error| io_error(error, "resolve nested binary"))?;
        if !canonical_binary.starts_with(canonical_app.join("Contents/MacOS")) {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!("Contents/MacOS/{relative} resolves outside the app bundle"),
            ));
        }
        let path_text = path.to_string_lossy();
        let (success, text) = command_output("/usr/bin/lipo", &["-archs", &path_text])?;
        if !success {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!("cannot inspect architectures of {relative}"),
            ));
        }
        let actual = lipo_archs(&text);
        if !arches_satisfied(&actual, expected_arches) {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                format!(
                    "Contents/MacOS/{relative} has architectures [{}], expected [{}]",
                    actual.join(","),
                    expected_arches.join(",")
                ),
            ));
        }
        Ok(())
    }

    /// 校验挂载镜像内的唯一预期 `.app`；只读挂载，不修改内容也不移除 quarantine。
    fn verify_mounted_app(
        mount_point: &Path,
        candidate: &Candidate,
    ) -> Result<(), InstallError> {
        let canonical_mount =
            fs::canonicalize(mount_point).map_err(|error| io_error(error, "resolve mount point"))?;
        let entries: Vec<_> = fs::read_dir(&canonical_mount)
            .map_err(|error| io_error(error, "list mounted disk image"))?
            .filter_map(|entry| entry.ok())
            .collect();
        let app_entries: Vec<_> = entries
            .iter()
            .filter(|entry| {
                entry
                    .file_name()
                    .to_string_lossy()
                    .to_ascii_lowercase()
                    .ends_with(".app")
            })
            .collect();
        if app_entries.len() != 1 || app_entries[0].file_name() != EXPECTED_APP_NAME {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                "disk image does not contain exactly one DSH Connect.app",
            ));
        }
        let app_path = fs::canonicalize(app_entries[0].path())
            .map_err(|error| io_error(error, "resolve app bundle"))?;
        if app_path.parent() != Some(canonical_mount.as_path()) {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                "app bundle resolves outside the mounted disk image",
            ));
        }
        let info_json = plist_json(&app_path.join("Contents/Info.plist"))?;
        let info = parse_bundle_info(&info_json)?;
        let (current_bundle_version, current_identity) = current_bundle_info();
        validate_bundle_info(
            &info,
            &ExpectedApp {
                version: candidate.version(),
                current_bundle_version,
                macos_version: current_macos_version(),
            },
        )?;
        let expected = expected_arches(&candidate.asset.arch);
        validate_nested_binary(&app_path, EXPECTED_EXECUTABLE, &expected)?;
        validate_nested_binary(&app_path, EXPECTED_CLI, &expected)?;

        let app_text = app_path.to_string_lossy();
        let (signed, verify_output) = command_output(
            "/usr/bin/codesign",
            &["--verify", "--deep", "--strict", "--verbose=2", &app_text],
        )?;
        if !signed {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                format!("codesign verification failed: {}", verify_output.trim().chars().take(160).collect::<String>()),
            ));
        }
        let (_, details_output) = command_output(
            "/usr/bin/codesign",
            &["-dv", "--verbose=4", &app_text],
        )?;
        let candidate_identity = parse_codesign_details(&details_output);
        validate_candidate_identity(&candidate_identity, current_identity.as_ref())?;

        let (gatekeeper_ok, gatekeeper_output) =
            command_output("/usr/sbin/spctl", &["-a", "-vv", "-t", "exec", &app_text])?;
        if !gatekeeper_accepted(gatekeeper_ok, &gatekeeper_output) {
            return Err(InstallError::new(
                InstallErrorKind::Gatekeeper,
                "Gatekeeper did not accept the installer as a notarized Developer ID app",
            ));
        }
        for path in [&app_path, &candidate.path] {
            let text = path.to_string_lossy();
            let (stapled, _) = command_output(
                "/usr/bin/xcrun",
                &["stapler", "validate", "-v", &text],
            )?;
            if !stapled {
                return Err(InstallError::new(
                    InstallErrorKind::Gatekeeper,
                    "installer is not notarized and stapled",
                ));
            }
        }
        Ok(())
    }

    fn find_device_for_mount(value: &serde_json::Value, mount: &str) -> Option<String> {
        match value {
            serde_json::Value::Object(map) => {
                if map.get("mount-point").and_then(|value| value.as_str()) == Some(mount)
                    && let Some(device) = map.get("dev-entry").and_then(|value| value.as_str())
                    && !device.is_empty()
                {
                    return Some(device.to_owned());
                }
                map.values().find_map(|value| find_device_for_mount(value, mount))
            }
            serde_json::Value::Array(items) => items
                .iter()
                .find_map(|value| find_device_for_mount(value, mount)),
            _ => None,
        }
    }

    /// 无法从 attach 结果解析设备时，从 `hdiutil info -plist` 中按本次私有挂载点
    /// 反查设备标识，只卸载该设备。
    fn detach_mount_point(mount_path: &Path, scratch: &Path) {
        let Ok((true, text)) = command_output("/usr/bin/hdiutil", &["info", "-plist"]) else {
            return;
        };
        let Ok(mut file) = tempfile::Builder::new()
            .prefix(".hdiutil-info-")
            .tempfile_in(scratch)
        else {
            return;
        };
        if std::io::Write::write_all(file.as_file_mut(), text.as_bytes()).is_err() {
            return;
        }
        let path_text = file.path().to_string_lossy().into_owned();
        let Ok((true, json_text)) =
            command_output("/usr/bin/plutil", &["-convert", "json", "-o", "-", &path_text])
        else {
            return;
        };
        let Ok(json) = serde_json::from_str::<serde_json::Value>(&json_text) else {
            return;
        };
        let mount = mount_path.to_string_lossy();
        if let Some(device) = find_device_for_mount(&json, &mount) {
            let _ = command_output("/usr/bin/hdiutil", &["detach", &device]);
        }
    }

    fn mount_read_only(candidate: &Candidate, updates: &Path) -> Result<MountGuard, InstallError> {
        let mount_dir = tempfile::Builder::new()
            .prefix("mount-")
            .tempdir_in(updates)
            .map_err(|error| io_error(error, "create private mount point"))?;
        // 成功后保持挂载与目录，直到用户推出映像；失败时由 guard 清理。
        let mount_path = mount_dir.keep();
        let mount_path = fs::canonicalize(&mount_path)
            .map_err(|error| io_error(error, "resolve private mount point"))?;
        let plutil_file = tempfile::Builder::new()
            .prefix(".hdiutil-plist-")
            .tempfile_in(updates)
            .map_err(|error| io_error(error, "create hdiutil output file"))?;
        let dmg_text = candidate.path.to_string_lossy();
        let mount_text = mount_path.to_string_lossy();
        let (success, plist_text) = command_output(
            "/usr/bin/hdiutil",
            &[
                "attach",
                "-readonly",
                "-nobrowse",
                "-noautoopen",
                "-plist",
                "-mountpoint",
                &mount_text,
                &dmg_text,
            ],
        )?;
        if !success {
            let _ = fs::remove_dir(&mount_path);
            return Err(InstallError::new(
                InstallErrorKind::Mount,
                format!(
                    "hdiutil could not mount the installer: {}",
                    plist_text.trim().chars().take(160).collect::<String>()
                ),
            ));
        }
        let cleanup_attached = |mount_path: &Path| {
            detach_mount_point(mount_path, updates);
            let _ = fs::remove_dir(mount_path);
        };
        if let Err(error) = fs::write(plutil_file.path(), plist_text.as_bytes()) {
            cleanup_attached(&mount_path);
            return Err(io_error(error, "write hdiutil output"));
        }
        let (convert_ok, json_text) = match command_output(
            "/usr/bin/plutil",
            &[
                "-convert",
                "json",
                "-o",
                "-",
                &plutil_file.path().to_string_lossy(),
            ],
        ) {
            Ok(result) => result,
            Err(error) => {
                cleanup_attached(&mount_path);
                return Err(error);
            }
        };
        if !convert_ok {
            cleanup_attached(&mount_path);
            return Err(InstallError::new(
                InstallErrorKind::Mount,
                "cannot parse hdiutil attach result",
            ));
        }
        let json: serde_json::Value = match serde_json::from_str(&json_text) {
            Ok(json) => json,
            Err(_) => {
                cleanup_attached(&mount_path);
                return Err(InstallError::new(
                    InstallErrorKind::Mount,
                    "hdiutil attach result is not valid JSON",
                ));
            }
        };
        let image = match parse_attach_plist(&json, &mount_path) {
            Ok(image) => image,
            Err(error) => {
                cleanup_attached(&mount_path);
                return Err(error);
            }
        };
        let guard = MountGuard {
            device: image.device,
            mount_point: PathBuf::from(image.mount_point),
            keep: false,
        };
        if let Err(error) = verify_mounted_app(&guard.mount_point, candidate) {
            drop(guard);
            return Err(error);
        }
        Ok(guard)
    }

    pub fn install_with_finder(candidate: &Candidate) -> Result<(), InstallError> {
        verify_file_digest(&candidate.path, &candidate.sha256)?;
        let updates = ensure_updates_dir()?;
        let mut guard = mount_read_only(candidate, &updates)?;
        let mount_text = guard.mount_point.to_string_lossy().into_owned();
        let (success, output) = command_output("/usr/bin/open", &["-a", "Finder", &mount_text])?;
        if !success {
            drop(guard);
            return Err(InstallError::new(
                InstallErrorKind::Finder,
                format!(
                    "Finder could not open the installer window: {}",
                    output.trim().chars().take(160).collect::<String>()
                ),
            ));
        }
        // Finder 已打开：保持挂载由用户完成复制并推出。
        guard.keep = true;
        Ok(())
    }
}

#[cfg(target_os = "macos")]
pub fn install_with_finder(candidate: &Candidate) -> Result<(), InstallError> {
    macos::install_with_finder(candidate)
}

#[cfg(not(target_os = "macos"))]
pub fn install_with_finder(_candidate: &Candidate) -> Result<(), InstallError> {
    Err(InstallError::new(
        InstallErrorKind::Unsupported,
        "in-app installer handoff is only available on macOS",
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const RELEASE_PAGE: &str = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19";
    const DMG_NAME: &str = "DSH-Connect-0.6.19-macos-universal.dmg";
    const SHA_NAME: &str = "DSH-Connect-0.6.19-macos-universal.dmg.sha256";

    fn assets() -> Vec<String> {
        vec![
            "DSH-Connect-0.6.19-cli-macos-universal.tar.gz".into(),
            "DSH-Connect-0.6.19-cli-macos-universal.tar.gz.sha256".into(),
            DMG_NAME.into(),
            SHA_NAME.into(),
            "DSH-Connect-0.6.19-android-release.apk".into(),
            "DSH-Connect-0.6.19-android-release.apk.sha256".into(),
        ]
    }

    fn trusted_candidate() -> ReleaseAssetCandidate {
        select_macos_asset(RELEASE_PAGE, "0.6.19", &assets(), "arm64").unwrap()
    }

    #[test]
    fn universal_dmg_is_preferred_with_paired_checksum() {
        let candidate = trusted_candidate();
        assert_eq!(candidate.asset_name, DMG_NAME);
        assert_eq!(candidate.checksum_name, SHA_NAME);
        assert_eq!(candidate.arch, "universal");
        assert_eq!(candidate.tag, "v0.6.19");
        assert_eq!(
            candidate.download_url,
            format!("https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/{DMG_NAME}")
        );
        assert_eq!(candidate.checksum_url, format!("{}.sha256", candidate.download_url));
    }

    #[test]
    fn single_arch_fallback_requires_exact_name_and_current_arch() {
        let arch_name = "DSH-Connect-0.6.19-macos-arm64.dmg";
        let assets = vec![
            arch_name.into(),
            format!("{arch_name}.sha256"),
            "DSH-Connect-0.6.19-macos-x86_64.dmg".into(),
        ];
        let candidate = select_macos_asset(RELEASE_PAGE, "0.6.19", &assets, "arm64").unwrap();
        assert_eq!(candidate.asset_name, arch_name);
        assert_eq!(candidate.arch, "arm64");
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &assets, "x86_64"),
            Err(ManualReason::MissingChecksum)
        );
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &assets, "riscv64"),
            Err(ManualReason::UnsupportedPlatform)
        );
    }

    #[test]
    fn missing_duplicate_wrong_platform_prerelease_and_mismatch_fall_back_to_manual() {
        let mut list = assets();
        list.retain(|name| name != SHA_NAME);
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::MissingChecksum)
        );

        let mut list = assets();
        list.push(DMG_NAME.into());
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::DuplicateAsset)
        );

        let mut list = assets();
        list.push(SHA_NAME.into());
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::DuplicateAsset)
        );

        let wrong_platform = vec![
            "DSH-Connect-0.6.19-linux-x86_64.tar.gz".into(),
            "DSH-Connect-0.6.19-linux-x86_64.tar.gz.sha256".into(),
        ];
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &wrong_platform, "arm64"),
            Err(ManualReason::MissingAsset)
        );

        let prerelease = "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19-rc.1";
        assert_eq!(
            select_macos_asset(
                prerelease,
                "0.6.19-rc.1",
                &[
                    "DSH-Connect-0.6.19-rc.1-macos-universal.dmg".into(),
                    "DSH-Connect-0.6.19-rc.1-macos-universal.dmg.sha256".into(),
                ],
                "arm64"
            ),
            Err(ManualReason::Prerelease)
        );

        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19-rc.1", &assets(), "arm64"),
            Err(ManualReason::Prerelease)
        );
        assert_eq!(
            select_macos_asset(
                "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.18",
                "0.6.19",
                &assets(),
                "arm64"
            ),
            Err(ManualReason::VersionMismatch)
        );
        assert_eq!(
            select_macos_asset(
                "https://evil.example/BBBOND/DSH-Connect/releases/tag/v0.6.19",
                "0.6.19",
                &assets(),
                "arm64"
            ),
            Err(ManualReason::UntrustedReleaseUrl)
        );
        assert_eq!(
            plan_for_platform("linux", "x86_64", RELEASE_PAGE, "0.6.19", &assets()),
            InstallerPlan::Manual(ManualReason::Linux)
        );
    }

    #[test]
    fn release_tags_require_trusted_repository_paths() {
        assert_eq!(
            parse_release_tag(RELEASE_PAGE).as_deref(),
            Some("v0.6.19")
        );
        for url in [
            "http://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
            "https://github.com:8443/BBBOND/DSH-Connect/releases/tag/v0.6.19",
            "https://github.com/other/repo/releases/tag/v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19?x=1",
            "https://user@github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/a/b",
        ] {
            assert!(parse_release_tag(url).is_none(), "{url}");
        }
    }

    #[test]
    fn checksum_parser_requires_matching_file_name_and_digest() {
        let digest = "0123456789abcdef".repeat(4);
        assert_eq!(
            parse_checksum_file(&format!("{digest}  {DMG_NAME}\n"), DMG_NAME).unwrap(),
            digest
        );
        assert_eq!(
            parse_checksum_file(&format!("{} *{DMG_NAME}\n", digest.to_uppercase()), DMG_NAME).unwrap(),
            digest
        );
        assert!(parse_checksum_file(&format!("{digest}  other.dmg\n"), DMG_NAME).is_err());
        assert!(parse_checksum_file(&format!("{digest}  {DMG_NAME} extra\n"), DMG_NAME).is_err());
        assert!(parse_checksum_file("not-a-digest  x.dmg\n", DMG_NAME).is_err());
        assert!(parse_checksum_file("", DMG_NAME).is_err());
    }

    #[test]
    fn download_hops_reject_downgrade_unrelated_hosts_credentials_and_ports() {
        let candidate = trusted_candidate();
        let initial = Url::parse(&candidate.download_url).unwrap();
        assert!(validate_download_initial(&initial, &candidate, false).is_ok());
        assert!(validate_download_initial(&initial, &candidate, true).is_err());
        let checksum_url = Url::parse(&candidate.checksum_url).unwrap();
        assert!(validate_download_initial(&checksum_url, &candidate, true).is_ok());

        let cdn = Url::parse(
            "https://release-assets.githubusercontent.com/github-production-release-asset/1/2?sp=r&sig=secret",
        )
        .unwrap();
        assert!(validate_download_hop(&cdn, &candidate, false).is_ok());
        let objects = Url::parse("https://objects.githubusercontent.com/path/asset.dmg").unwrap();
        assert!(validate_download_hop(&objects, &candidate, false).is_ok());

        for target in [
            "http://release-assets.githubusercontent.com/a.dmg",
            "https://evil.example/a.dmg",
            "https://user@objects.githubusercontent.com/a.dmg",
            "https://objects.githubusercontent.com:8443/a.dmg",
            "https://github.com/other/repo/releases/download/v0.6.19/x.dmg",
            "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/x.dmg?x=1",
            "https://objects.githubusercontent.com/",
        ] {
            let url = Url::parse(target).unwrap();
            assert!(
                validate_download_hop(&url, &candidate, false).is_err(),
                "{target}"
            );
        }
    }

    #[test]
    fn attach_plist_requires_the_private_mount_point() {
        let mount = Path::new("/tmp/dsh-mount-1");
        let json = json!({
            "system-entities": [
                {"dev-entry": "/dev/disk9", "mount-point": ""},
                {"dev-entry": "/dev/disk9s1", "mount-point": "/tmp/dsh-mount-1"}
            ]
        });
        assert_eq!(
            parse_attach_plist(&json, mount).unwrap(),
            AttachedImage {
                device: "/dev/disk9s1".into(),
                mount_point: "/tmp/dsh-mount-1".into()
            }
        );
        assert!(parse_attach_plist(&json, Path::new("/tmp/other")).is_err());
        let duplicate = json!({
            "system-entities": [
                {"dev-entry": "/dev/disk9", "mount-point": "/tmp/dsh-mount-1"},
                {"dev-entry": "/dev/disk10", "mount-point": "/tmp/dsh-mount-1"}
            ]
        });
        assert!(parse_attach_plist(&duplicate, mount).is_err());
    }

    #[test]
    fn bundle_identity_version_and_compatibility_are_checked() {
        let json = json!({
            "CFBundleIdentifier": APP_BUNDLE_ID,
            "CFBundleShortVersionString": "0.6.19",
            "CFBundleVersion": "6019",
            "LSMinimumSystemVersion": "13.0",
            "CFBundleExecutable": "dsh-desktop"
        });
        let info = parse_bundle_info(&json).unwrap();
        let ok = ExpectedApp {
            version: "0.6.19",
            current_bundle_version: Some(6018),
            macos_version: Some((14, 5, 0)),
        };
        assert!(validate_bundle_info(&info, &ok).is_ok());

        assert!(validate_bundle_info(
            &info,
            &ExpectedApp {
                version: "0.6.19",
                current_bundle_version: Some(6019),
                macos_version: Some((14, 0, 0)),
            }
        )
        .is_err());
        assert!(validate_bundle_info(
            &info,
            &ExpectedApp {
                version: "0.6.20",
                current_bundle_version: Some(6018),
                macos_version: Some((14, 0, 0)),
            }
        )
        .is_err());
        assert!(validate_bundle_info(
            &info,
            &ExpectedApp {
                version: "0.6.19",
                current_bundle_version: Some(6018),
                macos_version: Some((12, 7, 0)),
            }
        )
        .is_err());
        let mut wrong = info.clone();
        wrong.bundle_id = "com.example.other".into();
        assert!(validate_bundle_info(&wrong, &ok).is_err());
        let mut wrong = info;
        wrong.executable = "other".into();
        assert!(validate_bundle_info(&wrong, &ok).is_err());
    }

    #[test]
    fn codesign_identity_requires_developer_id_runtime_and_matching_team() {
        let output = "Identifier=com.bbbond.dsh-desktop\nTeamIdentifier=TEAM123456\nAuthority=Developer ID Application: Example (TEAM123456)\nAuthority=Developer ID Certification Authority\nAuthority=Apple Root CA\nflags=0x10000(runtime)\n";
        let candidate = parse_codesign_details(output);
        assert!(candidate.is_developer_id());
        assert_eq!(candidate.team(), Some("TEAM123456"));
        assert!(candidate.hardened_runtime);
        assert!(validate_candidate_identity(&candidate, None).is_ok());
        assert!(validate_candidate_identity(&candidate, Some(&candidate)).is_ok());

        let mut other_team = parse_codesign_details(&output.replace("TEAM123456", "OTHERTEAM1"));
        other_team.authorities[0] = "Developer ID Application: Example (OTHERTEAM1)".into();
        assert!(validate_candidate_identity(&other_team, Some(&candidate)).is_err());

        let ad_hoc = parse_codesign_details(
            "Identifier=com.bbbond.dsh-desktop\nTeamIdentifier=not set\nSignature=adhoc\n",
        );
        assert!(!ad_hoc.is_developer_id());
        assert!(validate_candidate_identity(&ad_hoc, None).is_err());

        let no_runtime = parse_codesign_details(
            "Identifier=com.bbbond.dsh-desktop\nTeamIdentifier=TEAM123456\nAuthority=Developer ID Application: Example (TEAM123456)\nflags=0x0\n",
        );
        assert!(!no_runtime.hardened_runtime);
        assert!(validate_candidate_identity(&no_runtime, None).is_err());
    }

    #[test]
    fn gatekeeper_requires_accepted_notarized_developer_id() {
        assert!(gatekeeper_accepted(
            true,
            "accepted\nsource=Notarized Developer ID\norigin=Developer ID Application: Example"
        ));
        assert!(!gatekeeper_accepted(
            false,
            "accepted\nsource=Notarized Developer ID"
        ));
        assert!(!gatekeeper_accepted(true, "accepted\nsource=Developer ID"));
        assert!(!gatekeeper_accepted(true, "rejected"));
    }

    #[test]
    fn architecture_checks_cover_universal_and_single_arch() {
        let actual = lipo_archs("x86_64 arm64\n");
        assert_eq!(actual, vec!["x86_64".to_owned(), "arm64".to_owned()]);
        assert!(arches_satisfied(&actual, &expected_arches("universal")));
        assert!(arches_satisfied(&actual, &expected_arches("arm64")));
        assert!(arches_satisfied(&actual, &expected_arches("x86_64")));
        assert!(!arches_satisfied(&actual, &expected_arches("other")));
        let arm_only = lipo_archs("arm64");
        assert!(arches_satisfied(&arm_only, &expected_arches("arm64")));
        assert!(!arches_satisfied(&arm_only, &expected_arches("x86_64")));
        assert!(!arches_satisfied(&arm_only, &expected_arches("universal")));
    }

    #[test]
    fn sparkle_requires_every_signed_and_replaceable_condition() {
        let full = SparkleConfig {
            framework_embedded: true,
            developer_id_signed: true,
            notarized: true,
            appcast_https: true,
            edsa_public_key: true,
            app_location_replaceable: true,
            compatible_device: true,
        };
        assert_eq!(choose_install_path(&full), InstallPath::Sparkle);
        for missing in 0..7 {
            let mut config = full;
            match missing {
                0 => config.framework_embedded = false,
                1 => config.developer_id_signed = false,
                2 => config.notarized = false,
                3 => config.appcast_https = false,
                4 => config.edsa_public_key = false,
                5 => config.app_location_replaceable = false,
                _ => config.compatible_device = false,
            }
            assert_eq!(choose_install_path(&config), InstallPath::ManualDmg);
        }
    }

    #[test]
    fn stale_pending_candidates_are_cleaned_after_superseded_version() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-updates-test-")
            .tempdir()
            .unwrap();
        let path = dir.path().join("candidate.dmg");
        fs::write(&path, b"dmg").unwrap();
        let record = PendingRecord {
            version: "0.6.19".into(),
            tag: "v0.6.19".into(),
            asset_name: "candidate.dmg".into(),
            checksum_name: "candidate.dmg.sha256".into(),
            download_url: "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/candidate.dmg".into(),
            checksum_url: "https://github.com/BBBOND/DSH-Connect/releases/download/v0.6.19/candidate.dmg.sha256".into(),
            arch: "universal".into(),
            sha256: "0".repeat(64),
            path: path.clone(),
            release_url: RELEASE_PAGE.into(),
            created_at: 1,
        };
        fs::write(
            dir.path().join(PENDING_FILE),
            serde_json::to_vec(&record).unwrap(),
        )
        .unwrap();
        cleanup_stale(dir.path());
        // created_at 过期 → 候选与记录一并清理。
        assert!(!path.exists());
        assert!(!dir.path().join(PENDING_FILE).exists());
    }
}