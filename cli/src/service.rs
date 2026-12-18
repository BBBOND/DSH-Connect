use std::{
    collections::BTreeSet,
    net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr},
    path::{Path, PathBuf},
    process::Stdio,
    ptr,
    time::Duration,
};

use anyhow::{Context, Result, bail, ensure};
use clap::{Args, ValueEnum};
use serde::{Deserialize, Serialize};
use tokio::{
    io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWriteExt, BufReader},
    net::{TcpListener, UnixListener, UnixStream},
    process::{Child, Command},
    signal::unix::{SignalKind, signal},
    sync::mpsc,
    time,
};
use url::Url;

use crate::{
    proxy::{self, Proxy},
    state::{Service, State},
    update::{self, UpdateContext},
};

const STARTUP_TIMEOUT: Duration = Duration::from_secs(30);
const CONTROL_ADDRESS: &[u8] = b"address ";
const DEFAULT_LISTEN_PORT: u16 = 8048;
const MAX_LAN_ORIGINS: usize = 32;

#[derive(Clone, Copy, ValueEnum)]
pub enum Exposure {
    All,
    Local,
}

impl Exposure {
    fn ip(self) -> Ipv4Addr {
        match self {
            Self::All => Ipv4Addr::UNSPECIFIED,
            Self::Local => Ipv4Addr::LOCALHOST,
        }
    }
}

#[derive(Args, Clone, Default, Deserialize, Serialize)]
pub struct Options {
    /// Bind address. Defaults to 127.0.0.1:8048 if no settings have been saved.
    #[arg(long, env = "DSHCTL_LISTEN")]
    listen: Option<SocketAddr>,
    /// Extra HTTP or HTTPS origin allowed through a reverse proxy or NAT.
    #[arg(long, env = "DSHCTL_PUBLIC_URL", value_delimiter = ',')]
    public_url: Vec<String>,
    /// TLS certificate for accepting direct HTTPS on a VPN address.
    #[arg(long, requires_all = ["tls_key", "public_url"])]
    tls_cert: Option<PathBuf>,
    #[arg(long, requires = "tls_cert")]
    tls_key: Option<PathBuf>,
}

impl Options {
    fn resolve(mut self, state: &State) -> Result<(Self, bool)> {
        let supplied = self.listen.is_some()
            || !self.public_url.is_empty()
            || self.tls_cert.is_some()
            || self.tls_key.is_some();
        if !supplied {
            self = Self::saved(state)?;
        }
        if let Some(cert) = &mut self.tls_cert {
            *cert = std::path::absolute(&*cert).context("resolve TLS certificate path")?;
        }
        if let Some(key) = &mut self.tls_key {
            *key = std::path::absolute(&*key).context("resolve TLS private key path")?;
        }
        Ok((self, supplied))
    }

    fn saved(state: &State) -> Result<Self> {
        Ok(state.gateway_options()?.unwrap_or_default())
    }

    fn listen_address(&self) -> SocketAddr {
        self.listen
            .unwrap_or_else(|| SocketAddr::from((Ipv4Addr::LOCALHOST, DEFAULT_LISTEN_PORT)))
    }

    fn base_urls(&self, listener: SocketAddr) -> Result<Vec<Url>> {
        self.base_urls_for(listener, crate::container::enabled())
    }

    fn base_urls_for(&self, listener: SocketAddr, container: bool) -> Result<Vec<Url>> {
        let mut urls = self
            .public_url
            .iter()
            .map(|value| proxy::public_base(value))
            .collect::<Result<Vec<_>>>()?;
        if self.tls_cert.is_some() {
            let https = urls
                .iter()
                .position(|url| url.scheme() == "https")
                .context("TLS requires an HTTPS public URL")?;
            urls[..=https].rotate_right(1);
        } else if container {
            // 镜像部署只发布管理员显式配置的配对地址，不自动广告容器网卡地址。
            ensure!(
                !urls.is_empty(),
                "container image mode requires an explicit public URL (DSHCTL_PUBLIC_URL or --public-url)"
            );
        } else if listener.port() != 0 {
            urls.insert(0, listener_url(listener)?);
        }
        Ok(urls)
    }
}

pub fn gateway_listen(state: &State, exposure: Option<Exposure>) -> Result<SocketAddr> {
    let Some(exposure) = exposure else {
        return Ok(Options::saved(state)?.listen_address());
    };

    let _lock = state.lock_gateway_settings()?;
    let mut options = Options::saved(state)?;
    let port = options.listen_address().port();
    let port = if port == 0 { DEFAULT_LISTEN_PORT } else { port };
    let listen = SocketAddr::from((exposure.ip(), port));
    options.listen = Some(listen);
    validate_saved_gateway(&options, saved_gateway_address(state)?.as_ref())?;
    state.save_gateway_options(&options)?;
    Ok(listen)
}

pub async fn status(state: &State) -> Result<Option<Service>> {
    control(state, b"status\n").await
}

pub async fn stop(state: &State) -> Result<()> {
    let _guard = state
        .lock("switch.lock", true)
        .context("DSH switch in progress")?;
    if control(state, b"stop\n").await?.is_some() {
        time::timeout(Duration::from_secs(8), async {
            loop {
                match state.lock("service.lock", true) {
                    Ok(_) => return Ok::<_, anyhow::Error>(()),
                    Err(error)
                        if error.downcast_ref::<std::io::Error>().is_some_and(|error| {
                            error.kind() == std::io::ErrorKind::WouldBlock
                        }) =>
                    {
                        time::sleep(Duration::from_millis(50)).await;
                    }
                    Err(error) => return Err(error),
                }
            }
        })
        .await
        .context("timed out waiting for service to stop")??;
    }
    Ok(())
}

pub async fn set_gateway_address(state: &State, address: Option<Url>) -> Result<Option<String>> {
    ensure!(
        !crate::container::enabled(),
        "容器镜像模式下对外配对地址只来自 DSHCTL_PUBLIC_URL/--public-url；状态卷中的 gateway-address.json 会被忽略"
    );
    let mut command = CONTROL_ADDRESS.to_vec();
    serde_json::to_writer(&mut command, &address.as_ref().map(Url::as_str))?;
    command.push(b'\n');
    time::timeout(STARTUP_TIMEOUT, async {
        loop {
            if let Some(running) = status(state).await? {
                ensure!(
                    running.upstream.is_some(),
                    "restart the gateway with this version of dshctl to change its address"
                );
                if let Some(bytes) = control_request(state, &command).await? {
                    let reply: Result<Option<String>, String> = serde_json::from_slice(&bytes)?;
                    return reply.map_err(anyhow::Error::msg);
                }
            }
            match state.lock("service.lock", true) {
                Ok(_lock) => {
                    let _settings_lock = state.lock_gateway_settings()?;
                    if let Some(address) = &address {
                        validate_saved_gateway(&Options::saved(state)?, Some(address))?;
                    }
                    state.save_gateway_address(address.as_ref().map(Url::as_str))?;
                    return Ok(address.map(Url::into));
                }
                Err(error)
                    if error
                        .downcast_ref::<std::io::Error>()
                        .is_some_and(|error| error.kind() == std::io::ErrorKind::WouldBlock) =>
                {
                    time::sleep(Duration::from_millis(100)).await
                }
                Err(error) => return Err(error),
            }
        }
    })
    .await
    .context("timed out waiting for the gateway to finish starting or stopping")?
}

/// 同容器健康子命令：只走本地控制套接字，不需要把任何配对令牌写进探针。
pub async fn health(state: &State) -> Result<()> {
    time::timeout(Duration::from_secs(10), async {
        let mut stream = UnixStream::connect(state.socket())
            .await
            .context("connect to local service control")?;
        stream.write_all(b"health\n").await?;
        stream.shutdown().await?;
        let mut bytes = Vec::new();
        stream.take(16384).read_to_end(&mut bytes).await?;
        ensure!(
            !bytes.is_empty(),
            "gateway control closed without a health response"
        );
        let reply: HealthReply =
            serde_json::from_slice(&bytes).context("decode gateway health response")?;
        ensure!(
            reply.ok,
            "{}",
            reply
                .error
                .unwrap_or_else(|| "gateway is not ready".to_owned())
        );
        Ok::<_, anyhow::Error>(())
    })
    .await
    .context("gateway health check timed out")??;
    println!("ok");
    Ok(())
}

async fn control(state: &State, request: &[u8]) -> Result<Option<Service>> {
    control_request(state, request)
        .await?
        .map(|bytes| serde_json::from_slice(&bytes).context("decode service status"))
        .transpose()
}

async fn control_request(state: &State, request: &[u8]) -> Result<Option<Vec<u8>>> {
    let mut stream = match UnixStream::connect(state.socket()).await {
        Ok(stream) => stream,
        Err(error)
            if matches!(
                error.kind(),
                std::io::ErrorKind::NotFound | std::io::ErrorKind::ConnectionRefused
            ) =>
        {
            return Ok(None);
        }
        Err(error) => return Err(error).context("connect to local service control"),
    };
    time::timeout(Duration::from_secs(2), async {
        stream.write_all(request).await?;
        stream.shutdown().await?;
        let mut bytes = Vec::new();
        stream.take(16384).read_to_end(&mut bytes).await?;
        Ok((!bytes.is_empty()).then_some(bytes))
    })
    .await
    .context("local service control timed out")?
}

pub async fn start(state: &State, dir: &Path, binary: &Path, options: Options) -> Result<Service> {
    let _guard = state
        .lock("switch.lock", true)
        .context("DSH switch in progress")?;
    if let Some(service) = status(state).await? {
        return Ok(service);
    }
    let log = state.attempt_log()?;
    let mut command = Command::new(std::env::current_exe()?);
    command
        .arg("--state-dir")
        .arg(dir)
        .arg("--dsh-bin")
        .arg(binary)
        .arg("serve");
    if let Some(listen) = options.listen {
        command.arg("--listen").arg(listen.to_string());
    }
    for url in options.public_url {
        command.arg("--public-url").arg(url);
    }
    if let Some(cert) = options.tls_cert {
        command.arg("--tls-cert").arg(cert);
    }
    if let Some(key) = options.tls_key {
        command.arg("--tls-key").arg(key);
    }
    command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(log.reopen()?);
    // Detach the supervisor from the invoking terminal and its foreground signals.
    unsafe {
        command.pre_exec(|| {
            if libc::setsid() == -1 {
                Err(std::io::Error::last_os_error())
            } else {
                Ok(())
            }
        });
    }
    let mut child = command.spawn().context("launch service supervisor")?;
    let wait = time::timeout(STARTUP_TIMEOUT + Duration::from_secs(15), async {
        loop {
            if let Some(service) = status(state).await? {
                return Ok(service);
            }
            if let Some(exit) = child.try_wait()? {
                let message = std::fs::read_to_string(log.path()).unwrap_or_default();
                bail!("supervisor exited ({exit}): {}", message.trim());
            }
            time::sleep(Duration::from_millis(100)).await;
        }
    })
    .await;
    match wait {
        Ok(result) => result,
        Err(_) => {
            terminate(&mut child).await;
            bail!("timed out starting service");
        }
    }
}

pub async fn version(binary: &Path) -> Result<String> {
    let output = Command::new(binary)
        .arg("--version")
        .stdin(Stdio::null())
        .kill_on_drop(true)
        .output();
    let output = time::timeout(Duration::from_secs(8), output)
        .await
        .context("timed out querying dsh --version")?
        .context("run dsh --version")?;
    ensure!(
        output.status.success(),
        "dsh --version failed ({})",
        output.status
    );
    let output = String::from_utf8(output.stdout)?;
    let version = output.trim();
    ensure!(
        semver::Version::parse(version).is_ok(),
        "unrecognized dsh --version output"
    );
    Ok(version.to_owned())
}

pub async fn serve(state: State, binary: &Path, options: Options) -> Result<()> {
    let _lock = state
        .lock("service.lock", true)
        .context("a service is already using this state directory")?;
    let mut interrupt = signal(SignalKind::interrupt())?;
    let mut terminate_signal = signal(SignalKind::terminate())?;
    let settings_lock = state.lock_gateway_settings()?;
    let (mut options, supplied) = options.resolve(&state)?;
    let listen = options.listen_address();
    ensure!(
        !listen.ip().is_multicast(),
        "cannot bind a multicast gateway address"
    );
    let tls = match (&options.tls_cert, &options.tls_key) {
        (Some(cert), Some(key)) => {
            Some(proxy::tls_acceptor(cert, key).context("load gateway TLS")?)
        }
        (None, None) => None,
        _ => bail!("gateway TLS requires both a certificate and private key"),
    };
    let listener = TcpListener::bind(listen).await.context("bind gateway")?;
    let addr = listener.local_addr()?;
    let lan_port = (tls.is_none()
        && matches!(addr.ip(), IpAddr::V4(ip) if ip.is_unspecified())
        && !crate::container::enabled())
    .then_some(addr.port());
    let base_urls = options.base_urls(addr)?;
    let saved_address = saved_gateway_address(&state)?;
    let urls = advertised_urls(&base_urls, saved_address.as_ref(), lan_port)?;

    let mut backend = tokio::select! {
        result = Backend::launch(&state, binary, addr, urls) => result?,
        _ = interrupt.recv() => return Ok(()),
        _ = terminate_signal.recv() => return Ok(()),
    };
    backend.publish(&state);
    if !crate::container::enabled() {
        if let Err(error) = update::recover_interrupted(&state).await {
            eprintln!("Could not recover DSH update task: {error:#}");
        }
        tokio::spawn(update::watchdog(state.clone()));
    }
    let _socket_file = SocketFile(state.socket());
    let control = control_listener(&_socket_file.0)?;
    if supplied && listen.port() != 0 {
        options.listen = Some(listen);
        state.save_gateway_options(&options)?;
    }
    options.listen = Some(addr);
    drop(settings_lock);
    let mut manual_address = saved_address;
    println!("{}", serde_json::to_string(&backend.report)?);
    // Keep the listener, service lock, control socket and launch environment
    // alive across switches. A disconnected worker cannot cancel this loop.
    'supervisor: loop {
        let mut connections = tokio::task::JoinSet::new();
        let (request, mut reply) = {
            let monitor_version = backend.report.dsh_version.clone();
            let mut gateway = GatewayControl {
                report: &mut backend.report,
                state: &state,
                proxy: &backend.proxy,
                base_urls: &base_urls,
                manual_address: &mut manual_address,
                lan_port,
                instance: &backend.instance,
                listen_addr: addr,
                tls_cert: options.tls_cert.clone(),
            };
            let refresh = backend.proxy.refresh_cookie(&backend.launch);
            let monitor = async {
                if crate::container::enabled() {
                    // 镜像管理模式关闭启动与周期 npm 检查。
                    std::future::pending::<()>().await;
                } else {
                    update::monitor(state.clone(), monitor_version).await;
                }
            };
            tokio::pin!(refresh, monitor);
            loop {
                tokio::select! {
                    _ = &mut refresh => unreachable!(),
                    _ = &mut monitor => unreachable!(),
                    _ = connections.join_next(), if !connections.is_empty() => (),
                    exit = backend.child.wait() => bail!("DSH exited ({})", exit?),
                    _ = interrupt.recv() => break 'supervisor,
                    _ = terminate_signal.recv() => break 'supervisor,
                    stream = listener.accept() => {
                        let (stream, _) = stream.context("accept gateway connection")?;
                        let proxy = backend.proxy.clone();
                        let tls = tls.clone();
                        connections.spawn(async move {
                            if let Some(tls) = tls {
                                if let Ok(Ok(stream)) = time::timeout(Duration::from_secs(10), tls.accept(stream)).await {
                                    proxy.connection(stream).await;
                                }
                            } else {
                                proxy.connection(stream).await;
                            }
                        });
                    }
                    stream = control.accept() => {
                        let (stream, _) = stream.context("accept local control connection")?;
                        match time::timeout(Duration::from_secs(1), gateway.handle(stream)).await {
                            Ok(Ok(Control::Stop)) => break 'supervisor,
                            Ok(Ok(Control::Switch(request, stream))) => break (request, stream),
                            _ => (),
                        }
                    }
                }
            }
        };
        let result = backend
            .switch(
                &state,
                &options,
                &listener,
                tls.as_ref(),
                &mut connections,
                &request,
            )
            .await;
        let response = result
            .as_ref()
            .map(|_| &backend.report)
            .map_err(|error| format!("{error:#}"));
        // The worker may have exited. Its response is never part of the commit.
        let _ = time::timeout(
            Duration::from_secs(1),
            reply.write_all(&serde_json::to_vec(&response)?),
        )
        .await;
        if backend.child.try_wait()?.is_some() {
            return result.context("could not restore DSH");
        }
    }
    terminate(&mut backend.child).await;
    Ok(())
}

#[path = "switch.rs"]
mod switching;
pub use switching::switch_runtime;
use switching::{Backend, Control, SwitchRequest};

pub async fn update_instance(state: &State) -> Result<(String, Service)> {
    let data = control_request(state, b"instance\n")
        .await?
        .context("restart the gateway with this version of dshctl before updating")?;
    Ok(serde_json::from_slice(&data)?)
}

async fn read_startup(input: impl AsyncRead + Unpin, sender: mpsc::Sender<Url>) {
    let mut input = BufReader::new(input).lines();
    let mut found = false;
    while let Ok(Some(line)) = input.next_line().await {
        if !found && let Some(url) = launch_url(&line) {
            found = true;
            let _ = sender.try_send(url);
        }
    }
}

fn launch_url(line: &str) -> Option<Url> {
    let raw = line.strip_prefix("dsh web: ")?.trim();
    let url = Url::parse(raw).ok()?;
    let tokens: Vec<_> = url.query_pairs().collect();
    let [(name, value)] = tokens.as_slice() else {
        return None;
    };
    (url.scheme() == "http"
        && url.host_str() == Some("127.0.0.1")
        && url.port().is_some()
        && url.username().is_empty()
        && url.password().is_none()
        && url.path() == "/"
        && url.fragment().is_none()
        && name == "token"
        && !value.is_empty())
    .then_some(url)
}

struct SocketFile(PathBuf);

impl Drop for SocketFile {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.0);
    }
}

fn control_listener(path: &Path) -> Result<UnixListener> {
    match std::fs::remove_file(path) {
        Ok(()) => {}
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
        Err(error) => return Err(error).context("remove stale control socket"),
    }
    UnixListener::bind(path).context("bind local control socket")
}

fn listener_url(addr: SocketAddr) -> Result<Url> {
    let ip = match addr.ip() {
        IpAddr::V4(ip) if ip.is_unspecified() => Ipv4Addr::LOCALHOST.into(),
        IpAddr::V6(ip) if ip.is_unspecified() => Ipv6Addr::LOCALHOST.into(),
        ip => ip,
    };
    Url::parse(&format!("http://{}/", SocketAddr::new(ip, addr.port())))
        .context("build gateway listener URL")
}

fn gateway_urls(base_urls: &[Url], address: Option<&Url>) -> Result<Vec<Url>> {
    let mut urls = Vec::new();
    for url in base_urls.iter().chain(address) {
        if !urls.contains(url) {
            urls.push(url.clone());
        }
    }
    proxy::validate_origins(&urls)?;
    Ok(urls)
}

fn advertised_urls(
    base_urls: &[Url],
    address: Option<&Url>,
    lan_port: Option<u16>,
) -> Result<Vec<Url>> {
    let mut urls = gateway_urls(base_urls, address)?;
    if let Some(port) = lan_port {
        add_lan_urls(&mut urls, port, active_ipv4_addresses())?;
    }
    Ok(urls)
}

fn add_lan_urls(
    urls: &mut Vec<Url>,
    port: u16,
    addresses: impl IntoIterator<Item = Ipv4Addr>,
) -> Result<()> {
    for ip in addresses.into_iter().take(MAX_LAN_ORIGINS) {
        let url = listener_url(SocketAddr::from((ip, port)))?;
        if !urls
            .iter()
            .any(|existing| proxy::authority(existing).eq_ignore_ascii_case(proxy::authority(&url)))
        {
            urls.push(url);
        }
    }
    Ok(())
}

fn active_ipv4_addresses() -> BTreeSet<Ipv4Addr> {
    let mut addresses = BTreeSet::new();
    let mut head = ptr::null_mut();
    // These records and their sockaddr values remain live until freeifaddrs.
    unsafe {
        if libc::getifaddrs(&mut head) != 0 {
            return addresses;
        }
        let mut cursor = head;
        while let Some(interface) = cursor.as_ref() {
            cursor = interface.ifa_next;
            let Some(address) = interface.ifa_addr.as_ref() else {
                continue;
            };
            if i32::from(address.sa_family) != libc::AF_INET
                || interface.ifa_flags & libc::IFF_UP as libc::c_uint == 0
                || interface.ifa_flags & libc::IFF_LOOPBACK as libc::c_uint != 0
            {
                continue;
            }
            let address = &*interface.ifa_addr.cast::<libc::sockaddr_in>();
            let ip = Ipv4Addr::from(address.sin_addr.s_addr.to_ne_bytes());
            if !ip.is_unspecified()
                && !ip.is_loopback()
                && !ip.is_multicast()
                && !ip.is_link_local()
                && !ip.is_broadcast()
            {
                addresses.insert(ip);
            }
        }
        if !head.is_null() {
            libc::freeifaddrs(head);
        }
    }
    addresses
}

fn saved_gateway_address(state: &State) -> Result<Option<Url>> {
    if crate::container::enabled() {
        // 容器镜像部署的对外地址只由显式的 DSHCTL_PUBLIC_URL/--public-url 决定，
        // 不沿用宿主导入的 gateway-address.json。
        return Ok(None);
    }
    state
        .gateway_address()?
        .as_deref()
        .map(proxy::public_base)
        .transpose()
}

fn validate_saved_gateway(options: &Options, address: Option<&Url>) -> Result<()> {
    let base_urls = options.base_urls(options.listen_address())?;
    gateway_urls(&base_urls, address)?;
    Ok(())
}

struct GatewayControl<'a> {
    report: &'a mut Service,
    instance: &'a str,
    state: &'a State,
    proxy: &'a Proxy,
    base_urls: &'a [Url],
    manual_address: &'a mut Option<Url>,
    lan_port: Option<u16>,
    listen_addr: SocketAddr,
    tls_cert: Option<PathBuf>,
}

#[derive(Deserialize)]
struct HealthReply {
    ok: bool,
    #[serde(default)]
    error: Option<String>,
}

impl GatewayControl<'_> {
    async fn handle(&mut self, mut stream: UnixStream) -> Result<Control> {
        let mut command = Vec::new();
        (&mut stream).take(4096).read_to_end(&mut command).await?;
        if command == b"health\n" {
            // 探针在独立任务中运行，不阻塞 supervisor 的 accept 循环，也不自行
            // 调用 listener.accept 丢弃无关连接；结果经同一控制连接返回。
            let proxy = self.proxy.clone();
            let origin = self.report.urls.first().cloned();
            let listen_addr = self.listen_addr;
            let tls_cert = self.tls_cert.clone();
            tokio::spawn(async move {
                let result = match origin {
                    Some(url) => match Url::parse(&url) {
                        Ok(origin) => match time::timeout(
                            Duration::from_secs(8),
                            proxy.probe_through_listener(listen_addr, &origin, tls_cert.as_deref()),
                        )
                        .await
                        {
                            Ok(result) => result,
                            Err(_) => Err(anyhow::anyhow!("gateway health check timed out")),
                        },
                        Err(error) => Err(anyhow::Error::new(error)
                            .context("parse gateway advertised URL")),
                    },
                    None => Err(anyhow::anyhow!("gateway has no advertised URL")),
                };
                let reply = match result {
                    Ok(()) => serde_json::json!({ "ok": true }),
                    Err(error) => {
                        let reason = format!("{error:#}");
                        eprintln!("Health check failed: {reason}");
                        serde_json::json!({ "ok": false, "error": reason })
                    }
                };
                if let Ok(bytes) = serde_json::to_vec(&reply) {
                    let _ = stream.write_all(&bytes).await;
                }
            });
            return Ok(Control::Continue);
        }
        if command == b"instance\n" {
            stream
                .write_all(&serde_json::to_vec(&(self.instance, &self.report))?)
                .await?;
            return Ok(Control::Continue);
        }
        if let Some(data) = command.strip_prefix(b"switch ") {
            let request: SwitchRequest = serde_json::from_slice(data)?;
            return Ok(Control::Switch(request, stream));
        }
        let stop = command == b"stop\n";
        let status = command == b"status\n";
        if status && self.lan_port.is_some() {
            let urls =
                advertised_urls(self.base_urls, self.manual_address.as_ref(), self.lan_port)?;
            self.update_urls(urls)?;
        }
        if stop || status {
            stream.write_all(&serde_json::to_vec(&self.report)?).await?;
        } else if let Some(value) = command.strip_prefix(CONTROL_ADDRESS) {
            let reply = self
                .set_address(value)
                .map_err(|error| format!("{error:#}"));
            stream.write_all(&serde_json::to_vec(&reply)?).await?;
        }
        Ok(if stop {
            Control::Stop
        } else {
            Control::Continue
        })
    }

    fn set_address(&mut self, value: &[u8]) -> Result<Option<String>> {
        ensure!(
            !crate::container::enabled(),
            "容器镜像模式下对外配对地址只来自 DSHCTL_PUBLIC_URL/--public-url；状态卷中的 gateway-address.json 会被忽略"
        );
        let address: Option<String> = serde_json::from_slice(value)?;
        let address = address.as_deref().map(proxy::public_base).transpose()?;
        let urls = advertised_urls(self.base_urls, address.as_ref(), self.lan_port)?;
        let _settings_lock = self.state.lock_gateway_settings()?;
        if let Some(address) = &address {
            validate_saved_gateway(&Options::saved(self.state)?, Some(address))?;
        }
        let saved = address.as_ref().map(ToString::to_string);
        self.state.save_gateway_address(saved.as_deref())?;
        self.update_urls(urls)?;
        *self.manual_address = address;
        Ok(saved)
    }

    fn update_urls(&mut self, urls: Vec<Url>) -> Result<()> {
        let advertised = urls.iter().map(ToString::to_string).collect::<Vec<_>>();
        if self.report.urls != advertised {
            self.proxy.set_urls(urls)?;
            self.report.urls = advertised;
        }
        Ok(())
    }
}

async fn terminate(child: &mut Child) {
    if let Some(pid) = child.id() {
        // The child has not been reaped, so its process id cannot be reused.
        unsafe {
            libc::kill(pid as libc::pid_t, libc::SIGTERM);
        }
        if time::timeout(Duration::from_secs(5), child.wait())
            .await
            .is_err()
        {
            let _ = child.kill().await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{add_lan_urls, gateway_urls};
    use std::net::Ipv4Addr;
    use url::Url;

    #[test]
    fn configured_origins_take_priority_over_discovered_addresses() {
        let base = [
            Url::parse("http://127.0.0.1:8048/").unwrap(),
            Url::parse("https://192.168.50.8:8048/").unwrap(),
        ];
        let manual = Url::parse("http://192.168.50.9:8048/").unwrap();
        let mut urls = gateway_urls(&base, Some(&manual)).unwrap();
        add_lan_urls(
            &mut urls,
            8048,
            [
                Ipv4Addr::new(192, 168, 50, 8),
                Ipv4Addr::new(192, 168, 50, 9),
                Ipv4Addr::new(100, 64, 1, 2),
                Ipv4Addr::new(100, 64, 1, 2),
            ],
        )
        .unwrap();
        assert_eq!(
            urls.iter().map(Url::as_str).collect::<Vec<_>>(),
            [
                "http://127.0.0.1:8048/",
                "https://192.168.50.8:8048/",
                "http://192.168.50.9:8048/",
                "http://100.64.1.2:8048/",
            ]
        );
    }
}
