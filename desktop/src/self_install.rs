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
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    os::unix::{
        fs::{MetadataExt, PermissionsExt},
        io::AsRawFd,
    },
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
use crate::releases::{self, Asset, AssetError};

pub const DESKTOP_PREFIX: &str = "desktop-v";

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

const PENDING_FILE: &str = "pending-update.json";
const TRANSACTION_FILE: &str = "install-transaction.json";
const UPDATE_LOCK_FILE: &str = ".update.lock";
const BACKUP_DIR: &str = "backup";
const BACKUP_APP_NAME: &str = "DSH Connect.app";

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

/// 手工 Finder 交接前登记的安装事务。应用退出/重启后据此确认新版是否真的
/// 启动，并保留旧版备份供用户手动恢复。
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct InstallTransaction {
    pub target_version: String,
    pub target_bundle_version: Option<u64>,
    pub previous_version: Option<String>,
    pub previous_bundle_version: Option<u64>,
    pub backup_path: Option<PathBuf>,
    pub mount_device: Option<String>,
    pub mount_point: Option<PathBuf>,
    pub handed_off_at: u64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BackupInfo {
    pub version: Option<String>,
    pub bundle_version: Option<u64>,
    pub path: PathBuf,
}

#[derive(Clone, Debug, Default)]
pub struct StartupState {
    pub candidate: Option<Candidate>,
    pub installed_version: Option<String>,
    pub backup: Option<BackupInfo>,
}

/// 发行构建可在编译时通过 `DSH_EXPECTED_TEAM_ID` 固定期望的 Developer ID Team。
/// 未固定时只允许从当前已安装的同 Team 应用升级；ad-hoc 旧安装转 Developer ID
/// 必须人工安装一次带固定 Team 的新版，不能在应用内跨 Team 迁移（fail-closed）。
pub fn expected_team_id() -> Option<&'static str> {
    option_env!("DSH_EXPECTED_TEAM_ID")
        .map(str::trim)
        .filter(|team| !team.is_empty())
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
    InvalidAsset,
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
    Busy,
    Backup,
    Tooling,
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

pub fn parse_release_tag(raw: &str) -> Option<(&str, semver::Version)> {
    let tag = raw.strip_prefix(releases::TAG_PAGE)?;
    let version = releases::parse_tag(DESKTOP_PREFIX, tag)?;
    Some((tag, version))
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

/// 按固定仓库、稳定版与平台/架构规则选择 macOS 安装包。
///
/// 优先 Universal；只有 Universal 完全不存在时才允许回退到当前架构的精确命名。
/// DMG 必须有同名 `.sha256`，缺失、重复或名称异常都退回手工说明。
pub fn select_macos_asset(
    release_url: &str,
    latest: &str,
    assets: &[Asset],
    arch: &str,
) -> Result<ReleaseAssetCandidate, ManualReason> {
    if arch != "arm64" && arch != "x86_64" {
        return Err(ManualReason::UnsupportedPlatform);
    }
    let version = stable_version(latest)?;
    let (tag, tag_version) =
        parse_release_tag(release_url).ok_or(ManualReason::UntrustedReleaseUrl)?;
    if tag_version != version {
        return Err(ManualReason::VersionMismatch);
    }
    let version_text = version.to_string();
    let universal = format!("DSH-Connect-{version_text}-macos-universal.dmg");
    let arch_name = format!("DSH-Connect-{version_text}-macos-{arch}.dmg");
    let (asset_name, kind) = if assets.iter().any(|asset| asset.name == universal) {
        (universal, "universal")
    } else {
        (arch_name, arch)
    };
    if !safe_asset_name(&asset_name) {
        return Err(ManualReason::InvalidAsset);
    }
    let lookup = |name: &str, missing| {
        releases::asset_url(assets, tag, name)
            .map(str::to_owned)
            .map_err(|error| match error {
                AssetError::Missing => missing,
                AssetError::Duplicate => ManualReason::DuplicateAsset,
                AssetError::Untrusted => ManualReason::InvalidAsset,
            })
    };
    let checksum_name = format!("{asset_name}.sha256");
    let download_url = lookup(&asset_name, ManualReason::MissingAsset)?;
    let checksum_url = lookup(&checksum_name, ManualReason::MissingChecksum)?;
    Ok(ReleaseAssetCandidate {
        version: version_text,
        tag: tag.to_owned(),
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
    assets: &[Asset],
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

pub fn plan_for_current_platform(
    release_url: &str,
    latest: &str,
    assets: &[Asset],
) -> InstallerPlan {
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
    if host != "github.com" && !releases::CDN_HOSTS.contains(&host) {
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

/// 更新事务锁：同机多个桌面实例共享同一个 updates 目录时，只允许一个实例
/// 下载、清理或执行安装交接。进程退出（包括崩溃）时内核自动释放 flock。
pub struct UpdateLock {
    file: File,
}

impl Drop for UpdateLock {
    fn drop(&mut self) {
        // 其他线程启动子进程时可能短暂持有同一文件描述符的副本。
        // 在事务结束时主动释放 flock，避免等到最后一个副本关闭。
        // SAFETY: self.file 在 Drop 返回前始终有效。
        unsafe { libc::flock(self.file.as_raw_fd(), libc::LOCK_UN) };
    }
}

fn try_lock_in(dir: &Path) -> Result<UpdateLock, InstallError> {
    let path = dir.join(UPDATE_LOCK_FILE);
    let file = OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .open(&path)
        .map_err(|error| io_error(error, "open update lock"))?;
    // SAFETY: `file` 在调用期间保持打开，flock 只对该 fd 绑定的锁生效。
    let result = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) };
    if result != 0 {
        return Err(InstallError::new(
            InstallErrorKind::Busy,
            "another DSH Connect instance is downloading or installing an update",
        ));
    }
    Ok(UpdateLock { file })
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
    let _lock = try_lock_in(&updates)?;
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

/// 删除 updates 目录内的候选文件：要求父目录就是 updates 目录本身、文件名安全，
/// 且不是当前仍被 hdiutil 挂载的磁盘映像，避免被篡改的 pending 记录或清理逻辑
/// 删除挂载中的 DMG 与目录外文件。
fn remove_candidate_file(updates: &Path, path: &Path, mounts: &MountedSnapshot) -> bool {
    let Ok(canonical_dir) = fs::canonicalize(updates) else {
        return false;
    };
    let Some(name) = path.file_name().and_then(|name| name.to_str()) else {
        return false;
    };
    if !safe_asset_name(name) {
        return false;
    }
    let Some(parent) = path.parent() else {
        return false;
    };
    if fs::canonicalize(parent).ok().as_deref() != Some(canonical_dir.as_path()) {
        return false;
    }
    let is_dmg = path
        .extension()
        .is_some_and(|extension| extension.eq_ignore_ascii_case("dmg"));
    if is_dmg && (!mounts.available || mounts.contains_image(path)) {
        return false;
    }
    fs::remove_file(path).is_ok()
}

fn remove_pending_record(updates: &Path, mounts: &MountedSnapshot) {
    let pending = updates.join(PENDING_FILE);
    if let Ok(text) = fs::read_to_string(&pending)
        && let Ok(record) = serde_json::from_str::<PendingRecord>(&text)
    {
        let filename_matches = record.path.file_name().and_then(|name| name.to_str())
            == Some(record.asset_name.as_str())
            && safe_asset_name(&record.asset_name);
        if filename_matches {
            let _ = remove_candidate_file(updates, &record.path, mounts);
        }
    }
    let _ = fs::remove_file(pending);
}

fn read_pending(updates: &Path, current_version: &str, mounts: &MountedSnapshot) -> Option<Candidate> {
    let text = fs::read_to_string(updates.join(PENDING_FILE)).ok()?;
    let record: PendingRecord = serde_json::from_str(&text).ok()?;
    let record_version = parse_version(&record.version)?;
    let current = parse_version(current_version);
    let superseded = current.is_some_and(|current| record_version <= current);
    let expired = now_epoch().saturating_sub(record.created_at) > CANDIDATE_TTL.as_secs();
    let valid_path = path_inside(updates, &record.path)
        && record.path.file_name().and_then(|name| name.to_str()) == Some(record.asset_name.as_str())
        && safe_asset_name(&record.asset_name)
        && record.path.metadata().is_ok_and(|meta| meta.is_file() && meta.len() > 0);
    if superseded || expired || !valid_path {
        remove_pending_record(updates, mounts);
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
    if let Ok(dir) = updates_dir() {
        let mounts = current_mounts(&dir);
        let _ = remove_candidate_file(&dir, &candidate.path, &mounts);
        let pending = dir.join(PENDING_FILE);
        if let Ok(text) = fs::read_to_string(&pending)
            && serde_json::from_str::<PendingRecord>(&text)
                .is_ok_and(|record| record.path == candidate.path)
        {
            let _ = fs::remove_file(pending);
        }
    }
}

pub fn write_transaction(updates: &Path, transaction: &InstallTransaction) -> Result<(), InstallError> {
    let mut file = tempfile::NamedTempFile::new_in(updates)
        .map_err(|error| io_error(error, "create install transaction"))?;
    serde_json::to_writer(file.as_file_mut(), transaction).map_err(|error| {
        InstallError::new(
            InstallErrorKind::Io,
            format!("write install transaction: {error}"),
        )
    })?;
    file.write_all(b"\n")
        .map_err(|error| io_error(error, "write install transaction"))?;
    file.as_file()
        .sync_all()
        .map_err(|error| io_error(error, "sync install transaction"))?;
    file.persist(updates.join(TRANSACTION_FILE))
        .map_err(|error| io_error(error.error, "save install transaction"))?;
    Ok(())
}

pub fn load_transaction(updates: &Path) -> Option<InstallTransaction> {
    let text = fs::read_to_string(updates.join(TRANSACTION_FILE)).ok()?;
    serde_json::from_str(&text).ok()
}

pub fn clear_transaction(updates: &Path) {
    let _ = fs::remove_file(updates.join(TRANSACTION_FILE));
}

pub fn backup_info(updates: &Path) -> Option<BackupInfo> {
    let path = updates.join(BACKUP_DIR).join(BACKUP_APP_NAME);
    if !path.is_dir() {
        return None;
    }
    let (version, bundle_version) = bundle_version_of(&path);
    Some(BackupInfo {
        version,
        bundle_version,
        path,
    })
}

#[cfg(target_os = "macos")]
fn bundle_version_of(app: &Path) -> (Option<String>, Option<u64>) {
    macos::bundle_info_at(app)
        .ok()
        .map(|info| (Some(info.short_version), Some(info.bundle_version)))
        .unwrap_or((None, None))
}

#[cfg(not(target_os = "macos"))]
fn bundle_version_of(_app: &Path) -> (Option<String>, Option<u64>) {
    (None, None)
}

/// 启动对账：若存在安装事务且当前实际运行版本已达到目标版本，判定升级成功并
/// 清理候选/事务记录；否则保留待安装候选与旧版备份。备份在下次升级覆盖或用户
/// 手动删除前保留，供新版首次启动失败时恢复。
pub fn version_reaches_transaction(current_version: &str, target_version: &str) -> bool {
    match (parse_version(current_version), parse_version(target_version)) {
        (Some(current), Some(target)) => current >= target,
        _ => false,
    }
}

pub fn reconcile_startup(current_version: &str) -> StartupState {
    let Ok(dir) = updates_dir() else {
        return StartupState::default();
    };
    if !dir.is_dir() {
        return StartupState::default();
    }
    let Ok(_lock) = try_lock_in(&dir) else {
        // 另一实例正在下载/安装：不清理它正在使用的文件。
        return StartupState::default();
    };
    reconcile_startup_in(&dir, current_version)
}

fn reconcile_startup_in(dir: &Path, current_version: &str) -> StartupState {
    let mounts = current_mounts(dir);
    cleanup_stale_with_mounts(dir, &mounts);
    let mut state = StartupState {
        backup: backup_info(dir),
        ..StartupState::default()
    };
    if let Some(transaction) = load_transaction(dir) {
        if version_reaches_transaction(current_version, &transaction.target_version) {
            state.installed_version = Some(transaction.target_version.clone());
            remove_pending_record(dir, &mounts);
            clear_transaction(dir);
            state.backup = backup_info(dir);
        }
    }
    if state.installed_version.is_none() {
        state.candidate = read_pending(dir, current_version, &mounts);
    }
    state
}

/// 清理超过保留期的临时下载文件、待安装记录与候选。不删除正在挂载的 DMG，
/// 也不删除未知目录内的文件。
pub fn cleanup_stale(updates: &Path) {
    let mounts = current_mounts(updates);
    cleanup_stale_with_mounts(updates, &mounts);
}

fn cleanup_stale_with_mounts(updates: &Path, mounts: &MountedSnapshot) {
    let Ok(entries) = fs::read_dir(updates) else {
        return;
    };
    let now = SystemTime::now();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        let path = entry.path();
        let metadata = match fs::symlink_metadata(&path) {
            Ok(metadata) => metadata,
            Err(_) => continue,
        };
        if metadata.file_type().is_dir() {
            // 只清理已不再挂载的空 mount-* 目录；挂载中的目录保留给 Finder 使用。
            if name.starts_with("mount-")
                && mounts.available
                && !mounts.contains_mount_point(&path)
            {
                let _ = fs::remove_dir(&path);
            }
            continue;
        }
        if !metadata.file_type().is_file() {
            continue;
        }
        if name == PENDING_FILE {
            continue;
        }
        let age = metadata
            .modified()
            .ok()
            .and_then(|modified| now.duration_since(modified).ok())
            .unwrap_or_default();
        let stale = if name.starts_with(".dsh-update-") {
            age >= Duration::from_secs(60 * 60)
        } else if name.ends_with(".dmg") {
            age >= CANDIDATE_TTL
        } else {
            false
        };
        let may_delete = if name.ends_with(".dmg") {
            mounts.available && !mounts.contains_image(&path)
        } else {
            true
        };
        if stale && may_delete {
            let _ = fs::remove_file(&path);
        }
    }
    let pending = updates.join(PENDING_FILE);
    if let Ok(text) = fs::read_to_string(&pending)
        && let Ok(record) = serde_json::from_str::<PendingRecord>(&text)
        && now_epoch().saturating_sub(record.created_at) > CANDIDATE_TTL.as_secs()
    {
        remove_pending_record(updates, mounts);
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

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MountedSnapshot {
    /// 是否能可靠读取当前挂载表；macOS 上 `hdiutil info` 失败时为 false，此时
    /// 保守地不删除任何 DMG 或挂载目录。
    pub available: bool,
    pub images: Vec<PathBuf>,
    pub mount_points: Vec<PathBuf>,
}

impl Default for MountedSnapshot {
    fn default() -> Self {
        Self {
            available: true,
            images: Vec::new(),
            mount_points: Vec::new(),
        }
    }
}

fn same_path(left: &Path, right: &Path) -> bool {
    left == right
        || match (fs::canonicalize(left), fs::canonicalize(right)) {
            (Ok(left), Ok(right)) => left == right,
            _ => false,
        }
}

impl MountedSnapshot {
    pub fn contains_image(&self, path: &Path) -> bool {
        self.images.iter().any(|image| same_path(image, path))
    }

    pub fn contains_mount_point(&self, path: &Path) -> bool {
        self.mount_points.iter().any(|mount| same_path(mount, path))
    }
}

fn collect_plist_paths(value: &serde_json::Value, key: &str, output: &mut Vec<PathBuf>) {
    match value {
        serde_json::Value::Object(map) => {
            if let Some(path) = map.get(key).and_then(|value| value.as_str())
                && !path.trim().is_empty()
            {
                output.push(PathBuf::from(path));
            }
            for value in map.values() {
                collect_plist_paths(value, key, output);
            }
        }
        serde_json::Value::Array(items) => {
            for value in items {
                collect_plist_paths(value, key, output);
            }
        }
        _ => {}
    }
}

/// 解析 `hdiutil info -plist` 的 JSON 表示，提取本次挂载的镜像路径与挂载点。
pub fn parse_hdiutil_info(json: &serde_json::Value) -> MountedSnapshot {
    let mut snapshot = MountedSnapshot::default();
    collect_plist_paths(json, "image-path", &mut snapshot.images);
    collect_plist_paths(json, "mount-point", &mut snapshot.mount_points);
    snapshot
}

#[cfg(target_os = "macos")]
fn current_mounts(updates: &Path) -> MountedSnapshot {
    match macos::hdiutil_info(updates) {
        Some(json) => parse_hdiutil_info(&json),
        None => MountedSnapshot {
            available: false,
            ..MountedSnapshot::default()
        },
    }
}

#[cfg(not(target_os = "macos"))]
fn current_mounts(_updates: &Path) -> MountedSnapshot {
    MountedSnapshot::default()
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
    let previous = expected.current_bundle_version.ok_or_else(|| {
        InstallError::new(
            InstallErrorKind::BundleIdentity,
            "cannot determine the installed app bundle build",
        )
    })?;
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

/// 候选应用必须是 Developer ID 签名、启用 Hardened Runtime 且 Team 一致。
///
/// `expected_team` 来自发行构建固定的 `DSH_EXPECTED_TEAM_ID`：
/// - 已固定：候选必须属于该 Team；当前安装已有 Team 时也必须与之相同；
/// - 未固定：只允许当前安装与候选同 Team 的升级；ad-hoc 旧安装没有 Team，
///   fail-closed 要求用户手工安装一次带固定 Team 的新版，禁止应用内跨 Team 迁移。
pub fn validate_candidate_identity(
    candidate: &CodeSignDetails,
    current: Option<&CodeSignDetails>,
) -> Result<(), InstallError> {
    validate_candidate_identity_with_expected(candidate, current, expected_team_id())
}

pub fn validate_candidate_identity_with_expected(
    candidate: &CodeSignDetails,
    current: Option<&CodeSignDetails>,
    expected_team: Option<&str>,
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
    let authority_matches_team = candidate.authorities.iter().any(|authority| {
        authority.starts_with("Developer ID Application:")
            && authority.trim_end().ends_with(&format!("({team})"))
    });
    if !authority_matches_team {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer Developer ID certificate does not match its team identifier",
        ));
    }
    if !candidate.hardened_runtime {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "installer does not enable the Hardened Runtime",
        ));
    }
    if let Some(expected) = expected_team {
        if team != expected {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                format!(
                    "installer Developer ID team {team} does not match the expected published team {expected}"
                ),
            ));
        }
        if let Some(current_team) = current.and_then(CodeSignDetails::team)
            && current_team != expected
        {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                format!(
                    "installed app Developer ID team {current_team} does not match the expected published team {expected}"
                ),
            ));
        }
    } else if let Some(current_team) = current.and_then(CodeSignDetails::team) {
        if current_team != team {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                "installer Developer ID team does not match the installed app",
            ));
        }
    } else {
        return Err(InstallError::new(
            InstallErrorKind::Signature,
            "this build does not pin a Developer ID team; install the signed release manually",
        ));
    }
    Ok(())
}

/// 校验 codesign 输出的 designated requirement 绑定到固定 Team 与 Bundle ID。
pub fn requirement_matches_identity(output: &str, identifier: Option<&str>, team: &str) -> bool {
    if !output.contains("designated =>") || !output.contains("anchor apple generic") {
        return false;
    }
    if let Some(identifier) = identifier
        && !output.contains(&format!("identifier \"{identifier}\""))
    {
        return false;
    }
    let quoted = format!("subject.OU] = \"{team}\"");
    let bare = format!("subject.OU] = {team}");
    output.contains(&quoted) || output.contains(&bare)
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

// ------------------------------------------------------------------ macOS 系统交接

#[cfg(target_os = "macos")]
mod macos {
    use super::*;
    use std::{
        process::{Command, Stdio},
        thread,
    };

    const COMMAND_TIMEOUT: Duration = Duration::from_secs(30);
    const BACKUP_TIMEOUT: Duration = Duration::from_secs(180);

    pub(super) fn command_output(
        program: &str,
        args: &[&str],
    ) -> Result<(bool, String), InstallError> {
        command_output_timeout(program, args, COMMAND_TIMEOUT)
    }

    /// 运行外部系统命令并设置超时，避免 hdiutil/codesign/spctl 卡住时 UI 永久停在
    /// “正在安装”。超时或无法启动工具会返回可读分类错误，而不是静默挂起。
    pub(super) fn command_output_timeout(
        program: &str,
        args: &[&str],
        timeout: Duration,
    ) -> Result<(bool, String), InstallError> {
        let mut child = Command::new(program)
            .args(args)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .map_err(|error| {
                let kind = if error.kind() == std::io::ErrorKind::NotFound {
                    InstallErrorKind::Tooling
                } else {
                    InstallErrorKind::Internal
                };
                InstallError::new(kind, format!("run {program}: {}", error.kind()))
            })?;
        let stdout_pipe = child.stdout.take();
        let stderr_pipe = child.stderr.take();
        let stdout_thread = stdout_pipe.map(|mut pipe| {
            thread::spawn(move || {
                let mut buffer = Vec::new();
                let _ = pipe.read_to_end(&mut buffer);
                buffer
            })
        });
        let stderr_thread = stderr_pipe.map(|mut pipe| {
            thread::spawn(move || {
                let mut buffer = Vec::new();
                let _ = pipe.read_to_end(&mut buffer);
                buffer
            })
        });
        let deadline = Instant::now() + timeout;
        let status = loop {
            match child.try_wait() {
                Ok(Some(status)) => break status,
                Ok(None) => {
                    if Instant::now() >= deadline {
                        let _ = child.kill();
                        let _ = child.wait();
                        if let Some(thread) = stdout_thread {
                            let _ = thread.join();
                        }
                        if let Some(thread) = stderr_thread {
                            let _ = thread.join();
                        }
                        return Err(InstallError::new(
                            InstallErrorKind::Timeout,
                            format!("{program} did not finish within {}s", timeout.as_secs()),
                        ));
                    }
                    thread::sleep(Duration::from_millis(20));
                }
                Err(error) => {
                    let _ = child.kill();
                    let _ = child.wait();
                    return Err(InstallError::new(
                        InstallErrorKind::Internal,
                        format!("wait for {program}: {}", error.kind()),
                    ));
                }
            }
        };
        let stdout = stdout_thread
            .and_then(|thread| thread.join().ok())
            .unwrap_or_default();
        let stderr = stderr_thread
            .and_then(|thread| thread.join().ok())
            .unwrap_or_default();
        let mut text = String::from_utf8_lossy(&stdout).into_owned();
        if !stderr.is_empty() {
            if !text.is_empty() && !text.ends_with('\n') {
                text.push('\n');
            }
            text.push_str(&String::from_utf8_lossy(&stderr));
        }
        Ok((status.success(), text))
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

    pub(super) fn bundle_info_at(app: &Path) -> Result<BundleInfo, InstallError> {
        let info_path = app.join("Contents/Info.plist");
        let metadata = fs::symlink_metadata(&info_path).map_err(|_| {
            InstallError::new(
                InstallErrorKind::BundleIdentity,
                "installer is missing Contents/Info.plist",
            )
        })?;
        if !metadata.file_type().is_file() {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                "Contents/Info.plist is not a regular file",
            ));
        }
        let canonical_app =
            fs::canonicalize(app).map_err(|error| io_error(error, "resolve app bundle"))?;
        let canonical_info =
            fs::canonicalize(&info_path).map_err(|error| io_error(error, "resolve Info.plist"))?;
        let contents = canonical_app.join("Contents");
        if canonical_info.parent() != Some(contents.as_path()) {
            return Err(InstallError::new(
                InstallErrorKind::BundleIdentity,
                "Contents/Info.plist resolves outside the app bundle",
            ));
        }
        let json = plist_json(&canonical_info)?;
        parse_bundle_info(&json)
    }

    fn current_bundle_info() -> (Option<u64>, Option<CodeSignDetails>) {
        let Some(bundle) = current_app_bundle() else {
            return (None, None);
        };
        let version = bundle_info_at(&bundle)
            .ok()
            .map(|info| info.bundle_version);
        let identity = command_output(
            "/usr/bin/codesign",
            &["-dv", "--verbose=4", &bundle.to_string_lossy()],
        )
        .ok()
        .map(|(_, text)| parse_codesign_details(&text));
        (version, identity)
    }

    struct CurrentApp {
        bundle: PathBuf,
        info: BundleInfo,
    }

    fn current_app_snapshot() -> Result<Option<CurrentApp>, InstallError> {
        let Some(bundle) = current_app_bundle() else {
            return Ok(None);
        };
        let info = bundle_info_at(&bundle).map_err(|error| {
            InstallError::new(
                InstallErrorKind::Backup,
                format!("cannot read the installed app before backup: {}", error.detail),
            )
        })?;
        Ok(Some(CurrentApp { bundle, info }))
    }

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    struct FileIdentity {
        dev: u64,
        ino: u64,
        len: u64,
        mtime: i64,
        mtime_nsec: i64,
    }

    fn file_identity(path: &Path) -> Result<FileIdentity, InstallError> {
        let metadata = fs::metadata(path).map_err(|error| io_error(error, "inspect installer"))?;
        Ok(FileIdentity {
            dev: metadata.dev(),
            ino: metadata.ino(),
            len: metadata.len(),
            mtime: metadata.mtime(),
            mtime_nsec: metadata.mtime_nsec(),
        })
    }

    pub(super) fn hdiutil_info(scratch: &Path) -> Option<serde_json::Value> {
        let (success, text) = command_output("/usr/bin/hdiutil", &["info", "-plist"]).ok()?;
        if !success {
            return None;
        }
        let mut file = tempfile::Builder::new()
            .prefix(".hdiutil-info-")
            .tempfile_in(scratch)
            .ok()?;
        std::io::Write::write_all(file.as_file_mut(), text.as_bytes()).ok()?;
        let path_text = file.path().to_string_lossy().into_owned();
        let (converted, json_text) =
            command_output("/usr/bin/plutil", &["-convert", "json", "-o", "-", &path_text]).ok()?;
        if !converted {
            return None;
        }
        serde_json::from_str(&json_text).ok()
    }

    fn stapler_validate(path: &Path) -> Result<bool, InstallError> {
        let path_text = path.to_string_lossy().into_owned();
        if let Some(program) = [
            "/usr/bin/stapler",
            "/Library/Developer/CommandLineTools/usr/bin/stapler",
        ]
        .into_iter()
        .find(|candidate| Path::new(candidate).is_file())
        {
            let (success, _) = command_output(program, &["validate", "-v", &path_text])?;
            return Ok(success);
        }
        if Path::new("/usr/bin/xcrun").is_file() {
            let (success, output) =
                command_output("/usr/bin/xcrun", &["stapler", "validate", "-v", &path_text])?;
            if !success
                && (output.contains("unable to find utility")
                    || output.contains("developer tools")
                    || output.contains("SDK"))
            {
                return Err(InstallError::new(
                    InstallErrorKind::Tooling,
                    "stapler validation tool is unavailable; install the Xcode Command Line Tools",
                ));
            }
            return Ok(success);
        }
        Err(InstallError::new(
            InstallErrorKind::Tooling,
            "stapler validation tool is unavailable; install the Xcode Command Line Tools",
        ))
    }

    fn create_backup(updates: &Path, current: &CurrentApp) -> Result<BackupInfo, InstallError> {
        let dir = updates.join(BACKUP_DIR);
        fs::create_dir_all(&dir).map_err(|error| io_error(error, "create backup directory"))?;
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))
            .map_err(|error| io_error(error, "restrict backup directory"))?;
        let dest = dir.join(BACKUP_APP_NAME);
        if let Ok(existing) = bundle_info_at(&dest)
            && existing.bundle_id == current.info.bundle_id
            && existing.short_version == current.info.short_version
            && existing.bundle_version == current.info.bundle_version
        {
            return Ok(BackupInfo {
                version: Some(existing.short_version),
                bundle_version: Some(existing.bundle_version),
                path: dest,
            });
        }
        if dest.exists() {
            fs::remove_dir_all(&dest).map_err(|error| io_error(error, "replace old backup"))?;
        }
        let source_text = current.bundle.to_string_lossy().into_owned();
        let dest_text = dest.to_string_lossy().into_owned();
        let (ok, output) = command_output_timeout(
            "/usr/bin/ditto",
            &[&source_text, &dest_text],
            BACKUP_TIMEOUT,
        )?;
        if !ok {
            let _ = fs::remove_dir_all(&dest);
            return Err(InstallError::new(
                InstallErrorKind::Backup,
                format!(
                    "could not back up the installed app: {}",
                    output.trim().chars().take(160).collect::<String>()
                ),
            ));
        }
        let copied = match bundle_info_at(&dest) {
            Ok(info)
                if info.bundle_id == current.info.bundle_id
                    && info.short_version == current.info.short_version
                    && info.bundle_version == current.info.bundle_version =>
            {
                info
            }
            _ => {
                let _ = fs::remove_dir_all(&dest);
                return Err(InstallError::new(
                    InstallErrorKind::Backup,
                    "the previous-version backup did not preserve the app identity",
                ));
            }
        };
        let source_text = source_text.as_str();
        let dest_text = dest_text.as_str();
        if let Ok((true, _)) =
            command_output("/usr/bin/codesign", &["--verify", "--deep", "--strict", source_text])
            && !matches!(
                command_output("/usr/bin/codesign", &["--verify", "--deep", "--strict", dest_text]),
                Ok((true, _))
            )
        {
            let _ = fs::remove_dir_all(&dest);
            return Err(InstallError::new(
                InstallErrorKind::Backup,
                "the previous-version backup signature verification failed",
            ));
        }
        Ok(BackupInfo {
            version: Some(copied.short_version),
            bundle_version: Some(copied.bundle_version),
            path: dest,
        })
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

    fn validate_macos_directory(app: &Path) -> Result<(), InstallError> {
        let directory = app.join("Contents/MacOS");
        let entries = fs::read_dir(&directory)
            .map_err(|error| io_error(error, "list app executables"))?;
        let expected = [EXPECTED_EXECUTABLE, EXPECTED_CLI];
        let mut seen = Vec::new();
        for entry in entries {
            let entry = entry.map_err(|error| io_error(error, "read app executable entry"))?;
            let name = entry.file_name().to_string_lossy().into_owned();
            if name == ".DS_Store" {
                continue;
            }
            let metadata = fs::symlink_metadata(entry.path())
                .map_err(|error| io_error(error, "inspect app executable"))?;
            if !metadata.file_type().is_file() {
                return Err(InstallError::new(
                    InstallErrorKind::BundleIdentity,
                    format!("Contents/MacOS/{name} is not a regular file"),
                ));
            }
            if !expected.contains(&name.as_str()) {
                return Err(InstallError::new(
                    InstallErrorKind::BundleIdentity,
                    format!("unexpected executable Contents/MacOS/{name}"),
                ));
            }
            seen.push(name);
        }
        for name in expected {
            if !seen.iter().any(|item| item == name) {
                return Err(InstallError::new(
                    InstallErrorKind::BundleIdentity,
                    format!("installer is missing Contents/MacOS/{name}"),
                ));
            }
        }
        Ok(())
    }

    fn validate_nested_cli_identity(app: &Path, team: &str) -> Result<(), InstallError> {
        let path = app.join("Contents/MacOS").join(EXPECTED_CLI);
        let path_text = path.to_string_lossy().into_owned();
        let (_, details_output) =
            command_output("/usr/bin/codesign", &["-dv", "--verbose=4", &path_text])?;
        let details = parse_codesign_details(&details_output);
        if !details.is_developer_id()
            || !details.hardened_runtime
            || details.team() != Some(team)
        {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                "nested dshctl signature, Hardened Runtime or team does not match the app",
            ));
        }
        let (_, requirement_output) =
            command_output("/usr/bin/codesign", &["-d", "-r-", "--verbose=2", &path_text])?;
        if !requirement_matches_identity(&requirement_output, None, team) {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                "nested dshctl designated requirement is not bound to the expected team",
            ));
        }
        Ok(())
    }

    #[derive(Clone, Copy, Debug, PartialEq, Eq)]
    struct VerifiedApp {
        bundle_version: u64,
    }

    /// 校验挂载镜像内的唯一预期 `.app`；只读挂载，不修改内容或 xattr。
    fn verify_mounted_app(
        mount_point: &Path,
        candidate: &Candidate,
    ) -> Result<VerifiedApp, InstallError> {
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
        let info = bundle_info_at(&app_path)?;
        let bundle_version = info.bundle_version;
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
        validate_macos_directory(&app_path)?;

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
        let candidate_team = candidate_identity
            .team()
            .ok_or_else(|| {
                InstallError::new(
                    InstallErrorKind::Signature,
                    "installer signature has no Developer ID team",
                )
            })?
            .to_owned();
        let (_, requirement_output) =
            command_output("/usr/bin/codesign", &["-d", "-r-", "--verbose=2", &app_text])?;
        if !requirement_matches_identity(
            &requirement_output,
            Some(APP_BUNDLE_ID),
            &candidate_team,
        ) {
            return Err(InstallError::new(
                InstallErrorKind::Signature,
                "installer designated requirement is not bound to the app identity and team",
            ));
        }
        validate_nested_cli_identity(&app_path, &candidate_team)?;

        let (gatekeeper_ok, gatekeeper_output) =
            command_output("/usr/sbin/spctl", &["-a", "-vv", "-t", "exec", &app_text])?;
        if !gatekeeper_accepted(gatekeeper_ok, &gatekeeper_output) {
            return Err(InstallError::new(
                InstallErrorKind::Gatekeeper,
                "Gatekeeper did not accept the installer as a notarized Developer ID app",
            ));
        }
        for path in [&app_path, &candidate.path] {
            let stapled = stapler_validate(path)?;
            if !stapled {
                return Err(InstallError::new(
                    InstallErrorKind::Gatekeeper,
                    "installer is not notarized and stapled",
                ));
            }
        }
        Ok(VerifiedApp { bundle_version })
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
        let Some(json) = hdiutil_info(scratch) else {
            return;
        };
        let mount = mount_path.to_string_lossy();
        if let Some(device) = find_device_for_mount(&json, &mount) {
            let _ = command_output("/usr/bin/hdiutil", &["detach", &device]);
        }
    }

    fn mount_read_only(
        candidate: &Candidate,
        updates: &Path,
    ) -> Result<(MountGuard, VerifiedApp), InstallError> {
        let mount_dir = tempfile::Builder::new()
            .prefix("mount-")
            .tempdir_in(updates)
            .map_err(|error| io_error(error, "create private mount point"))?;
        // 成功后保持挂载与目录，直到用户推出映像；失败时由 guard 清理。
        let mount_path = mount_dir.keep();
        let mount_path = match fs::canonicalize(&mount_path) {
            Ok(path) => path,
            Err(error) => {
                let _ = fs::remove_dir(&mount_path);
                return Err(io_error(error, "resolve private mount point"));
            }
        };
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
        let verified = match verify_mounted_app(&guard.mount_point, candidate) {
            Ok(verified) => verified,
            Err(error) => {
                drop(guard);
                return Err(error);
            }
        };
        Ok((guard, verified))
    }

    pub fn install_with_finder(candidate: &Candidate) -> Result<(), InstallError> {
        let updates = ensure_updates_dir()?;
        let _lock = try_lock_in(&updates)?;
        let identity_before = file_identity(&candidate.path)?;
        verify_file_digest(&candidate.path, &candidate.sha256)?;
        let current = current_app_snapshot()?;
        let backup = match &current {
            Some(app) => Some(create_backup(&updates, app)?),
            None => None,
        };
        let (mut guard, verified) = mount_read_only(candidate, &updates)?;
        let identity_after = file_identity(&candidate.path)?;
        if identity_before != identity_after {
            drop(guard);
            return Err(InstallError::new(
                InstallErrorKind::Checksum,
                "installer file changed while mounting",
            ));
        }
        let transaction = InstallTransaction {
            target_version: candidate.version().to_owned(),
            target_bundle_version: Some(verified.bundle_version),
            previous_version: current.as_ref().map(|app| app.info.short_version.clone()),
            previous_bundle_version: current.as_ref().map(|app| app.info.bundle_version),
            backup_path: backup.as_ref().map(|info| info.path.clone()),
            mount_device: Some(guard.device.clone()),
            mount_point: Some(guard.mount_point.clone()),
            handed_off_at: now_epoch(),
        };
        if let Err(error) = write_transaction(&updates, &transaction) {
            drop(guard);
            return Err(error);
        }
        let mount_text = guard.mount_point.to_string_lossy().into_owned();
        match command_output("/usr/bin/open", &["-a", "Finder", &mount_text]) {
            Ok((true, _)) => {
                // Finder 已打开：保持挂载由用户完成复制并推出。
                guard.keep = true;
                Ok(())
            }
            Ok((false, output)) => {
                clear_transaction(&updates);
                drop(guard);
                Err(InstallError::new(
                    InstallErrorKind::Finder,
                    format!(
                        "Finder could not open the installer window: {}",
                        output.trim().chars().take(160).collect::<String>()
                    ),
                ))
            }
            Err(error) => {
                clear_transaction(&updates);
                drop(guard);
                Err(error)
            }
        }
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

/// 在 Finder 中显示上一版本备份，用户可手动拖回 Applications 恢复旧版。
#[cfg(target_os = "macos")]
pub fn reveal_backup_in_finder() -> Result<(), InstallError> {
    let dir = updates_dir().map_err(|error| {
        InstallError::new(
            InstallErrorKind::Io,
            format!("locate updates directory: {error:#}"),
        )
    })?;
    let Some(backup) = backup_info(&dir) else {
        return Err(InstallError::new(
            InstallErrorKind::Io,
            "no previous-version backup is available",
        ));
    };
    let path_text = backup.path.to_string_lossy().into_owned();
    let (success, output) =
        macos::command_output("/usr/bin/open", &["-R", &path_text])?;
    if !success {
        return Err(InstallError::new(
            InstallErrorKind::Finder,
            format!(
                "could not reveal the backup in Finder: {}",
                output.trim().chars().take(160).collect::<String>()
            ),
        ));
    }
    Ok(())
}

#[cfg(not(target_os = "macos"))]
pub fn reveal_backup_in_finder() -> Result<(), InstallError> {
    Err(InstallError::new(
        InstallErrorKind::Unsupported,
        "previous-version backup is only available on macOS",
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const RELEASE_PAGE: &str = "https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19";
    const DMG_NAME: &str = "DSH-Connect-0.6.19-macos-universal.dmg";
    const SHA_NAME: &str = "DSH-Connect-0.6.19-macos-universal.dmg.sha256";

    fn asset(name: &str) -> Asset {
        Asset {
            name: name.into(),
            url: format!(
                "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/{name}"
            ),
        }
    }

    fn assets() -> Vec<Asset> {
        vec![
            asset("DSH-Connect-0.6.19-cli-macos-universal.tar.gz"),
            asset(DMG_NAME),
            asset(SHA_NAME),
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
        assert_eq!(candidate.tag, "desktop-v0.6.19");
        assert_eq!(
            candidate.download_url,
            format!(
                "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/{DMG_NAME}"
            )
        );
        assert_eq!(candidate.checksum_url, format!("{}.sha256", candidate.download_url));
    }

    #[test]
    fn single_arch_fallback_requires_exact_name_and_current_arch() {
        let arch_name = "DSH-Connect-0.6.19-macos-arm64.dmg";
        let assets = vec![
            asset(arch_name),
            asset(&format!("{arch_name}.sha256")),
            asset("DSH-Connect-0.6.19-macos-x86_64.dmg"),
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
        list.retain(|entry| entry.name != SHA_NAME);
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::MissingChecksum)
        );

        let mut list = assets();
        list.push(asset(DMG_NAME));
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::DuplicateAsset)
        );

        let mut list = assets();
        list.push(asset(SHA_NAME));
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
            Err(ManualReason::DuplicateAsset)
        );

        let wrong_platform = vec![
            asset("DSH-Connect-0.6.19-linux-x86_64.tar.gz"),
            asset("DSH-Connect-0.6.19-linux-x86_64.tar.gz.sha256"),
        ];
        assert_eq!(
            select_macos_asset(RELEASE_PAGE, "0.6.19", &wrong_platform, "arm64"),
            Err(ManualReason::MissingAsset)
        );

        let prerelease = "https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19-rc.1";
        assert_eq!(
            select_macos_asset(prerelease, "0.6.19-rc.1", &[], "arm64"),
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
                "https://evil.example/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19",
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
            parse_release_tag(RELEASE_PAGE).map(|(tag, _)| tag),
            Some("desktop-v0.6.19")
        );
        for url in [
            "https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19-rc.1",
            "http://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19",
            "https://github.com:8443/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19",
            "https://github.com/other/repo/releases/tag/desktop-v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19?x=1",
            "https://user@github.com/BBBOND/DSH-Connect/releases/tag/desktop-v0.6.19",
            "https://github.com/BBBOND/DSH-Connect/releases/tag/a/b",
        ] {
            assert!(parse_release_tag(url).is_none(), "{url}");
        }
    }

    #[test]
    fn untrusted_dmg_or_checksum_disables_in_app_download() {
        for name in [DMG_NAME, SHA_NAME] {
            let mut list = assets();
            let entry = list.iter_mut().find(|asset| asset.name == name).unwrap();
            entry.url = entry.url.replace("desktop-v", "cli-v");
            assert_eq!(
                select_macos_asset(RELEASE_PAGE, "0.6.19", &list, "arm64"),
                Err(ManualReason::InvalidAsset)
            );
        }
    }

    #[test]
    fn known_migration_tags_keep_the_original_download_paths() {
        for version in ["0.7.0", "0.6.18"] {
            let page = format!("{}v{version}", releases::TAG_PAGE);
            let dmg = format!("DSH-Connect-{version}-macos-universal.dmg");
            let assets = [dmg.clone(), format!("{dmg}.sha256")].map(|name| Asset {
                url: format!(
                    "https://github.com/BBBOND/DSH-Connect/releases/download/v{version}/{name}"
                ),
                name,
            });
            let selected = select_macos_asset(&page, version, &assets, "arm64").unwrap();
            assert_eq!(selected.version, version);
            assert_eq!(selected.tag, format!("v{version}"));
            assert_eq!(selected.download_url, assets[0].url);
        }
    }

    #[test]
    fn modified_installer_fails_digest_recheck() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join(DMG_NAME);
        fs::write(&path, b"verified").unwrap();
        let expected = hex(&Sha256::digest(b"verified"));
        verify_file_digest(&path, &expected).unwrap();
        fs::write(&path, b"modified").unwrap();
        assert_eq!(
            verify_file_digest(&path, &expected).unwrap_err().kind,
            InstallErrorKind::Checksum
        );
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
            "https://github.com/other/repo/releases/download/desktop-v0.6.19/x.dmg",
            "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/x.dmg?x=1",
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
                current_bundle_version: None,
                macos_version: Some((14, 0, 0)),
            }
        )
        .is_err());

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
        let expected = Some("TEAM123456");
        assert!(validate_candidate_identity_with_expected(&candidate, None, expected).is_ok());
        assert!(validate_candidate_identity_with_expected(
            &candidate,
            Some(&candidate),
            expected
        )
        .is_ok());
        // 未固定 Team 时，同 Team 的已有安装仍可升级；没有当前 Team 的 ad-hoc
        // 或无当前安装身份必须 fail-closed，不能跨 Team 迁移。
        assert!(validate_candidate_identity_with_expected(
            &candidate,
            Some(&candidate),
            None
        )
        .is_ok());
        assert!(validate_candidate_identity_with_expected(&candidate, None, None).is_err());
        assert!(validate_candidate_identity_with_expected(
            &candidate,
            None,
            Some("OTHERTEAM1")
        )
        .is_err());

        let mut other_team = parse_codesign_details(&output.replace("TEAM123456", "OTHERTEAM1"));
        other_team.authorities[0] = "Developer ID Application: Example (OTHERTEAM1)".into();
        assert!(validate_candidate_identity_with_expected(
            &other_team,
            Some(&candidate),
            expected
        )
        .is_err());
        assert!(validate_candidate_identity_with_expected(
            &other_team,
            Some(&other_team),
            Some("TEAM123456")
        )
        .is_err());

        let mut mismatched_authority = candidate.clone();
        mismatched_authority.authorities[0] =
            "Developer ID Application: Example (OTHERTEAM1)".into();
        assert!(validate_candidate_identity_with_expected(
            &mismatched_authority,
            None,
            expected
        )
        .is_err());

        let ad_hoc = parse_codesign_details(
            "Identifier=com.bbbond.dsh-desktop\nTeamIdentifier=not set\nSignature=adhoc\n",
        );
        assert!(!ad_hoc.is_developer_id());
        assert!(validate_candidate_identity_with_expected(&ad_hoc, None, expected).is_err());

        let no_runtime = parse_codesign_details(
            "Identifier=com.bbbond.dsh-desktop\nTeamIdentifier=TEAM123456\nAuthority=Developer ID Application: Example (TEAM123456)\nflags=0x0\n",
        );
        assert!(!no_runtime.hardened_runtime);
        assert!(validate_candidate_identity_with_expected(&no_runtime, None, expected).is_err());
    }

    #[test]
    fn designated_requirement_must_bind_team_and_identifier() {
        let req = "Executable=/tmp/DSH Connect.app/Contents/MacOS/dsh-desktop\n\
designated => identifier \"com.bbbond.dsh-desktop\" and anchor apple generic \
and certificate 1[field.1.2.840.113635.100.6.2.6] /* exists */ \
and certificate leaf[field.1.2.840.113635.100.6.1.13] /* exists */ \
and certificate leaf[subject.OU] = \"TEAM123456\"\n";
        assert!(requirement_matches_identity(
            req,
            Some(APP_BUNDLE_ID),
            "TEAM123456"
        ));
        assert!(requirement_matches_identity(req, None, "TEAM123456"));
        assert!(!requirement_matches_identity(
            req,
            Some(APP_BUNDLE_ID),
            "OTHERTEAM1"
        ));
        assert!(!requirement_matches_identity(
            req,
            Some("com.example.other"),
            "TEAM123456"
        ));
        assert!(!requirement_matches_identity(
            "designated => identifier \"com.bbbond.dsh-desktop\" and anchor apple",
            Some(APP_BUNDLE_ID),
            "TEAM123456"
        ));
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
    fn stale_pending_candidates_are_cleaned_after_superseded_version() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-updates-test-")
            .tempdir()
            .unwrap();
        let path = dir.path().join("candidate.dmg");
        fs::write(&path, b"dmg").unwrap();
        let record = PendingRecord {
            version: "0.6.19".into(),
            tag: "desktop-v0.6.19".into(),
            asset_name: "candidate.dmg".into(),
            checksum_name: "candidate.dmg.sha256".into(),
            download_url: "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/candidate.dmg".into(),
            checksum_url: "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/candidate.dmg.sha256".into(),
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

    fn pending_record(path: &Path, created_at: u64) -> PendingRecord {
        PendingRecord {
            version: "0.6.19".into(),
            tag: "desktop-v0.6.19".into(),
            asset_name: path
                .file_name()
                .and_then(|name| name.to_str())
                .unwrap_or("candidate.dmg")
                .into(),
            checksum_name: SHA_NAME.into(),
            download_url: "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/x.dmg"
                .into(),
            checksum_url:
                "https://github.com/BBBOND/DSH-Connect/releases/download/desktop-v0.6.19/x.dmg.sha256".into(),
            arch: "universal".into(),
            sha256: "0".repeat(64),
            path: path.to_path_buf(),
            release_url: RELEASE_PAGE.into(),
            created_at,
        }
    }

    #[test]
    fn hdiutil_info_extracts_mounted_images_and_mount_points() {
        let json = json!({
            "images": [{
                "image-path": "/Users/example/Library/Application Support/DSH Desktop/updates/a.dmg",
                "system-entities": [
                    {"dev-entry": "/dev/disk4", "mount-point": ""},
                    {"dev-entry": "/dev/disk4s1", "mount-point": "/Users/example/Library/Application Support/DSH Desktop/updates/mount-1"}
                ]
            }]
        });
        let snapshot = parse_hdiutil_info(&json);
        assert!(snapshot.available);
        assert!(snapshot.contains_image(Path::new(
            "/Users/example/Library/Application Support/DSH Desktop/updates/a.dmg"
        )));
        assert!(snapshot.contains_mount_point(Path::new(
            "/Users/example/Library/Application Support/DSH Desktop/updates/mount-1"
        )));
        assert!(!snapshot.contains_image(Path::new("/tmp/other.dmg")));
    }

    #[test]
    fn cleanup_preserves_mounted_dmg_and_mount_directory() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-updates-test-")
            .tempdir()
            .unwrap();
        let dmg = dir.path().join("mounted.dmg");
        fs::write(&dmg, b"dmg").unwrap();
        let mount_dir = dir.path().join("mount-active");
        fs::create_dir(&mount_dir).unwrap();
        fs::write(
            dir.path().join(PENDING_FILE),
            serde_json::to_vec(&pending_record(&dmg, 1)).unwrap(),
        )
        .unwrap();
        let snapshot = MountedSnapshot {
            available: true,
            images: vec![dmg.clone()],
            mount_points: vec![mount_dir.clone()],
        };
        cleanup_stale_with_mounts(dir.path(), &snapshot);
        assert!(dmg.exists(), "mounted disk image must not be deleted");
        assert!(mount_dir.exists(), "active mount point directory must stay");
        assert!(!dir.path().join(PENDING_FILE).exists());

        // 不再挂载后，下一轮清理删除过期 DMG 与空 mount 目录。
        fs::write(
            dir.path().join(PENDING_FILE),
            serde_json::to_vec(&pending_record(&dmg, 1)).unwrap(),
        )
        .unwrap();
        cleanup_stale_with_mounts(dir.path(), &MountedSnapshot::default());
        assert!(!dmg.exists());
        assert!(!mount_dir.exists());
    }

    #[test]
    fn cleanup_keeps_dmg_when_mount_table_is_unavailable() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-updates-test-")
            .tempdir()
            .unwrap();
        let dmg = dir.path().join("candidate.dmg");
        fs::write(&dmg, b"dmg").unwrap();
        fs::write(
            dir.path().join(PENDING_FILE),
            serde_json::to_vec(&pending_record(&dmg, 1)).unwrap(),
        )
        .unwrap();
        let snapshot = MountedSnapshot {
            available: false,
            ..MountedSnapshot::default()
        };
        cleanup_stale_with_mounts(dir.path(), &snapshot);
        assert!(dmg.exists(), "unknown mount state must not delete DMG files");
    }

    #[test]
    fn candidate_deletion_is_confined_to_updates_directory() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-updates-test-")
            .tempdir()
            .unwrap();
        let outside_dir = tempfile::Builder::new()
            .prefix("dsh-outside-")
            .tempdir()
            .unwrap();
        let inside = dir.path().join("candidate.dmg");
        let outside = outside_dir.path().join("keep.dmg");
        fs::write(&inside, b"dmg").unwrap();
        fs::write(&outside, b"keep").unwrap();
        let mounts = MountedSnapshot::default();
        assert!(!remove_candidate_file(dir.path(), &outside, &mounts));
        assert!(outside.exists());
        assert!(remove_candidate_file(dir.path(), &inside, &mounts));
        assert!(!inside.exists());
    }

    #[test]
    fn version_reaches_transaction_target_only_when_installed_version_is_at_least_target() {
        assert!(!version_reaches_transaction("0.6.18", "0.6.19"));
        assert!(version_reaches_transaction("0.6.19", "0.6.19"));
        assert!(version_reaches_transaction("v0.6.20", "0.6.19"));
        assert!(!version_reaches_transaction("not-a-version", "0.6.19"));
    }

    #[test]
    fn update_lock_is_exclusive_until_released() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-update-lock-")
            .tempdir()
            .unwrap();
        let first = try_lock_in(dir.path()).expect("first lock");
        // 模拟其他线程启动子进程时，文件描述符在 exec 前短暂保留。
        let _inherited = first.file.try_clone().unwrap();
        assert!(matches!(
            try_lock_in(dir.path()),
            Err(InstallError {
                kind: InstallErrorKind::Busy,
                ..
            })
        ));
        drop(first);
        assert!(try_lock_in(dir.path()).is_ok());
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn command_output_times_out_and_kills_child() {
        let error = macos::command_output_timeout(
            "/bin/sh",
            &["-c", "sleep 5"],
            Duration::from_millis(80),
        )
        .unwrap_err();
        assert_eq!(error.kind, InstallErrorKind::Timeout);
    }

    #[test]
    fn install_transaction_roundtrips_and_is_cleared() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-txn-test-")
            .tempdir()
            .unwrap();
        let transaction = InstallTransaction {
            target_version: "0.6.19".into(),
            target_bundle_version: Some(6019),
            previous_version: Some("0.6.18".into()),
            previous_bundle_version: Some(6018),
            backup_path: Some(dir.path().join("backup/DSH Connect.app")),
            mount_device: Some("/dev/disk9s1".into()),
            mount_point: Some(dir.path().join("mount-1")),
            handed_off_at: 123,
        };
        write_transaction(dir.path(), &transaction).unwrap();
        assert_eq!(load_transaction(dir.path()), Some(transaction));
        clear_transaction(dir.path());
        assert_eq!(load_transaction(dir.path()), None);
    }

    #[test]
    fn startup_reconcile_keeps_candidate_until_new_version_really_runs() {
        let dir = tempfile::Builder::new()
            .prefix("dsh-reconcile-test-")
            .tempdir()
            .unwrap();
        let candidate = dir.path().join("DSH-Connect-0.6.19-macos-universal.dmg");
        fs::write(&candidate, b"dmg").unwrap();
        let mut record = pending_record(&candidate, now_epoch());
        record.version = "0.6.19".into();
        record.asset_name = "DSH-Connect-0.6.19-macos-universal.dmg".into();
        fs::write(
            dir.path().join(PENDING_FILE),
            serde_json::to_vec(&record).unwrap(),
        )
        .unwrap();
        let backup_dir = dir.path().join(BACKUP_DIR).join(BACKUP_APP_NAME);
        fs::create_dir_all(&backup_dir).unwrap();
        write_transaction(
            dir.path(),
            &InstallTransaction {
                target_version: "0.6.19".into(),
                target_bundle_version: Some(6019),
                previous_version: Some("0.6.18".into()),
                previous_bundle_version: Some(6018),
                backup_path: Some(backup_dir.clone()),
                mount_device: None,
                mount_point: None,
                handed_off_at: now_epoch(),
            },
        )
        .unwrap();

        // 旧版本仍在运行：候选、备份与事务都保留，等待用户完成拖入。
        let before = reconcile_startup_in(dir.path(), "0.6.18");
        assert!(before.installed_version.is_none());
        assert!(before.candidate.is_some());
        assert!(before.backup.is_some());
        assert!(candidate.exists());
        assert!(load_transaction(dir.path()).is_some());

        // 新版本真正启动后：确认已更新、清理候选与事务，旧版备份继续保留。
        let after = reconcile_startup_in(dir.path(), "0.6.19");
        assert_eq!(after.installed_version.as_deref(), Some("0.6.19"));
        assert!(after.candidate.is_none());
        assert!(after.backup.is_some());
        assert!(!candidate.exists());
        assert!(load_transaction(dir.path()).is_none());
        assert!(backup_dir.exists());
    }
}
