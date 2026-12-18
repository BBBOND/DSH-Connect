mod appearance;
mod dashboard;
mod gateway_address;
mod locale;
#[cfg(target_os = "macos")]
mod login_startup;
mod pairing;
#[path = "../../cli/src/releases.rs"]
mod releases;
mod remote_connections;
mod self_install;
mod self_update;
mod smartisan;
mod tray;
mod updates;
mod workspace;

use std::{net::SocketAddr, path::PathBuf, process::Command, sync::Arc, time::Duration};

use anyhow::{Context as _, Result, bail};
use gpui::{
    App, Application, Bounds, ClipboardItem, Context, FocusHandle, KeyBinding, TitlebarOptions,
    Window, WindowBounds, WindowHandle, WindowOptions, actions, point, prelude::*, px, size,
};
use qrcode::QrCode;
use serde::Deserialize;

use crate::appearance::Accent;
use crate::locale::{Language, Preference};

const APP_NAME: &str = "DSH Connect";
const STATE_POLL_INTERVAL: Duration = Duration::from_secs(2);

actions!(dsh_desktop, [CloseWindow, RefreshWorkspace]);
#[cfg(target_os = "macos")]
actions!(dsh_desktop, [QuitDesktop, Cut, Copy, Paste, SelectAll]);

#[derive(Clone, Debug, Deserialize, PartialEq, Eq)]
struct Service {
    listen: SocketAddr,
    upstream: Option<SocketAddr>,
    urls: Vec<String>,
    dsh_version: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
struct StateProbe {
    service: Option<Service>,
    installed: Option<String>,
}

impl Service {
    fn supports_phone_pairing(&self) -> bool {
        pairing::supports_listener(self.listen)
    }
}

#[derive(Deserialize)]
struct Issued {
    id: String,
    url: String,
}

struct PhoneCode {
    address: String,
    link: String,
    matrix: Arc<QrCode>,
}

enum Pairing {
    Hidden,
    ChooseAddress,
    Showing(PhoneCode),
}

enum Work {
    Refresh,
    Start,
    Stop,
    RestartGateway,
    SetExposure(bool),
    Open,
    Copy,
    SetAddress(Option<String>),
    PreparePairing,
    PairPhone(String),
    Install(String),
    Update(String),
}

enum Change {
    State {
        service: Option<Service>,
        installed: Option<String>,
        external_address: Option<String>,
        saved_listener: Option<SocketAddr>,
        error: Option<String>,
    },
    Workspace(Issued),
    PhoneCode(PhoneCode),
}

struct Home {
    focus: FocusHandle,
    language: Language,
    language_preference: Preference,
    accent: Accent,
    #[cfg(target_os = "macos")]
    login_startup_status: login_startup::Status,
    #[cfg(target_os = "macos")]
    changing_login_startup: bool,
    service: Option<Service>,
    installed: Option<String>,
    external_address: Option<String>,
    saved_listener: Option<SocketAddr>,
    connections: Vec<remote_connections::Connection>,
    connection_error: Option<String>,
    section: dashboard::Section,
    channel: Option<updates::Channel>,
    version_page: usize,
    confirm: Option<String>,
    busy: Option<(&'static str, &'static str)>,
    editing_dialog: bool,
    message: Option<String>,
    pairing: Pairing,
}

impl Home {
    fn new(window: &mut Window, cx: &mut Context<Self>) -> Self {
        let focus = cx.focus_handle();
        focus.focus(window);
        let language_preference = Preference::load();
        let accent = Accent::load();
        let (connections, connection_error) = match saved_connections() {
            Ok(connections) => (connections, None),
            Err(error) => (Vec::new(), Some(error.to_string())),
        };
        let mut state = Self {
            focus,
            language: language_preference.language(),
            language_preference,
            accent,
            #[cfg(target_os = "macos")]
            login_startup_status: login_startup::status(),
            #[cfg(target_os = "macos")]
            changing_login_startup: false,
            service: None,
            installed: None,
            external_address: None,
            saved_listener: None,
            connections,
            connection_error,
            section: dashboard::Section::Workspace,
            channel: None,
            version_page: 0,
            confirm: None,
            busy: None,
            editing_dialog: false,
            message: None,
            pairing: Pairing::Hidden,
        };
        #[cfg(target_os = "macos")]
        update_macos_tray_connections(&state.connections, cx);
        cx.observe_global::<updates::Feed>(|_, cx| cx.notify())
            .detach();
        cx.observe_global::<self_update::AppUpdate>(|_, cx| cx.notify())
            .detach();
        #[cfg(target_os = "macos")]
        cx.observe_window_activation(window, |home, window, cx| {
            if window.is_window_active() && home.section == dashboard::Section::Settings {
                home.refresh_login_startup(cx);
            }
        })
        .detach();
        state.start_state_watch(cx);
        state.run(Work::Refresh, cx);
        state
    }

    /// Watch for changes made outside this window (for example a remote update
    /// restarting the gateway). Poll only the lightweight service/version
    /// probe; a full snapshot is run only when that fingerprint changed.
    fn start_state_watch(&self, cx: &mut Context<Self>) {
        let clock = cx.background_executor().clone();
        cx.spawn(async move |home, cx| {
            loop {
                clock.timer(STATE_POLL_INTERVAL).await;

                let current = home.update(cx, |home, _| {
                    if home.busy.is_some() || home.editing_dialog {
                        return None;
                    }
                    Some(StateProbe {
                        service: home.service.clone(),
                        installed: home.installed.clone(),
                    })
                });
                let Ok(current) = current else { break };
                let Some(current) = current else { continue };

                let probe = clock.spawn(async { probe_state() }).await;
                let Ok(probe) = probe else { continue };
                if !state_probe_changed(&current, &probe) {
                    continue;
                }

                match home.update(cx, |home, _| home.busy.is_none() && !home.editing_dialog) {
                    Ok(true) => {}
                    Ok(false) => continue,
                    Err(_) => break,
                }

                let snapshot = clock.spawn(async { snapshot(None) }).await;
                let Ok(Change::State {
                    service,
                    installed,
                    external_address,
                    saved_listener,
                    error: _,
                }) = snapshot
                else {
                    continue;
                };

                let applied = home.update(cx, |home, cx| {
                    if home.busy.is_some() || home.editing_dialog {
                        return false;
                    }
                    // A manual action may have refreshed the window while the
                    // snapshot was running. Never overwrite newer UI state.
                    let unchanged = StateProbe {
                        service: home.service.clone(),
                        installed: home.installed.clone(),
                    };
                    if unchanged != current {
                        return false;
                    }
                    // The snapshot treats a failed `dsh version` or
                    // `gateway listen` query as absent. For a silent refresh,
                    // keep the last displayed value instead of blanking it.
                    let installed = installed.or_else(|| home.installed.clone());
                    let saved_listener = saved_listener.or(home.saved_listener);
                    home.apply_state(service, installed, external_address, saved_listener);
                    cx.notify();
                    true
                });
                if applied.is_err() {
                    break;
                }
            }
        })
        .detach();
    }

    fn apply_state(
        &mut self,
        service: Option<Service>,
        installed: Option<String>,
        external_address: Option<String>,
        saved_listener: Option<SocketAddr>,
    ) {
        if service.is_none() {
            self.pairing = Pairing::Hidden;
        } else if let Pairing::Showing(code) = &self.pairing
            && !service.as_ref().is_some_and(|service| {
                service.supports_phone_pairing() && service.urls.contains(&code.address)
            })
        {
            self.pairing = Pairing::ChooseAddress;
        }
        self.service = service;
        self.installed = installed;
        self.external_address = external_address;
        self.saved_listener = saved_listener;
    }

    #[cfg(target_os = "macos")]
    fn refresh_login_startup(&mut self, cx: &mut Context<Self>) {
        if !self.changing_login_startup {
            self.login_startup_status = login_startup::status();
            cx.notify();
        }
    }

    #[cfg(target_os = "macos")]
    fn set_login_startup(&mut self, enabled: bool, cx: &mut Context<Self>) {
        use login_startup::Status;

        if self.changing_login_startup
            || self.login_startup_status == Status::Unavailable
            || (enabled && self.login_startup_status == Status::Enabled)
            || (!enabled && self.login_startup_status == Status::Disabled)
        {
            return;
        }
        self.changing_login_startup = true;
        self.message = None;
        let change = cx.background_executor().spawn(async move {
            let result = login_startup::set_enabled(enabled);
            let status = result
                .as_ref()
                .copied()
                .unwrap_or_else(|_| login_startup::status());
            (status, result.err())
        });
        cx.spawn(async move |home, cx| {
            let (status, error) = change.await;
            let _ = home.update(cx, |home, cx| {
                home.changing_login_startup = false;
                home.login_startup_status = status;
                home.message = error.map(|error| {
                    format!(
                        "{} {error}",
                        home.language
                            .text("Couldn’t change the login item.", "无法更改登录项。",),
                    )
                });
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }

    #[cfg(target_os = "macos")]
    fn open_login_items(&mut self, cx: &mut Context<Self>) {
        if let Err(error) = login_startup::open_login_items() {
            self.message = Some(format!(
                "{} {error}",
                self.language.text(
                    "Couldn’t open Login Items in System Settings.",
                    "无法打开系统设置中的登录项。",
                ),
            ));
            cx.notify();
        }
    }

    fn select_language(&mut self, preference: Preference, cx: &mut Context<Self>) {
        if preference == self.language_preference {
            return;
        }
        if let Err(error) = preference.save() {
            self.message = Some(format!(
                "{} {error}",
                self.language
                    .text("Couldn’t save the language setting.", "无法保存语言设置。"),
            ));
        } else {
            self.language_preference = preference;
            self.language = preference.language();
            self.message = None;
            #[cfg(target_os = "macos")]
            {
                set_macos_menus(cx, self.language);
                cx.set_global(MenuLanguage(self.language));
                workspace::set_language(cx, self.language);
            }
        }
        cx.notify();
    }

    fn select_accent(&mut self, accent: Accent, cx: &mut Context<Self>) {
        if accent == self.accent {
            return;
        }
        if let Err(error) = accent.save() {
            self.message = Some(format!(
                "{} {error}",
                self.language
                    .text("Couldn’t save the accent color.", "无法保存主题色。"),
            ));
        } else {
            self.accent = accent;
            self.message = None;
        }
        cx.notify();
    }

    fn run(&mut self, work: Work, cx: &mut Context<Self>) {
        if self.busy.is_some() || self.editing_dialog {
            return;
        }
        let copy = matches!(work, Work::Copy);
        let prepare_pairing = matches!(work, Work::PreparePairing);
        self.busy = Some(match work {
            Work::Refresh => ("Checking service…", "正在检查服务…"),
            Work::Start => ("Starting DSH…", "正在启动 DSH…"),
            Work::Stop => ("Stopping DSH…", "正在停止 DSH…"),
            Work::RestartGateway => ("Restarting DSH…", "正在重启 DSH…"),
            Work::SetExposure(_) => ("Saving the listener setting…", "正在保存监听设置…"),
            Work::Open | Work::Copy => ("Getting the workspace link…", "正在获取工作区链接…"),
            Work::SetAddress(_) => ("Saving the external address…", "正在保存外部地址…"),
            Work::PreparePairing => ("Checking pairing addresses…", "正在检查配对地址…"),
            Work::PairPhone(_) => ("Generating QR code…", "正在生成二维码…"),
            Work::Install(_) => ("Installing DSH…", "正在安装 DSH…"),
            Work::Update(_) => ("Updating DSH…", "正在更新 DSH…"),
        });
        self.message = None;
        self.confirm = None;
        let task = cx.background_executor().spawn(async move { execute(work) });
        cx.spawn(async move |home, cx| {
            let result = task.await;
            let _ = home.update(cx, |home, cx| {
                home.busy = None;
                match result {
                    Ok(Change::State {
                        service,
                        installed,
                        external_address,
                        saved_listener,
                        error,
                    }) => {
                        home.apply_state(service, installed, external_address, saved_listener);
                        home.message = error.map(|error| {
                            format!(
                                "{} {error}",
                                home.language
                                    .text("Couldn’t complete the operation.", "操作未完成。"),
                            )
                        });
                        if prepare_pairing
                            && matches!(home.pairing, Pairing::ChooseAddress)
                            && home.supports_phone_pairing()
                            && let [address] = home.network_addresses().as_slice()
                        {
                            let address = (*address).to_owned();
                            home.run(Work::PairPhone(address), cx);
                        }
                    }
                    Ok(Change::Workspace(ticket)) => home.access(&ticket.url, copy, cx),
                    Ok(Change::PhoneCode(code)) => home.pairing = Pairing::Showing(code),
                    Err(error) => {
                        home.message = Some(format!(
                            "{} {error}",
                            home.language.text("Operation failed.", "操作失败。")
                        ))
                    }
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }

    fn access(&mut self, url: &str, copy: bool, cx: &mut Context<Self>) {
        if copy {
            cx.write_to_clipboard(ClipboardItem::new_string(url.to_owned()));
        } else if let Err(error) = workspace::open(url, cx) {
            self.message = Some(error.to_string());
        }
    }

    fn supports_phone_pairing(&self) -> bool {
        self.service
            .as_ref()
            .is_some_and(Service::supports_phone_pairing)
    }

    fn network_addresses(&self) -> Vec<&str> {
        self.service
            .iter()
            .flat_map(|service| &service.urls)
            .map(String::as_str)
            .filter(|address| pairing::is_network_address(address))
            .collect()
    }

    fn edit_address(&mut self, window: &Window, cx: &mut Context<Self>) {
        if self.busy.is_some() || self.editing_dialog {
            return;
        }
        let dialog = match gateway_address::edit(
            self.external_address.clone().unwrap_or_default(),
            window,
            cx.foreground_executor(),
        ) {
            Ok(dialog) => dialog,
            Err(error) => {
                self.message = Some(error.to_string());
                cx.notify();
                return;
            }
        };
        self.editing_dialog = true;
        cx.spawn(async move |home, cx| {
            let result = dialog
                .await
                .and_then(|value| value.as_deref().map(gateway_address::normalize).transpose());
            let _ = home.update(cx, |home, cx| {
                home.editing_dialog = false;
                match result {
                    Ok(Some(address)) => home.run(Work::SetAddress(address), cx),
                    Ok(None) => {}
                    Err(error) => home.message = Some(error.to_string()),
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }

    fn add_connection(&mut self, window: &Window, cx: &mut Context<Self>) {
        if self.editing_dialog {
            return;
        }
        let dialog = match gateway_address::add_connection(window, cx.foreground_executor()) {
            Ok(dialog) => dialog,
            Err(error) => {
                self.connection_error = Some(error.to_string());
                cx.notify();
                return;
            }
        };
        self.editing_dialog = true;
        self.confirm = None;
        let language = self.language;
        let background = cx.background_executor().clone();
        cx.spawn(async move |home, cx| {
            let result = match dialog.await {
                Ok(Some(link)) => background
                    .spawn(async move {
                        let dir = locale::config_dir()?;
                        remote_connections::save(&dir, &link, language)
                    })
                    .await
                    .map(Some),
                Ok(None) => Ok(None),
                Err(error) => Err(error),
            };
            #[cfg(target_os = "macos")]
            if let Ok(Some(connections)) = &result {
                let _ = cx.update(|cx| update_macos_tray_connections(connections, cx));
            }
            let _ = home.update(cx, |home, cx| {
                home.editing_dialog = false;
                match result {
                    Ok(Some(connections)) => {
                        home.connections = connections;
                        home.connection_error = None;
                    }
                    Ok(None) => {}
                    Err(error) => home.connection_error = Some(error.to_string()),
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }

    fn open_connection(&mut self, id: &str, cx: &mut Context<Self>) {
        if let Some(connection) = self.connections.iter().find(|item| item.id() == id) {
            self.connection_error = workspace::open_remote(connection.access_url(), id, cx)
                .err()
                .map(|error| error.to_string());
            cx.notify();
        }
    }

    fn set_connections(&mut self, connections: Vec<remote_connections::Connection>, _cx: &App) {
        #[cfg(target_os = "macos")]
        update_macos_tray_connections(&connections, _cx);
        self.connections = connections;
        self.connection_error = None;
    }

    fn remove_connection(&mut self, id: &str, cx: &mut Context<Self>) {
        self.confirm = None;
        match locale::config_dir().and_then(|dir| remote_connections::remove(&dir, id)) {
            Ok(connections) => self.set_connections(connections, cx),
            Err(error) => self.connection_error = Some(error.to_string()),
        }
        cx.notify();
    }

    fn toggle_pairing(&mut self, cx: &mut Context<Self>) {
        if self.busy.is_some() || self.editing_dialog || self.service.is_none() {
            return;
        }
        self.message = None;
        if matches!(self.pairing, Pairing::Hidden) {
            self.pairing = Pairing::ChooseAddress;
            self.run(Work::PreparePairing, cx);
        } else {
            self.pairing = Pairing::Hidden;
        }
        cx.notify();
    }
}

fn saved_connections() -> Result<Vec<remote_connections::Connection>> {
    remote_connections::load(&locale::config_dir()?)
}

fn saved_connection(id: &str) -> Result<remote_connections::Connection> {
    saved_connections()?
        .into_iter()
        .find(|connection| connection.id() == id)
        .context(Language::current().text(
            "This saved connection is no longer available.",
            "这条已保存的连接已不可用。",
        ))
}

fn execute(work: Work) -> Result<Change> {
    match work {
        Work::Refresh | Work::PreparePairing => snapshot(None),
        Work::Start => {
            cli(&["start"])?;
            snapshot(None)
        }
        Work::Stop => {
            cli(&["stop"])?;
            snapshot(None)
        }
        Work::RestartGateway => {
            let error = cli(&["stop"])
                .and_then(|_| cli(&["start"]))
                .err()
                .map(|error| error.to_string());
            snapshot(error)
        }
        Work::SetExposure(expose) => {
            cli(&["gateway", "listen", if expose { "all" } else { "local" }])?;
            snapshot(None)
        }
        Work::Open | Work::Copy => Ok(Change::Workspace(workspace_ticket()?)),
        Work::SetAddress(address) => {
            cli(&[
                "gateway",
                "address",
                address.as_deref().unwrap_or("--clear"),
            ])?;
            snapshot(None)
        }
        Work::PairPhone(address) => {
            if !pairing::is_network_address(&address) {
                bail!("Invalid gateway address for pairing");
            }
            if !current_service()?.is_some_and(|service| {
                service.supports_phone_pairing() && service.urls.contains(&address)
            }) {
                return snapshot(None);
            }
            let issued = cli(&[
                "token",
                "create",
                "Device pairing",
                "--url",
                &address,
                "--json",
            ])?;
            let issued: Issued = serde_json::from_str(&issued)?;
            let matrix = match QrCode::new(issued.url.as_bytes()) {
                Ok(matrix) => Arc::new(matrix),
                Err(error) => {
                    let _ = cli(&["token", "revoke", &issued.id]);
                    return Err(error).context("generate QR code");
                }
            };
            Ok(Change::PhoneCode(PhoneCode {
                address,
                link: issued.url,
                matrix,
            }))
        }
        Work::Install(version) => {
            cli(&["dsh", "install", &version])?;
            snapshot(None)
        }
        Work::Update(version) => match cli(&["dsh", "update", &version, "--json"]) {
            Ok(_) => snapshot(None),
            Err(error) => snapshot(Some(error.to_string())),
        },
    }
}

fn workspace_ticket() -> Result<Issued> {
    let issued = cli(&["token", "desktop", "--json"])?;
    Ok(serde_json::from_str(&issued)?)
}

#[cfg(target_os = "macos")]
fn start_workspace() -> Result<Issued> {
    cli(&["start"])?;
    workspace_ticket()
}

#[cfg(target_os = "linux")]
fn start_workspace_gateway() -> Result<Service> {
    let state = cli(&["start"])?;
    Ok(serde_json::from_str(&state)?)
}

fn current_service() -> Result<Option<Service>> {
    Ok(serde_json::from_str(&cli(&["status", "--json"])?)?)
}

fn query_installed_version() -> Result<String> {
    cli(&["dsh", "version"])
}

fn installed_version() -> Option<String> {
    query_installed_version().ok()
}

/// The cheap part of a refresh: two queries instead of the full four-command
/// snapshot. The full snapshot (including addresses and listener settings) is
/// only fetched when this probe differs from what the window displays.
fn probe_state() -> Result<StateProbe> {
    let service = current_service()?;
    let installed = query_installed_version()?;
    Ok(StateProbe {
        service,
        installed: Some(installed),
    })
}

fn state_probe_changed(current: &StateProbe, seen: &StateProbe) -> bool {
    current != seen
}

fn snapshot(error: Option<String>) -> Result<Change> {
    let service = current_service()?;
    let installed = installed_version();
    let external_address = serde_json::from_str(&cli(&["gateway", "address"])?)?;
    let saved_listener = cli(&["gateway", "listen"])
        .ok()
        .and_then(|output| serde_json::from_str(&output).ok());
    Ok(Change::State {
        service,
        installed,
        external_address,
        saved_listener,
        error,
    })
}

pub(crate) fn cli_output(arguments: &[&str]) -> Result<std::process::Output> {
    let program = std::env::var_os("DSHCTL_BIN")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            let sibling = std::env::current_exe()
                .ok()
                .map(|path| path.with_file_name("dshctl"));
            sibling
                .filter(|path| path.is_file())
                .unwrap_or_else(|| PathBuf::from("dshctl"))
        });
    let mut command = Command::new(&program);
    command.args(arguments);
    #[cfg(target_os = "macos")]
    {
        use std::os::unix::process::CommandExt;
        configure_macos_command(&mut command)?;
        // The GPUI worker is a dispatch thread with SIGCHLD blocked. Tokio
        // in dshctl needs that signal to observe its own subprocess exits.
        unsafe {
            command.pre_exec(|| {
                let mut signals = 0;
                if libc::sigemptyset(&mut signals) == -1
                    || libc::sigaddset(&mut signals, libc::SIGCHLD) == -1
                    || libc::sigprocmask(libc::SIG_UNBLOCK, &signals, std::ptr::null_mut()) == -1
                {
                    return Err(std::io::Error::last_os_error());
                }
                Ok(())
            });
        }
    }
    command.output().with_context(|| {
        format!(
            "Launch {}. Install dshctl or set DSHCTL_BIN.",
            program.display()
        )
    })
}

fn cli(arguments: &[&str]) -> Result<String> {
    let output = cli_output(arguments)?;
    if !output.status.success() {
        let error = String::from_utf8_lossy(&output.stderr);
        bail!("{}", error.trim().chars().take(400).collect::<String>());
    }
    Ok(String::from_utf8(output.stdout)?.trim().to_owned())
}

#[cfg(target_os = "macos")]
fn configure_macos_command(command: &mut Command) -> Result<()> {
    let inherited = std::env::var_os("PATH").unwrap_or_default();
    let mut paths: Vec<_> = std::env::split_paths(&inherited)
        .filter(|path| !path.as_os_str().is_empty())
        .collect();
    let mut add = |path: PathBuf| {
        if path.is_absolute() && path.is_dir() && !paths.contains(&path) {
            paths.push(path);
        }
    };
    if let Some(home) = std::env::var_os("HOME")
        .map(PathBuf::from)
        .filter(|home| home.is_absolute())
    {
        for directory in [".npm-global/bin", ".local/bin", ".volta/bin"] {
            add(home.join(directory));
        }
        let fnm_locations = [
            std::env::var_os("FNM_DIR").map(PathBuf::from),
            Some(home.join(".fnm")),
            Some(home.join(".local/share/fnm")),
            Some(home.join("Library/Application Support/fnm")),
        ];
        for directory in fnm_locations.into_iter().flatten() {
            let default = directory.join("aliases/default");
            add(default.join("bin"));
            add(default.join("installation/bin"));
        }
        if std::env::current_dir().is_ok_and(|directory| directory == std::path::Path::new("/")) {
            command.current_dir(home);
        }
    }
    for directory in [
        "/opt/homebrew/bin",
        "/usr/local/bin",
        "/usr/bin",
        "/bin",
        "/usr/sbin",
        "/sbin",
    ] {
        add(PathBuf::from(directory));
    }
    command.env("PATH", std::env::join_paths(paths)?);
    Ok(())
}

fn window(cx: &mut App) -> Result<WindowHandle<Home>> {
    if let Some(existing) = cx
        .windows()
        .into_iter()
        .find_map(|window| window.downcast::<Home>())
    {
        existing.update(cx, |_, window, _| window.activate_window())?;
        #[cfg(target_os = "macos")]
        set_macos_dock_visible(true);
        cx.activate(true);
        return Ok(existing);
    }
    let bounds = Bounds::centered(None, size(px(830.), px(650.)), cx);
    let handle = cx.open_window(
        WindowOptions {
            titlebar: Some(TitlebarOptions {
                title: Some(APP_NAME.into()),
                appears_transparent: true,
                traffic_light_position: Some(point(px(12.), px(12.))),
            }),
            window_bounds: Some(WindowBounds::Windowed(bounds)),
            app_id: Some("com.bbbond.dsh-desktop".into()),
            window_min_size: Some(size(px(660.), px(480.))),
            ..Default::default()
        },
        |window, cx| cx.new(|cx| Home::new(window, cx)),
    )?;
    #[cfg(target_os = "macos")]
    set_macos_dock_visible(true);
    cx.activate(true);
    Ok(handle)
}

fn show_window(cx: &mut App) {
    if let Err(error) = window(cx) {
        eprintln!("Open {APP_NAME}: {error:#}");
    }
}

fn application() {
    let application = Application::new();
    application.on_reopen(show_window);
    application.run(|cx| {
        updates::start(cx);
        self_update::start(cx);
        let key = if cfg!(target_os = "macos") {
            "cmd-w"
        } else {
            "ctrl-w"
        };
        cx.bind_keys([KeyBinding::new(key, CloseWindow, None)]);
        #[cfg(target_os = "macos")]
        {
            let language = Language::current();
            cx.set_global(MenuLanguage(language));
            cx.bind_keys([
                KeyBinding::new("cmd-q", QuitDesktop, None),
                KeyBinding::new("cmd-x", Cut, None),
                KeyBinding::new("cmd-c", Copy, None),
                KeyBinding::new("cmd-v", Paste, None),
                KeyBinding::new("cmd-a", SelectAll, None),
                KeyBinding::new("cmd-r", RefreshWorkspace, None),
            ]);
            cx.on_action(|_: &QuitDesktop, cx| cx.quit());
            set_macos_menus(cx, language);
            macos_tray(cx, language);
        }
        show_window(cx);
    });
}

#[cfg(target_os = "macos")]
struct MenuLanguage(Language);

#[cfg(target_os = "macos")]
impl gpui::Global for MenuLanguage {}

#[cfg(target_os = "macos")]
struct MacTray(std::rc::Rc<tray::Tray>);

#[cfg(target_os = "macos")]
impl gpui::Global for MacTray {}

#[cfg(target_os = "macos")]
fn update_macos_tray_connections(connections: &[remote_connections::Connection], cx: &App) {
    if let Some(tray) = cx.try_global::<MacTray>()
        && let Err(error) = tray.0.set_connections(connections)
    {
        eprintln!("Could not update the menu bar connections: {error:#}");
    }
}

#[cfg(target_os = "macos")]
fn set_macos_menus(cx: &mut App, language: Language) {
    use gpui::{Menu, MenuItem, OsAction};

    cx.set_menus(vec![
        Menu {
            name: APP_NAME.into(),
            items: vec![
                MenuItem::action(language.text("Close Window", "关闭窗口"), CloseWindow),
                MenuItem::separator(),
                MenuItem::action(
                    language.text("Quit DSH Connect", "退出 DSH Connect"),
                    QuitDesktop,
                ),
            ],
        },
        Menu {
            name: language.text("Edit", "编辑").into(),
            items: vec![
                MenuItem::os_action(language.text("Cut", "剪切"), Cut, OsAction::Cut),
                MenuItem::os_action(language.text("Copy", "复制"), Copy, OsAction::Copy),
                MenuItem::os_action(language.text("Paste", "粘贴"), Paste, OsAction::Paste),
                MenuItem::separator(),
                MenuItem::os_action(
                    language.text("Select All", "全选"),
                    SelectAll,
                    OsAction::SelectAll,
                ),
            ],
        },
        Menu {
            name: language.text("View", "视图").into(),
            items: vec![MenuItem::action(
                language.text("Refresh Page", "刷新页面"),
                RefreshWorkspace,
            )],
        },
    ]);
}

#[cfg(target_os = "macos")]
fn open_workspace_from_tray(cx: &mut App, opening: std::rc::Rc<std::cell::Cell<bool>>) {
    if opening.get() {
        return;
    }
    opening.set(true);
    let launch = cx.background_executor().spawn(async { start_workspace() });
    cx.spawn(async move |cx| {
        let launch = launch.await;
        opening.set(false);
        let _ = cx.update(|cx| {
            if let Err(error) = launch.and_then(|ticket| workspace::open(&ticket.url, cx)) {
                let message = format!(
                    "{} {error:#}",
                    cx.global::<MenuLanguage>()
                        .0
                        .text("Couldn’t open the workspace.", "无法打开工作区。")
                );
                if let Ok(home) = window(cx) {
                    let _ = home.update(cx, |home, _, cx| {
                        home.section = dashboard::Section::Workspace;
                        home.message = Some(message);
                        cx.notify();
                    });
                } else {
                    eprintln!("{message}");
                }
            } else if let Some(home) = cx
                .windows()
                .into_iter()
                .find_map(|window| window.downcast::<Home>())
            {
                let _ = home.update(cx, |home, _, cx| home.run(Work::Refresh, cx));
            }
        });
    })
    .detach();
}

#[cfg(target_os = "macos")]
fn open_connection_from_tray(cx: &mut App, id: &str) {
    let result = saved_connection(id)
        .and_then(|connection| workspace::open_remote(connection.access_url(), id, cx));
    if let Err(error) = result {
        if let Ok(home) = window(cx) {
            let _ = home.update(cx, |home, _, cx| {
                home.section = dashboard::Section::Connections;
                if let Ok(connections) = saved_connections() {
                    home.set_connections(connections, cx);
                }
                home.connection_error = Some(error.to_string());
                cx.notify();
            });
        } else {
            eprintln!("Could not open a saved connection: {error:#}");
        }
    }
}

#[cfg(target_os = "macos")]
fn set_macos_dock_visible(visible: bool) {
    use objc2::MainThreadMarker;
    use objc2_app_kit::{NSApplication, NSApplicationActivationPolicy};

    let mtm = MainThreadMarker::new().expect("macOS Dock visibility is updated on the main thread");
    let app = NSApplication::sharedApplication(mtm);
    let policy = if visible {
        NSApplicationActivationPolicy::Regular
    } else {
        NSApplicationActivationPolicy::Accessory
    };
    if app.activationPolicy() != policy && !app.setActivationPolicy(policy) {
        eprintln!("Could not update the Dock icon visibility");
    }
}

#[cfg(target_os = "macos")]
fn macos_tray(cx: &mut App, language: Language) {
    let tray = match tray::Tray::new(language) {
        Ok(tray) => std::rc::Rc::new(tray),
        Err(error) => {
            eprintln!("Could not create the menu bar item: {error:#}");
            cx.on_window_closed(|cx| {
                if cx.windows().is_empty() {
                    cx.quit();
                }
            })
            .detach();
            return;
        }
    };
    cx.set_global(MacTray(tray.clone()));
    if let Ok(connections) = saved_connections() {
        update_macos_tray_connections(&connections, cx);
    }
    cx.on_window_closed(|cx| {
        if !cx.windows().is_empty() {
            return;
        }
        // GPUI reports removal before AppKit finishes closing the NSWindow.
        // Enqueue the policy change after GPUI has queued that native close.
        cx.defer(|cx| {
            cx.spawn(async |cx| {
                let _ = cx.update(|cx| {
                    if cx.windows().is_empty() {
                        set_macos_dock_visible(false);
                    }
                });
            })
            .detach();
        });
    })
    .detach();
    let localized_tray = tray.clone();
    cx.observe_global::<MenuLanguage>(move |cx| {
        localized_tray.set_language(cx.global::<MenuLanguage>().0);
    })
    .detach();
    let clock = cx.background_executor().clone();
    let opening = std::rc::Rc::new(std::cell::Cell::new(false));
    cx.spawn(async move |cx| {
        loop {
            match tray.next() {
                Some(tray::Action::Open) => {
                    let _ = cx.update(show_window);
                }
                Some(tray::Action::OpenWorkspace) => {
                    let _ = cx.update(|cx| open_workspace_from_tray(cx, opening.clone()));
                }
                Some(tray::Action::OpenConnection(id)) => {
                    let _ = cx.update(|cx| open_connection_from_tray(cx, &id));
                }
                Some(tray::Action::Quit) => {
                    let _ = cx.update(|cx| cx.quit());
                    break;
                }
                None => {}
            }
            clock.timer(Duration::from_millis(100)).await;
        }
    })
    .detach();
}

#[cfg(target_os = "linux")]
fn linux_tray() -> Result<()> {
    // GPUI exits its Linux event loop when the last window closes. Keep the
    // panel item in its own GTK process and relaunch the GPUI process on demand.
    gtk::init().context("initialize the Linux status tray")?;
    let mut language = Language::current();
    let tray = tray::Tray::new(language)?;
    let refresh_connections = |tray: &tray::Tray| {
        let connections = saved_connections().unwrap_or_default();
        let _ = tray.set_connections(&connections);
    };
    refresh_connections(&tray);
    let executable = std::env::current_exe()?;
    let mut window = Command::new(&executable).arg("--window").spawn()?;
    let mut next_check = std::time::Instant::now() + updates::CHECK_INTERVAL;
    let mut next_settings_check = std::time::Instant::now() + Duration::from_millis(500);
    gtk::glib::timeout_add_local(Duration::from_millis(100), move || {
        if std::time::Instant::now() >= next_settings_check {
            next_settings_check = std::time::Instant::now() + Duration::from_millis(500);
            let current = Language::current();
            if current != language {
                language = current;
                tray.set_language(language);
            }
            refresh_connections(&tray);
        }
        if std::time::Instant::now() >= next_check {
            next_check = std::time::Instant::now() + updates::CHECK_INTERVAL;
            if matches!(window.try_wait(), Ok(Some(_))) {
                std::thread::spawn(updates::check_without_window);
            }
        }
        match tray.next() {
            Some(tray::Action::Open) => match window.try_wait() {
                Ok(Some(_)) => match Command::new(&executable).arg("--window").spawn() {
                    Ok(child) => window = child,
                    Err(error) => eprintln!("Open {APP_NAME}: {error}"),
                },
                Ok(None) => {}
                Err(error) => eprintln!("Check {APP_NAME} window: {error}"),
            },
            Some(tray::Action::OpenWorkspace) => {
                match Command::new(&executable).arg("--open-workspace").spawn() {
                    Ok(mut child) => {
                        std::thread::spawn(move || {
                            let _ = child.wait();
                        });
                    }
                    Err(error) => eprintln!("Open workspace: {error}"),
                }
            }
            Some(tray::Action::OpenConnection(id)) => {
                if let Err(error) = saved_connection(&id)
                    .and_then(|connection| workspace::gtk_open_saved_workspace(&connection))
                {
                    eprintln!(
                        "{} {error}",
                        language.text(
                            "Could not open the remote connection.",
                            "无法打开远程连接。"
                        )
                    );
                }
            }
            Some(tray::Action::Quit) => {
                let _ = window.kill();
                let _ = window.wait();
                gtk::main_quit();
                return gtk::glib::ControlFlow::Break;
            }
            None => {}
        }
        gtk::glib::ControlFlow::Continue
    });
    gtk::main();
    Ok(())
}

fn main() -> Result<()> {
    #[cfg(target_os = "linux")]
    match std::env::args().nth(1).as_deref() {
        Some("--open-workspace") => return workspace::gtk_open_managed_workspace(),
        Some("--workspace") => return workspace::gtk_workspace(),
        Some("--window") => {}
        _ => return linux_tray(),
    }
    application();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn service(version: &str, listen: &str) -> Service {
        Service {
            listen: listen.parse().unwrap(),
            upstream: Some("127.0.0.1:9000".parse().unwrap()),
            urls: vec![format!("http://{listen}/")],
            dsh_version: version.to_owned(),
        }
    }

    fn probe(version: &str, installed: Option<&str>) -> StateProbe {
        StateProbe {
            service: Some(service(version, "127.0.0.1:8048")),
            installed: installed.map(str::to_owned),
        }
    }

    #[test]
    fn probe_is_unchanged_when_running_and_installed_versions_match() {
        let current = probe("0.3.0-rc.3", Some("0.3.0-rc.3"));
        assert!(!state_probe_changed(&current, &current.clone()));
    }

    #[test]
    fn probe_detects_installed_or_running_version_changes() {
        let current = probe("0.3.0-rc.3", Some("0.3.0-rc.3"));
        assert!(state_probe_changed(
            &current,
            &probe("0.3.0-rc.3", Some("0.3.0-rc.4"))
        ));
        assert!(state_probe_changed(
            &current,
            &probe("0.3.0-rc.4", Some("0.3.0-rc.3"))
        ));
        assert!(state_probe_changed(&current, &probe("0.3.0-rc.3", None)));
    }

    #[test]
    fn probe_detects_service_presence_and_listener_changes() {
        let current = probe("0.3.0-rc.3", Some("0.3.0-rc.3"));
        let stopped = StateProbe {
            service: None,
            installed: Some("0.3.0-rc.3".to_owned()),
        };
        assert!(state_probe_changed(&current, &stopped));
        assert!(state_probe_changed(&stopped, &current));

        let moved = StateProbe {
            service: Some(service("0.3.0-rc.3", "127.0.0.1:9048")),
            installed: Some("0.3.0-rc.3".to_owned()),
        };
        assert!(state_probe_changed(&current, &moved));
    }
}
