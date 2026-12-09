use std::sync::LazyLock;

use anyhow::{Context, Result, ensure};
use url::{Origin, Url};
use wry::{NewWindowResponse, WebViewBuilder};

use crate::locale::Language;

const MAX_LAUNCH_URL_BYTES: usize = 8192;

#[derive(Debug, PartialEq, Eq)]
struct WorkspaceKey {
    origin: Origin,
    remote_id: Option<String>,
}

impl WorkspaceKey {
    fn new(url: &Url, remote_id: Option<&str>) -> Self {
        Self {
            origin: url.origin(),
            remote_id: remote_id.map(str::to_owned),
        }
    }

    fn title(&self, language: Language) -> String {
        let title = language.text("DSH Connect Workspace", "DSH Connect 工作区");
        match self.remote_id {
            Some(_) => format!("{title} · {}", self.origin.ascii_serialization()),
            None => title.to_owned(),
        }
    }

    #[cfg(any(target_os = "linux", test))]
    fn gtk_application_id(&self) -> String {
        use std::hash::{DefaultHasher, Hash, Hasher};

        let mut hash = DefaultHasher::new();
        self.origin.hash(&mut hash);
        let origin = hash.finish();
        match self.remote_id.as_deref() {
            Some(id) => format!("com.bbbond.dsh.Workspace.R{origin:016x}.I{id}"),
            None => format!("com.bbbond.dsh.Workspace.W{origin:016x}"),
        }
    }
}

fn checked_workspace_id(id: &str) -> Result<&str> {
    ensure!(
        !id.is_empty()
            && id.len() <= 64
            && id
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_')),
        Language::current().text("Invalid saved connection", "已保存的连接无效")
    );
    Ok(id)
}

fn workspace_open_error(language: Language) -> &'static str {
    language.text("Couldn’t open the native workspace", "无法打开桌面工作区")
}

fn launch_url(raw: &str) -> Result<Url> {
    let language = Language::current();
    ensure!(
        raw.len() <= MAX_LAUNCH_URL_BYTES,
        language.text("Workspace address is too long", "工作区地址过长")
    );
    let url =
        Url::parse(raw).context(language.text("Invalid workspace address", "工作区地址无效"))?;
    ensure!(
        matches!(url.scheme(), "http" | "https")
            && url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.fragment().is_none(),
        language.text(
            "The workspace requires an HTTP or HTTPS gateway address",
            "工作区需要 HTTP 或 HTTPS 网关地址",
        )
    );
    Ok(url)
}

fn same_origin(target: &str, origin: &Origin) -> bool {
    Url::parse(target).is_ok_and(|url| {
        matches!(url.scheme(), "http" | "https")
            && &url.origin() == origin
            && url.username().is_empty()
            && url.password().is_none()
    })
}

fn builder<'a>(url: &Url) -> WebViewBuilder<'a> {
    let origin = url.origin();
    WebViewBuilder::new()
        .with_incognito(true)
        .with_back_forward_navigation_gestures(true)
        .with_navigation_handler(move |target| same_origin(&target, &origin))
        .with_new_window_req_handler(|_, _| NewWindowResponse::Deny)
        .with_initialization_script(INPUT_GUARD_SCRIPT.as_str())
        .with_url(url.as_str())
}

/// 部分 macOS 输入路径会把函数键码当成可打印字符插进编辑器，在 composer 里表现为方块：
/// 方向键 U+F700–U+F703、Delete U+F728、Home/End/PageUp/PageDown 以及 F1–F35 等，
/// 全部落在 `NSFunctionKey` 的 U+F700–U+F747。同一路径也可能插入 C0/C1 控制字符。
/// 正常按键的 `key` 是 ArrowLeft、Delete 等名称，只在该键码被当作文本时才拦截。
const BLOCKED_CHAR_RANGES: &[(u32, u32)] = &[
    (0x0000, 0x0008), // C0，保留 Tab、LF、CR
    (0x000B, 0x000C),
    (0x000E, 0x001F),
    (0x007F, 0x009F), // DEL 与 C1
    (0xF700, 0xF747), // macOS NSFunctionKey
];

fn blocked_char_regex_class() -> String {
    BLOCKED_CHAR_RANGES
        .iter()
        .map(|&(low, high)| format!("\\u{low:04x}-\\u{high:04x}"))
        .collect()
}

fn input_guard_script() -> String {
    include_str!("input_guard.js").replace("__BLOCKED_CLASS__", &blocked_char_regex_class())
}

static INPUT_GUARD_SCRIPT: LazyLock<String> = LazyLock::new(input_guard_script);

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use gpui::{
        App, Bounds, Context, FocusHandle, TitlebarOptions, Window, WindowAppearance, WindowBounds,
        WindowHandle, WindowOptions, div, prelude::*, px, rgb, size,
    };
    use wry::{Rect, WebView, dpi::LogicalSize};

    struct Workspace {
        key: WorkspaceKey,
        focus: FocusHandle,
        webview: Option<WebView>,
    }

    impl Workspace {
        fn release_webview_focus(&self) {
            if let Some(webview) = &self.webview {
                let _ = webview.focus_parent();
            }
        }
    }

    impl Render for Workspace {
        fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
            let dark = matches!(
                window.appearance(),
                WindowAppearance::Dark | WindowAppearance::VibrantDark
            );
            div()
                .size_full()
                .bg(if dark { rgb(0x141414) } else { rgb(0xF5F5F5) })
                .track_focus(&self.focus)
                .on_action(cx.listener(|work, _: &crate::CloseWindow, window, _| {
                    work.release_webview_focus();
                    window.remove_window();
                }))
                .on_action(cx.listener(|work, _: &crate::RefreshWorkspace, _, _| {
                    if let Some(webview) = &work.webview {
                        let _ = webview.reload();
                    }
                }))
        }
    }

    fn bounds(window: &Window) -> Rect {
        let size = window.viewport_size();
        Rect {
            size: LogicalSize::new(f32::from(size.width), f32::from(size.height)).into(),
            ..Default::default()
        }
    }

    fn focus(cx: &mut App, key: &WorkspaceKey) -> bool {
        let focused = cx
            .windows()
            .into_iter()
            .filter_map(|handle| handle.downcast::<Workspace>())
            .any(|handle| {
                handle
                    .update(cx, |work, window, _| {
                        if &work.key != key {
                            return false;
                        }
                        let Some(webview) = &work.webview else {
                            return false;
                        };
                        window.activate_window();
                        let _ = webview.focus();
                        true
                    })
                    .unwrap_or(false)
            });
        if focused {
            cx.activate(true);
        }
        focused
    }

    pub fn set_language(cx: &mut App, language: Language) {
        for handle in cx
            .windows()
            .into_iter()
            .filter_map(|handle| handle.downcast::<Workspace>())
        {
            let _ = handle.update(cx, |work, window, _| {
                window.set_window_title(&work.key.title(language));
            });
        }
    }

    pub fn open(url: &Url, remote_id: Option<&str>, cx: &mut App) -> Result<()> {
        let key = WorkspaceKey::new(url, remote_id);
        // Wry activates the application while attaching its native view.
        crate::set_macos_dock_visible(true);
        if focus(cx, &key) {
            return Ok(());
        }

        let language = Language::current();
        let size = Bounds::centered(None, size(px(1050.), px(760.)), cx);
        let handle: WindowHandle<Workspace> = cx.open_window(
            WindowOptions {
                titlebar: Some(TitlebarOptions {
                    title: Some(key.title(language).into()),
                    ..Default::default()
                }),
                window_bounds: Some(WindowBounds::Windowed(size)),
                ..Default::default()
            },
            |window, cx| {
                let workspace = cx.new(|cx| {
                    let focus = cx.focus_handle();
                    focus.focus(window);
                    Workspace {
                        key,
                        focus,
                        webview: None,
                    }
                });
                let weak_workspace = workspace.downgrade();
                window.on_window_should_close(cx, move |_, cx| {
                    let _ = weak_workspace.update(cx, |work, _| work.release_webview_focus());
                    true
                });
                workspace
            },
        )?;
        handle.update(cx, |work, window, cx| {
            match builder(url)
                .with_accept_first_mouse(true)
                .with_bounds(bounds(window))
                .build_as_child(window)
            {
                Ok(webview) => {
                    let _ = webview.focus();
                    work.webview = Some(webview);
                }
                Err(_) => {
                    window.remove_window();
                    anyhow::bail!(workspace_open_error(language))
                }
            }
            cx.observe_window_bounds(window, |work, window, _| {
                if let Some(webview) = &work.webview {
                    let _ = webview.set_bounds(bounds(window));
                }
            })
            .detach();
            Ok(())
        })??;
        cx.activate(true);
        Ok(())
    }
}

#[cfg(target_os = "macos")]
pub fn set_language(cx: &mut gpui::App, language: Language) {
    mac::set_language(cx, language);
}

pub fn open(raw: &str, cx: &mut gpui::App) -> Result<()> {
    open_workspace(raw, None, cx)
}

pub fn open_remote(raw: &str, workspace_id: &str, cx: &mut gpui::App) -> Result<()> {
    open_workspace(raw, Some(checked_workspace_id(workspace_id)?), cx)
}

fn open_workspace(raw: &str, remote_id: Option<&str>, _cx: &mut gpui::App) -> Result<()> {
    let url = launch_url(raw)?;
    #[cfg(target_os = "macos")]
    {
        mac::open(&url, remote_id, _cx)
    }
    #[cfg(target_os = "linux")]
    {
        spawn_gtk(&url, remote_id)
    }
}

#[cfg(target_os = "linux")]
pub fn gtk_open_saved_workspace(connection: &crate::remote_connections::Connection) -> Result<()> {
    let id = checked_workspace_id(connection.id())?;
    let url = launch_url(connection.access_url())?;
    spawn_gtk(&url, Some(id))
}

#[cfg(target_os = "linux")]
fn spawn_gtk(url: &Url, remote_id: Option<&str>) -> Result<()> {
    use std::{
        io::Write,
        process::{Command, Stdio},
    };
    let language = Language::current();
    let mut command = Command::new(std::env::current_exe()?);
    command.arg("--workspace").args(remote_id);
    let mut child = command.stdin(Stdio::piped()).spawn()?;
    let written = child
        .stdin
        .take()
        .context(language.text("Open workspace input", "打开工作区输入流"))?
        .write_all(url.as_str().as_bytes());
    std::thread::spawn(move || {
        let _ = child.wait();
    });
    written.context(language.text("Send address to the workspace", "向工作区传递地址"))
}

#[cfg(target_os = "linux")]
fn init_gtk(language: Language) -> Result<()> {
    gtk::init().context(language.text("Initialize the native workspace", "初始化桌面工作区"))
}

#[cfg(target_os = "linux")]
pub fn gtk_workspace() -> Result<()> {
    use std::io::Read;

    let mut address = String::new();
    std::io::stdin()
        .take((MAX_LAUNCH_URL_BYTES + 1) as u64)
        .read_to_string(&mut address)?;
    let url = launch_url(&address)?;
    let language = Language::current();
    let remote_id = std::env::args_os().nth(2);
    let remote_id = remote_id
        .as_deref()
        .map(|id| {
            checked_workspace_id(
                id.to_str()
                    .context(language.text("Invalid saved connection", "已保存的连接无效"))?,
            )
        })
        .transpose()?;
    init_gtk(language)?;
    show_gtk_workspace(WorkspaceKey::new(&url, remote_id), move || Ok(url.clone()));
    Ok(())
}

#[cfg(target_os = "linux")]
pub fn gtk_open_managed_workspace() -> Result<()> {
    let language = Language::current();
    init_gtk(language)?;
    let base_url = crate::start_workspace_gateway().and_then(|service| {
        launch_url(
            service
                .urls
                .first()
                .context(language.text("DSH gateway has no address", "DSH 网关没有可用地址"))?,
        )
    });
    match base_url {
        Ok(url) => show_gtk_workspace(WorkspaceKey::new(&url, None), || {
            let ticket = crate::workspace_ticket()?;
            launch_url(&ticket.url)
        }),
        Err(error) => {
            gtk_error(
                None,
                language,
                language.text(
                    "Couldn’t start DSH or open the native workspace.",
                    "无法启动 DSH 或打开桌面工作区。",
                ),
            );
            return Err(error);
        }
    }
    Ok(())
}

#[cfg(target_os = "linux")]
fn gtk_error(parent: Option<&gtk::Window>, language: Language, message: &str) {
    use gtk::prelude::*;

    let dialog = gtk::MessageDialog::new(
        parent,
        gtk::DialogFlags::MODAL,
        gtk::MessageType::Error,
        gtk::ButtonsType::None,
        message,
    );
    dialog.add_button(language.text("Close", "关闭"), gtk::ResponseType::Close);
    dialog.run();
    dialog.close();
}

#[cfg(target_os = "linux")]
fn show_gtk_workspace(key: WorkspaceKey, load_url: impl Fn() -> Result<Url> + 'static) {
    use gtk::prelude::*;
    use std::{cell::RefCell, rc::Rc};
    use wry::WebViewBuilderExtUnix;

    // A second activation presents the existing workspace without reloading it.
    // The application ID uses the origin and the nonsecret saved connection ID.
    let app_id = key.gtk_application_id();
    let application = gtk::Application::builder().application_id(app_id).build();
    let current_view = Rc::new(RefCell::new(None));
    application.connect_activate(move |application| {
        let language = Language::current();
        if let Some(window) = application
            .active_window()
            .or_else(|| application.windows().into_iter().next())
        {
            window.set_title(&key.title(language));
            window.present();
            return;
        }

        let window = gtk::ApplicationWindow::new(application);
        window.set_title(&key.title(language));
        window.set_default_size(1050, 760);
        let content = gtk::Box::new(gtk::Orientation::Vertical, 0);
        window.add(&content);
        let webview = load_url().and_then(|url| {
            ensure!(
                url.origin() == key.origin,
                language.text("DSH gateway address changed", "DSH 网关地址已更改")
            );
            builder(&url)
                .build_gtk(&content)
                .map_err(|_| anyhow::anyhow!(workspace_open_error(language)))
        });
        match webview {
            Ok(webview) => {
                let state = current_view.clone();
                window.connect_destroy(move |_| {
                    state.borrow_mut().take();
                });
                window.show_all();
                window.present();
                let _ = webview.focus();
                current_view.replace(Some(webview));
            }
            Err(_) => {
                gtk_error(
                    Some(window.upcast_ref()),
                    language,
                    workspace_open_error(language),
                );
                window.close();
            }
        }
    });
    application.run_with_args(&["dsh-desktop"]);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_authenticated_navigation_on_the_gateway() {
        let origin = launch_url("http://127.0.0.1:8048/?token=test")
            .unwrap()
            .origin();
        assert!(same_origin("http://127.0.0.1:8048/chat", &origin));
        assert!(!same_origin("http://127.0.0.1:8049/", &origin));
        assert!(!same_origin("http://bob@127.0.0.1:8048/", &origin));
        assert!(!same_origin("https://example.org/", &origin));
        assert!(!same_origin("blob:http://127.0.0.1:8048/test", &origin));
        assert!(launch_url("https://gateway.example.org/?token=test").is_ok());
        assert!(launch_url("http://192.168.50.2/?token=test").is_ok());
        assert!(launch_url("file:///tmp/example").is_err());
    }

    #[test]
    fn remote_workspace_reuses_only_the_same_saved_connection_and_origin() {
        let url = Url::parse("https://gateway.example.org:8443/?token=example-token").unwrap();
        let managed = WorkspaceKey::new(&url, None);
        let remote = WorkspaceKey::new(&url, Some("connection-before"));
        let updated = WorkspaceKey::new(&url, Some("connection-after"));
        let other_url = Url::parse("https://gateway.example.org:9443/").unwrap();
        let other_origin = WorkspaceKey::new(&other_url, Some("connection-before"));

        assert_eq!(remote, WorkspaceKey::new(&url, Some("connection-before")));
        assert_ne!(remote, managed);
        assert_ne!(remote, updated);
        assert_ne!(remote, other_origin);
        assert_ne!(remote.gtk_application_id(), managed.gtk_application_id());
        assert_ne!(remote.gtk_application_id(), updated.gtk_application_id());
        assert_ne!(
            remote.gtk_application_id(),
            other_origin.gtk_application_id()
        );
        assert_eq!(
            remote.title(Language::English),
            "DSH Connect Workspace · https://gateway.example.org:8443"
        );
        assert!(checked_workspace_id("connection-before").is_ok());
        assert!(checked_workspace_id("bad.id/token").is_err());
    }

    fn is_blocked(code: u32) -> bool {
        BLOCKED_CHAR_RANGES
            .iter()
            .any(|&(low, high)| (low..=high).contains(&code))
    }

    #[test]
    fn blocks_every_macos_function_key_and_control_character() {
        // NSFunctionKey：方向键 F700–F703、F1–F35 F704–F726、Insert F727、
        // Delete F728、Home F729、End F72B、PageUp F72C、PageDown F72D 等。
        for code in 0xF700..=0xF747 {
            assert!(is_blocked(code), "U+{code:04X} should be blocked");
        }
        for code in 0x00..=0x1F {
            match code {
                // Tab、LF、CR 是正常编辑与换行输入。
                0x09 | 0x0A | 0x0D => assert!(!is_blocked(code)),
                _ => assert!(is_blocked(code), "U+{code:04X} should be blocked"),
            }
        }
        for code in 0x7F..=0x9F {
            assert!(is_blocked(code), "U+{code:04X} should be blocked");
        }
        // 真实输入、换行与相邻码位不能被误伤。
        for code in [
            0x09,
            0x0A,
            0x0D,
            b'a' as u32,
            '中' as u32,
            0x1F600,
            0xF6FF,
            0xF748,
            0xE000,
        ] {
            assert!(!is_blocked(code), "U+{code:04X} should be allowed");
        }
    }

    #[test]
    fn guard_script_covers_the_same_ranges() {
        let script = input_guard_script();
        assert_eq!(script.matches("const bad = /[").count(), 1);
        assert_eq!(script.matches("__BLOCKED_CLASS__").count(), 0);
        let class = script
            .split_once("const bad = /[")
            .and_then(|(_, rest)| rest.split_once("]/"))
            .map(|(class, _)| class.to_owned())
            .expect("guard script should declare one regex");
        assert_eq!(class, blocked_char_regex_class());
        assert_eq!(regex_lite_ranges(&class), BLOCKED_CHAR_RANGES);
        for marker in ["beforeinput", "keydown", "keypress", "paste"] {
            assert!(script.contains(marker), "guard should listen to {marker}");
        }
    }

    /// 守卫只做事件层过滤：写 DOM、改 value 或补发事件都会改动 DSH 的页面状态。
    /// 黑名单只能拦住常见写法，实际行为由 `desktop/tests/input_guard.test.mjs` 执行验证。
    #[test]
    fn guard_script_never_touches_page_state() {
        let script = input_guard_script();
        for forbidden in [
            "document.",
            "execCommand",
            "dispatchEvent",
            "createTreeWalker",
            "NodeFilter",
            "createRange",
            "getSelection",
            ".value",
            "textContent",
            "innerHTML",
            "setSelectionRange",
        ] {
            assert!(
                !script.contains(forbidden),
                "guard must not touch page state: {forbidden}"
            );
        }
    }

    /// 把正则字符类解析回范围表，确保脚本与常量不会各自漂移。
    fn regex_lite_ranges(script: &str) -> Vec<(u32, u32)> {
        fn hex4(bytes: &[u8], at: usize) -> Option<u32> {
            let text = std::str::from_utf8(bytes.get(at..at + 4)?).ok()?;
            u32::from_str_radix(text, 16).ok()
        }

        let bytes = script.as_bytes();
        let mut ranges = Vec::new();
        let mut index = 0;
        while index + 2 <= bytes.len() {
            if &bytes[index..index + 2] != b"\\u" {
                index += 1;
                continue;
            }
            let Some(low) = hex4(bytes, index + 2) else {
                index += 2;
                continue;
            };
            let separator = index + 6;
            if bytes.get(separator) == Some(&b'-') && bytes.get(separator + 1) == Some(&b'\\') {
                if bytes.get(separator + 2) == Some(&b'u') {
                    if let Some(high) = hex4(bytes, separator + 3) {
                        let pair = (low, high);
                        if !ranges.contains(&pair) {
                            ranges.push(pair);
                        }
                        index = separator + 7;
                        continue;
                    }
                }
            }
            index += 2;
        }
        ranges
    }
}
