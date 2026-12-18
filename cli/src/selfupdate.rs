//! `dshctl self`：到 GitHub Release 检查本工具是否有新版，并支持自我更新。
//!
//! 按组件稳定标签查找新版，安装时仅信任对应 Release 中实际列出的资产。
//!
//! 发行包由本仓库的 Release 提供，命名约定为
//! `DSH-Connect-<版本>-cli-<平台>.tar.gz`，每个发行包都带有同名的
//! `.sha256` 校验文件。包内顶层是 `dshctl`，另外附带 LICENSE 等说明文件。

use std::{
    env::consts::{ARCH, OS},
    fs::{self, File},
    io::{self, Read, Write},
    os::unix::fs::PermissionsExt,
    path::Path,
    time::{Duration, Instant},
};

use anyhow::{Context, Result, bail, ensure};
use clap::Subcommand;
use flate2::read::MultiGzDecoder;
use serde::Serialize;
use sha2::{Digest, Sha256};
use tempfile::Builder;
use url::Url;

use crate::releases::{self, AssetError, Release};
use crate::state::hex;

/// 编译时的版本号，用来和 Release 比较。
const CURRENT: &str = env!("CARGO_PKG_VERSION");
const USER_AGENT: &str = concat!("dshctl/", env!("CARGO_PKG_VERSION"));
const PREFIX: &str = "cli-v";
const MAX_REDIRECTS: usize = 6;
const MAX_CHECKSUM: u64 = 4096;
const BINARY: &str = "dshctl";
const CHECKSUM_TIMEOUT: Duration = Duration::from_secs(30);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(30);
/// 等待响应头或单次读取的上限；大批量下载时按次重置读取预算。
const RESPONSE_TIMEOUT: Duration = Duration::from_secs(30);
const READ_TIMEOUT: Duration = Duration::from_secs(60);
const DOWNLOAD_TIMEOUT: Duration = Duration::from_secs(600);
/// 解包时 dshctl 自身的大小上限，防止被压缩炸弹撑爆内存。
const MAX_BINARY: u64 = 256 * 1024 * 1024;
/// 发行包下载大小上限，避免异常响应把临时目录写满。
const MAX_PACKAGE: u64 = 512 * 1024 * 1024;
/// GNU tar 长文件名或 pax 扩展头的长度上限。
const MAX_HEADER_DATA: u64 = 64 * 1024;
const BLOCK: usize = 512;

#[derive(Subcommand)]
pub enum Command {
    /// Report whether a newer dshctl release is available on GitHub.
    Check {
        /// Print a single JSON object.
        #[arg(long)]
        json: bool,
    },
    /// Download the latest release and replace this dshctl binary.
    Update {
        /// Only check whether a newer release exists.
        #[arg(long)]
        check: bool,
        /// Print a single JSON object.
        #[arg(long)]
        json: bool,
    },
}

/// `self check` 的输出结构；字段名保持兼容。
#[derive(Clone, Debug, Serialize)]
struct Status {
    current: String,
    latest: String,
    available: bool,
    release_url: String,
    assets: Vec<String>,
}

/// `self update --json` 在 `Status` 基础上多报一个是否真的替换了二进制。
#[derive(Serialize)]
struct UpdateReport {
    #[serde(flatten)]
    status: Status,
    updated: bool,
}

pub async fn run(command: Command) -> Result<()> {
    match command {
        Command::Check { json } => report(check(json).await, json),
        Command::Update {
            check: check_only,
            json,
        } => {
            // 镜像管理模式：在访问发布源或写盘前拒绝自更新；self check 仍可用。
            if crate::container::enabled() {
                return report(
                    Err(anyhow::anyhow!(crate::container::SELF_UPDATE_REJECTED)),
                    json,
                );
            }
            if check_only {
                report(check(json).await, json)
            } else {
                report(update(json).await, json)
            }
        }
    }
}

/// JSON 模式下的错误也走结构化输出，统一写到 stderr 并以非零码退出。
fn report(result: Result<()>, json: bool) -> Result<()> {
    match result {
        Ok(()) => Ok(()),
        Err(error) if json => {
            eprintln!("{}", serde_json::json!({ "error": format!("{error:#}") }));
            std::process::exit(1);
        }
        Err(error) => Err(error),
    }
}

async fn check(json: bool) -> Result<()> {
    let status = latest_status().await?;
    if json {
        println!("{}", serde_json::to_string(&status)?);
    } else if status.available {
        println!("发现新版本 {}，下载：{}", status.latest, status.release_url);
    } else {
        println!("dshctl {}（已是最新版本）", status.current);
    }
    Ok(())
}

async fn update(json: bool) -> Result<()> {
    ensure!(
        !crate::container::enabled(),
        "{}",
        crate::container::SELF_UPDATE_REJECTED
    );
    let release = latest_release().await?;
    let status = status(&current_version()?, &release);
    if !status.available {
        return print_update(&status, false, json);
    }

    let package = package_name(&release.version, OS, ARCH)?;
    let (archive, checksums) = package_urls(&release, &package)?;
    let target = std::env::current_exe()
        .context("定位当前 dshctl 可执行文件")?
        .canonicalize()
        .context("解析当前 dshctl 可执行文件路径")?;
    ensure!(
        !inside_app_bundle(&target),
        "{} 位于应用程序包内：直接替换会破坏应用签名，请下载新版 DMG 或通过桌面端更新",
        target.display()
    );

    let progress = Progress { json };
    progress.say(format!(
        "当前版本 {}，新版本 {}",
        status.current, status.latest
    ));
    progress.say(format!("正在下载 {package}"));

    tokio::task::spawn_blocking(move || install(&archive, &checksums, &package, &target, progress))
        .await
        .context("更新任务异常退出")??;

    print_update(&status, true, json)
}

fn print_update(status: &Status, updated: bool, json: bool) -> Result<()> {
    if json {
        println!(
            "{}",
            serde_json::to_string(&UpdateReport {
                status: status.clone(),
                updated,
            })?
        );
    } else if updated {
        println!("已更新到 {}；重新运行 dshctl 即可使用新版本", status.latest);
    } else {
        println!("dshctl {}（已是最新版本）", status.current);
    }
    Ok(())
}

async fn latest_status() -> Result<Status> {
    Ok(status(&current_version()?, &latest_release().await?))
}

async fn latest_release() -> Result<Release> {
    tokio::task::spawn_blocking(|| releases::latest(PREFIX))
        .await
        .context("GitHub 请求线程异常退出")?
}

fn current_version() -> Result<semver::Version> {
    semver::Version::parse(CURRENT).with_context(|| format!("解析编译时版本 {CURRENT}"))
}

fn status(current: &semver::Version, release: &Release) -> Status {
    Status {
        current: current.to_string(),
        latest: release.version.to_string(),
        available: release.version.cmp_precedence(current).is_gt(),
        release_url: release.page(),
        assets: release
            .assets
            .iter()
            .map(|asset| asset.name.clone())
            .collect(),
    }
}

/// 按平台和架构推导发行包名称；不支持的组合直接报错。
fn package_name(version: &semver::Version, os: &str, arch: &str) -> Result<String> {
    let platform = match (os, arch) {
        ("macos", "aarch64" | "x86_64") => "macos-universal",
        ("linux", "x86_64") => "linux-x86_64",
        ("linux", "aarch64") => "linux-aarch64",
        _ => bail!("不支持自动更新：当前平台 {os}/{arch} 没有对应的 CLI 发行包"),
    };
    Ok(format!("DSH-Connect-{version}-cli-{platform}.tar.gz"))
}

fn package_urls(release: &Release, package: &str) -> Result<(String, String)> {
    let lookup = |name: &str| {
        releases::asset_url(&release.assets, &release.tag, name)
            .map(str::to_owned)
            .map_err(|error| {
                let reason = match error {
                    AssetError::Missing => "缺少文件",
                    AssetError::Duplicate => "文件重复",
                    AssetError::Untrusted => "下载地址与仓库、标签或文件名不匹配",
                };
                anyhow::anyhow!("Release {} 的 {name} 无法使用：{reason}", release.tag)
            })
    };
    Ok((lookup(package)?, lookup(&format!("{package}.sha256"))?))
}

fn download_hop(initial: &Url, current: &Url, location: &str) -> Result<Url> {
    let next = current.join(location).context("无效的下载跳转")?;
    ensure!(
        next.scheme() == "https"
            && next.port().is_none()
            && next.username().is_empty()
            && next.password().is_none()
            && next.fragment().is_none()
            && (next == *initial
                || (next
                    .host_str()
                    .is_some_and(|host| releases::CDN_HOSTS.contains(&host))
                    && next.path() != "/")),
        "发行包跳转到不可信地址"
    );
    Ok(next)
}

/// 初始地址已由 package_urls 精确核对。每一跳使用无凭据请求，共用总时限。
fn asset_response(url: &str, subject: &str, timeout: Duration) -> Result<ureq::Body> {
    let initial = Url::parse(url)?;
    let mut current = initial.clone();
    let deadline = Instant::now() + timeout;
    let agent = download_agent();
    for _ in 0..=MAX_REDIRECTS {
        let remaining = deadline
            .checked_duration_since(Instant::now())
            .context("下载超时")?;
        let response = agent
            .get(current.as_str())
            .header("Accept", "application/octet-stream")
            .config()
            .timeout_global(Some(remaining))
            .build()
            .call()
            .map_err(|error| request_error(error, subject))?;
        let status = response.status().as_u16();
        match status {
            200 => return Ok(response.into_body()),
            301 | 302 | 303 | 307 | 308 => {
                let location = response
                    .headers()
                    .get("location")
                    .context("下载跳转缺少 Location")?
                    .to_str()?;
                current = download_hop(&initial, &current, location)?;
            }
            _ => bail!("{}", status_error(status, subject)),
        }
    }
    bail!("下载跳转次数过多")
}

/// 把发行包下载到临时文件，同时算出它的 SHA-256。
fn download(url: &str, file: &mut File) -> Result<String> {
    let mut body = asset_response(url, "发行包", DOWNLOAD_TIMEOUT)?;
    let mut hasher = Sha256::new();
    let mut reader = body.as_reader();
    let mut buffer = [0u8; 64 * 1024];
    let mut received = 0u64;
    loop {
        let read = reader.read(&mut buffer).with_context(|| "读取发行包数据")?;
        if read == 0 {
            break;
        }
        received += read as u64;
        ensure!(
            received <= MAX_PACKAGE,
            "发行包超过 {MAX_PACKAGE} 字节，已中止下载"
        );
        hasher.update(&buffer[..read]);
        file.write_all(&buffer[..read])
            .with_context(|| "写入发行包临时文件")?;
    }
    file.flush().context("写入发行包临时文件")?;
    Ok(hex(&hasher.finalize()))
}

fn download_agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .user_agent(USER_AGENT)
        .timeout_connect(Some(CONNECT_TIMEOUT))
        .timeout_recv_response(Some(RESPONSE_TIMEOUT))
        .timeout_per_read(Some(READ_TIMEOUT))
        .max_redirects(0)
        .http_status_as_error(false)
        .build()
        .into()
}

fn request_error(error: ureq::Error, subject: &str) -> anyhow::Error {
    match error {
        ureq::Error::StatusCode(status) => anyhow::anyhow!(status_error(status, subject)),
        ureq::Error::Timeout(_) => anyhow::anyhow!("无法获取{subject}：请求超时，请检查网络后重试"),
        ureq::Error::HostNotFound => {
            anyhow::anyhow!("无法获取{subject}：无法解析域名，请检查网络")
        }
        ureq::Error::Io(error) => anyhow::anyhow!("无法获取{subject}：{error}"),
        ureq::Error::Tls(_) => {
            anyhow::anyhow!("无法获取{subject}：HTTPS 握手失败，请检查系统时间与网络")
        }
        error => anyhow::anyhow!("无法获取{subject}：{error}"),
    }
}

fn status_error(status: u16, subject: &str) -> String {
    match status {
        403 => format!(
            "无法获取{subject}：GitHub 拒绝请求（HTTP 403），匿名请求可能已被限流，请稍后再试"
        ),
        404 => format!("无法获取{subject}：GitHub 返回 HTTP 404（资源不存在）"),
        429 => format!("无法获取{subject}：GitHub 返回 HTTP 429（请求过于频繁），请稍后再试"),
        _ => format!("无法获取{subject}：GitHub 返回 HTTP {status}"),
    }
}

/// 解析 `<sha256>  <文件名>` 形式的校验文件，并确认它描述的是要下载的发行包。
fn parse_checksum(text: &str, file_name: &str) -> Result<String> {
    let line = text
        .lines()
        .find(|line| !line.trim().is_empty())
        .context("SHA-256 校验文件为空")?;
    let mut fields = line.split_whitespace();
    let digest = fields.next().context("SHA-256 校验文件缺少摘要")?;
    ensure!(
        digest.len() == 64 && digest.bytes().all(|byte| byte.is_ascii_hexdigit()),
        "SHA-256 校验文件格式不正确"
    );
    let listed = fields.next().context("SHA-256 校验文件缺少文件名")?;
    ensure!(fields.next().is_none(), "SHA-256 校验文件格式不正确");
    let listed = listed.strip_prefix('*').unwrap_or(listed);
    ensure!(
        Path::new(listed).file_name().and_then(|name| name.to_str()) == Some(file_name),
        "SHA-256 校验文件描述的是 {listed}，与发行包 {file_name} 不符"
    );
    Ok(digest.to_ascii_lowercase())
}

/// 从 tar.gz 里只取出 `dshctl`，LICENSE 等其余条目一律忽略。
fn read_package(path: &Path) -> Result<Vec<u8>> {
    let file = File::open(path).context("打开已下载的发行包")?;
    extract_binary(MultiGzDecoder::new(file)).context("解压发行包")
}

fn extract_binary(mut reader: impl Read) -> Result<Vec<u8>> {
    let mut binary: Option<Vec<u8>> = None;
    let mut long_name: Option<String> = None;
    loop {
        let mut header = [0u8; BLOCK];
        if !read_block(&mut reader, &mut header)? {
            break;
        }
        if header.iter().all(|byte| *byte == 0) {
            // tar 用全零块收尾，之后的填充不用再看。
            break;
        }
        verify_header(&header)?;
        let size = octal(&header[124..136]).context("解析 tar 条目长度")?;

        match header[156] {
            // GNU 长文件名：内容就是下一个条目的名字。
            b'L' => {
                ensure!(size <= MAX_HEADER_DATA, "tar 长文件名字段过大");
                let data = read_data(&mut reader, size)?;
                long_name = Some(String::from_utf8_lossy(&data).trim_end_matches('\0').into());
            }
            // pax 扩展头：只关心 path= 记录，其余忽略。
            b'x' => {
                ensure!(size <= MAX_HEADER_DATA, "tar 扩展头过大");
                let data = read_data(&mut reader, size)?;
                long_name = pax_path(&data).or(long_name);
            }
            kind => {
                let name = match long_name.take() {
                    Some(name) => name,
                    None => entry_name(&header)?,
                };
                let basename = name
                    .trim_end_matches('/')
                    .rsplit('/')
                    .next()
                    .unwrap_or_default();
                if matches!(kind, b'0' | 0) && basename == BINARY {
                    ensure!(
                        size <= MAX_BINARY,
                        "发行包中的 {BINARY} 过大（{size} 字节），拒绝解压"
                    );
                    ensure!(
                        binary.is_none(),
                        "发行包里有多个 {BINARY}，无法确定要安装哪一个"
                    );
                    binary = Some(read_data(&mut reader, size)?);
                } else {
                    skip_entry(&mut reader, size)?;
                }
            }
        }
    }
    let binary = binary.with_context(|| format!("发行包里没有找到 {BINARY}"))?;
    ensure!(!binary.is_empty(), "发行包里的 {BINARY} 是空文件");
    Ok(binary)
}

fn read_block(reader: &mut impl Read, block: &mut [u8; BLOCK]) -> Result<bool> {
    let mut filled = 0;
    while filled < BLOCK {
        let read = reader.read(&mut block[filled..]).context("读取 tar 头")?;
        if read == 0 {
            ensure!(filled == 0, "tar 头不完整");
            return Ok(false);
        }
        filled += read;
    }
    Ok(true)
}

fn read_data(reader: &mut impl Read, len: u64) -> Result<Vec<u8>> {
    let mut data = vec![0u8; len as usize];
    reader.read_exact(&mut data).context("读取 tar 条目内容")?;
    skip_padding(reader, len)?;
    Ok(data)
}

fn skip_entry(reader: &mut impl Read, len: u64) -> Result<()> {
    io::copy(&mut reader.by_ref().take(len), &mut io::sink()).context("跳过 tar 条目")?;
    skip_padding(reader, len)
}

fn skip_padding(reader: &mut impl Read, len: u64) -> Result<()> {
    let padding = (BLOCK as u64 - len % BLOCK as u64) % BLOCK as u64;
    io::copy(&mut reader.by_ref().take(padding), &mut io::sink()).context("跳过 tar 填充")?;
    Ok(())
}

fn verify_header(header: &[u8; BLOCK]) -> Result<()> {
    let expected = octal(&header[148..156]).context("解析 tar 头校验和")?;
    let actual: u64 = header
        .iter()
        .enumerate()
        .map(|(index, byte)| {
            if (148..156).contains(&index) {
                u64::from(b' ')
            } else {
                u64::from(*byte)
            }
        })
        .sum();
    ensure!(expected == actual, "tar 头校验和不匹配");
    Ok(())
}

fn octal(field: &[u8]) -> Result<u64> {
    let digits: Vec<u8> = field
        .iter()
        .copied()
        .filter(|byte| !matches!(byte, 0 | b' '))
        .collect();
    if digits.is_empty() {
        return Ok(0);
    }
    ensure!(digits[0] & 0x80 == 0, "不支持的 tar 数值编码");
    let digits = std::str::from_utf8(&digits).context("tar 数值字段不是 ASCII")?;
    u64::from_str_radix(digits, 8).context("tar 数值字段不是八进制")
}

fn entry_name(header: &[u8; BLOCK]) -> Result<String> {
    let name = text(&header[0..100]);
    let prefix = text(&header[345..500]);
    ensure!(!name.is_empty(), "tar 条目缺少名称");
    Ok(if prefix.is_empty() {
        name
    } else {
        format!("{prefix}/{name}")
    })
}

fn text(field: &[u8]) -> String {
    let end = field
        .iter()
        .position(|byte| *byte == 0)
        .unwrap_or(field.len());
    String::from_utf8_lossy(&field[..end]).into_owned()
}

/// pax 扩展头是若干条 `<长度> <键>=<值>\n`，这里只取 `path`。
fn pax_path(data: &[u8]) -> Option<String> {
    String::from_utf8_lossy(data)
        .split('\n')
        .filter_map(|record| record.split_once(' '))
        .find_map(|(_, entry)| {
            entry
                .strip_prefix("path=")
                .map(|path| path.trim_end().to_owned())
        })
}

/// 判断路径是否位于 macOS 应用程序包（`Something.app/Contents/MacOS/…`）内。
///
/// 桌面端的 DMG 会把 `dshctl` 放进 `DSH Connect.app`；在那里原地替换二进制会
/// 让应用包的签名失效，所以 `self update` 必须拒绝这类目标。
fn inside_app_bundle(path: &Path) -> bool {
    path.components().any(|component| {
        component
            .as_os_str()
            .to_string_lossy()
            .to_ascii_lowercase()
            .ends_with(".app")
    })
}

/// 用新内容原子替换可执行文件：先写同目录临时文件并沿用原权限，再 rename 覆盖。
fn replace_binary(target: &Path, binary: &[u8]) -> Result<()> {
    let metadata =
        fs::metadata(target).with_context(|| format!("读取当前 dshctl {}", target.display()))?;
    ensure!(
        metadata.is_file(),
        "{} 不是普通文件；请重新安装 dshctl",
        target.display()
    );
    let dir = target.parent().context("定位 dshctl 所在目录")?;
    let mut temp = Builder::new()
        .prefix(".dshctl-update-")
        .tempfile_in(dir)
        .with_context(|| format!("在 {} 创建临时文件；请确认对该目录有写权限", dir.display()))?;
    temp.as_file_mut()
        .write_all(binary)
        .context("写入新版本 dshctl")?;
    temp.as_file().sync_all().context("同步新版本 dshctl")?;

    let mode = metadata.permissions().mode() & 0o7777;
    fs::set_permissions(temp.path(), fs::Permissions::from_mode(mode))
        .context("沿用原 dshctl 的文件权限")?;

    temp.persist(target)
        .map_err(|error| error.error)
        .with_context(|| format!("替换 {}", target.display()))?;
    // 目录项尽量落盘，部分文件系统不支持对目录 fsync，失败不影响替换结果。
    let _ = File::open(dir).and_then(|dir| dir.sync_all());
    Ok(())
}

fn install(
    archive: &str,
    checksums: &str,
    package: &str,
    target: &Path,
    progress: Progress,
) -> Result<()> {
    let checksum = asset_response(checksums, "SHA-256 校验文件", CHECKSUM_TIMEOUT)?
        .with_config()
        .limit(MAX_CHECKSUM)
        .read_to_string()?;
    let expected = parse_checksum(&checksum, package)?;
    let mut download_file = Builder::new()
        .prefix("dshctl-package-")
        .tempfile()
        .context("创建临时下载文件")?;
    let actual = download(archive, download_file.as_file_mut())?;
    ensure!(
        actual == expected,
        "发行包校验失败：期望 {expected}，实际 {actual}；当前版本保持不变"
    );
    progress.say("SHA-256 校验通过");
    replace_binary(target, &read_package(download_file.path())?)?;
    progress.say("已替换 dshctl 可执行文件");
    Ok(())
}

#[derive(Clone, Copy)]
struct Progress {
    json: bool,
}

impl Progress {
    /// JSON 模式下把进度写到 stderr，保证 stdout 只有一个 JSON 对象。
    fn say(self, message: impl AsRef<str>) {
        if self.json {
            eprintln!("{}", message.as_ref());
        } else {
            println!("{}", message.as_ref());
        }
    }
}

#[cfg(test)]
mod tests {
    use std::{
        fs,
        io::{Read, Write},
        net::TcpListener,
        os::unix::fs::{MetadataExt, PermissionsExt},
        process::Command as Process,
        thread,
    };

    use flate2::{Compression, write::GzEncoder};
    use sha2::{Digest, Sha256};
    use tempfile::tempdir;

    use super::*;
    use crate::state::hex;

    const PACKAGE: &str = "DSH-Connect-0.6.14-cli-macos-universal.tar.gz";

    fn tar_entry(name: &str, data: &[u8]) -> Vec<u8> {
        tar_entry_kind(name, b'0', data)
    }

    fn tar_entry_kind(name: &str, kind: u8, data: &[u8]) -> Vec<u8> {
        let mut header = [0u8; BLOCK];
        header[..name.len()].copy_from_slice(name.as_bytes());
        header[100..107].copy_from_slice(b"0000644");
        header[108..115].copy_from_slice(b"0000000");
        header[116..123].copy_from_slice(b"0000000");
        header[124..135].copy_from_slice(format!("{:011o}", data.len()).as_bytes());
        header[136..147].copy_from_slice(b"00000000000");
        header[148..156].copy_from_slice(b"        ");
        header[156] = kind;
        header[257..262].copy_from_slice(b"ustar");
        header[263..265].copy_from_slice(b"00");
        let sum: u64 = header.iter().map(|byte| u64::from(*byte)).sum();
        header[148..156].copy_from_slice(format!("{sum:06o}\0 ").as_bytes());

        let mut entry = header.to_vec();
        entry.extend_from_slice(data);
        entry.resize(BLOCK + data.len().div_ceil(BLOCK) * BLOCK, 0);
        entry
    }

    fn tarball(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut tar = Vec::new();
        for (name, data) in entries {
            tar.extend_from_slice(&tar_entry(name, data));
        }
        tar.resize(tar.len() + 2 * BLOCK, 0);
        gzip(tar)
    }

    fn gzip(tar: Vec<u8>) -> Vec<u8> {
        let mut encoder = GzEncoder::new(Vec::new(), Compression::fast());
        encoder.write_all(&tar).unwrap();
        encoder.finish().unwrap()
    }

    /// 起一个只回放固定响应的本地 HTTP 桩，测试里不碰真实网络。
    fn serve(responses: Vec<(u16, Vec<u8>)>) -> String {
        let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
        let address = listener.local_addr().unwrap();
        thread::spawn(move || {
            for (status, body) in responses {
                let Ok((mut stream, _)) = listener.accept() else {
                    return;
                };
                let mut request = [0u8; 8192];
                let _ = stream.read(&mut request);
                let reason = match status {
                    200 => "OK",
                    403 => "Forbidden",
                    404 => "Not Found",
                    _ => "Error",
                };
                let head = format!(
                    "HTTP/1.1 {status} {reason}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = stream.write_all(head.as_bytes());
                let _ = stream.write_all(&body);
            }
        });
        format!("http://{address}")
    }

    fn mode(path: &Path) -> u32 {
        fs::metadata(path).unwrap().mode() & 0o7777
    }

    fn release() -> Release {
        releases::tests::fixture(PREFIX)
    }

    #[test]
    fn self_check_reports_normalized_version_raw_tag_and_only_listed_assets() {
        let release = release();
        let current = semver::Version::new(0, 6, 13);
        assert_eq!(
            serde_json::to_value(status(&current, &release)).unwrap(),
            serde_json::json!({
                "current": "0.6.13", "latest": "0.6.14", "available": true,
                "release_url": "https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.6.14",
                "assets": [PACKAGE, format!("{PACKAGE}.sha256")]
            })
        );
        assert!(!status(&release.version, &release).available);
        assert!(!status(&semver::Version::new(0, 7, 0), &release).available);
    }

    #[test]
    fn only_unique_pinned_platform_pairs_can_be_installed() {
        let valid = release();
        let (package, checksum) = package_urls(&valid, PACKAGE).unwrap();
        assert_eq!(package, valid.assets[0].url);
        assert_eq!(checksum, valid.assets[1].url);
        assert!(
            package_urls(
                &valid,
                &package_name(&valid.version, "linux", "aarch64").unwrap()
            )
            .is_err()
        );
        for index in 0..2 {
            let mut missing = release();
            missing.assets.remove(index);
            assert!(package_urls(&missing, PACKAGE).is_err());
            let mut duplicate = release();
            duplicate.assets.push(duplicate.assets[index].clone());
            assert!(package_urls(&duplicate, PACKAGE).is_err());
            let mut wrong = release();
            wrong.assets[index].url = wrong.assets[1 - index].url.clone();
            assert!(package_urls(&wrong, PACKAGE).is_err());
        }
    }

    #[test]
    fn download_redirects_keep_the_pinned_asset_or_use_a_github_cdn() {
        assert_eq!(download_agent().config().max_redirects(), 0);
        let initial = Url::parse(&release().assets[0].url).unwrap();
        let cdn = download_hop(
            &initial,
            &initial,
            "https://release-assets.githubusercontent.com/file?sig=x",
        )
        .unwrap();
        assert!(download_hop(&initial, &cdn, initial.as_str()).is_ok());
        for location in [
            "http://objects.githubusercontent.com/a",
            "https://objects.githubusercontent.com.evil.example/a",
            "https://user@objects.githubusercontent.com/a",
            "https://objects.githubusercontent.com:444/a",
            "https://objects.githubusercontent.com/a#x",
            "https://github.com/other/repo",
            "https://objects.githubusercontent.com/",
        ] {
            assert!(
                download_hop(&initial, &cdn, location).is_err(),
                "{location}"
            );
        }
    }

    #[test]
    fn package_names_match_release_convention() {
        let version = semver::Version::parse("0.6.14").unwrap();
        assert_eq!(package_name(&version, "macos", "aarch64").unwrap(), PACKAGE);
        assert_eq!(package_name(&version, "macos", "x86_64").unwrap(), PACKAGE);
        assert_eq!(
            package_name(&version, "linux", "x86_64").unwrap(),
            "DSH-Connect-0.6.14-cli-linux-x86_64.tar.gz"
        );
        assert_eq!(
            package_name(&version, "linux", "aarch64").unwrap(),
            "DSH-Connect-0.6.14-cli-linux-aarch64.tar.gz"
        );
        for (os, arch) in [
            ("windows", "x86_64"),
            ("linux", "arm"),
            ("freebsd", "x86_64"),
        ] {
            assert!(package_name(&version, os, arch).is_err(), "{os}/{arch}");
        }
    }

    #[test]
    fn checksum_file_requires_matching_name() {
        let digest = "0123456789abcdef".repeat(4);
        assert_eq!(
            parse_checksum(&format!("{digest}  {PACKAGE}\n"), PACKAGE).unwrap(),
            digest
        );
        assert_eq!(
            parse_checksum(&format!("{} *{PACKAGE}\n", digest.to_uppercase()), PACKAGE).unwrap(),
            digest
        );
        assert!(parse_checksum(&format!("{digest}  other.tar.gz\n"), PACKAGE).is_err());
        assert!(parse_checksum(&format!("{digest}  {PACKAGE} extra\n"), PACKAGE).is_err());
        assert!(parse_checksum("not-a-hash  package.tar.gz\n", PACKAGE).is_err());
        assert!(parse_checksum("", PACKAGE).is_err());
    }

    #[test]
    fn package_extraction_ignores_other_entries() {
        let archive = tarball(&[
            ("LICENSE", b"license"),
            ("THIRD_PARTY_NOTICES.md", b"notices"),
            ("dshctl", b"binary"),
        ]);
        assert_eq!(
            extract_binary(MultiGzDecoder::new(archive.as_slice())).unwrap(),
            b"binary"
        );
    }

    #[test]
    fn package_extraction_accepts_nested_binary() {
        let archive = tarball(&[("pkg/LICENSE", b"license"), ("pkg/dshctl", b"nested")]);
        assert_eq!(
            extract_binary(MultiGzDecoder::new(archive.as_slice())).unwrap(),
            b"nested"
        );
    }

    #[test]
    fn package_extraction_requires_the_binary() {
        let archive = tarball(&[("LICENSE", b"license")]);
        let error = extract_binary(MultiGzDecoder::new(archive.as_slice())).unwrap_err();
        assert!(error.to_string().contains(BINARY), "{error}");
    }

    #[test]
    fn package_extraction_honours_gnu_long_names() {
        let long = "release/pkg/dshctl";
        let mut tar = tar_entry_kind("././@LongLink", b'L', long.as_bytes());
        tar.extend_from_slice(&tar_entry("release/pkg/", b"long-name-binary"));
        tar.resize(tar.len() + 2 * BLOCK, 0);
        assert_eq!(
            extract_binary(MultiGzDecoder::new(gzip(tar).as_slice())).unwrap(),
            b"long-name-binary"
        );
    }

    #[test]
    fn update_json_reports_the_status_and_flag() {
        let status = Status {
            current: "0.6.13".into(),
            latest: "0.6.14".into(),
            available: true,
            release_url: format!("{}cli-v0.6.14", releases::TAG_PAGE),
            assets: vec!["a.tar.gz".into()],
        };
        assert_eq!(
            serde_json::to_string(&UpdateReport {
                status,
                updated: true
            })
            .unwrap(),
            concat!(
                r#"{"current":"0.6.13","latest":"0.6.14","available":true,"#,
                r#""release_url":"https://github.com/BBBOND/DSH-Connect/releases/tag/cli-v0.6.14","#,
                r#""assets":["a.tar.gz"],"updated":true}"#
            )
        );
    }

    #[test]
    fn update_replaces_binary_and_preserves_mode() {
        let dir = tempdir().unwrap();
        let target = dir.path().join("dshctl");
        fs::write(&target, b"#!/bin/sh\necho old\n").unwrap();
        fs::set_permissions(&target, fs::Permissions::from_mode(0o751)).unwrap();

        let binary = b"#!/bin/sh\necho new\n";
        let archive = tarball(&[
            ("LICENSE", b"license"),
            ("THIRD_PARTY_NOTICES.md", b"notices"),
            ("dshctl", binary),
        ]);
        let digest = hex(&Sha256::digest(&archive));
        let base = serve(vec![
            (200, format!("{digest}  {PACKAGE}\n").into_bytes()),
            (200, archive),
        ]);
        install(
            &format!("{base}/package"),
            &format!("{base}/checksums"),
            PACKAGE,
            &target,
            Progress { json: true },
        )
        .unwrap();

        assert_eq!(fs::read(&target).unwrap(), binary);
        assert_eq!(mode(&target), 0o751);
        let output = Process::new(&target).output().unwrap();
        assert_eq!(output.stdout, b"new\n");
    }

    #[test]
    fn checksum_mismatch_keeps_the_current_binary() {
        let dir = tempdir().unwrap();
        let target = dir.path().join("dshctl");
        fs::write(&target, b"current").unwrap();
        fs::set_permissions(&target, fs::Permissions::from_mode(0o755)).unwrap();

        let archive = tarball(&[("dshctl", b"replacement")]);
        let base = serve(vec![
            (200, format!("{}  {PACKAGE}\n", "0".repeat(64)).into_bytes()),
            (200, archive),
        ]);
        let error = install(
            &format!("{base}/package"),
            &format!("{base}/checksums"),
            PACKAGE,
            &target,
            Progress { json: true },
        )
        .unwrap_err();

        assert!(error.to_string().contains("校验失败"), "{error}");
        assert_eq!(fs::read(&target).unwrap(), b"current");
        assert_eq!(mode(&target), 0o755);
    }

    #[test]
    fn rejects_targets_inside_an_app_bundle() {
        assert!(inside_app_bundle(Path::new(
            "/Applications/DSH Connect.app/Contents/MacOS/dshctl"
        )));
        assert!(inside_app_bundle(Path::new(
            "/tmp/Foo.APP/Contents/MacOS/dshctl"
        )));
        assert!(!inside_app_bundle(Path::new("/usr/local/bin/dshctl")));
        assert!(!inside_app_bundle(Path::new("/opt/dsh/app/dshctl")));
    }

    #[test]
    fn unsupported_platform_is_reported() {
        let version = semver::Version::parse("0.6.14").unwrap();
        let error = package_name(&version, "windows", "x86_64").unwrap_err();
        assert!(error.to_string().contains("不支持自动更新"), "{error}");
    }
}
