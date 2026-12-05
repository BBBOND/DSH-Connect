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
        .with_initialization_script(INPUT_GUARD_SCRIPT)
        .with_url(url.as_str())
}

/// 部分 macOS 输入路径会把方向键的函数键码当成可打印字符插进编辑器，
/// 在 composer 里表现为 U+001C–U+001F 或 U+F700–U+F703 的方块。
/// 正常方向键的 key 名是 ArrowLeft 等，不受这里影响。
const INPUT_GUARD_SCRIPT: &str = r#"
(function () {
  const bad = /[\u001c-\u001f\uf700-\uf703]/;
  const badAll = /[\u001c-\u001f\uf700-\uf703]/g;
  const block = (event) => {
    const value = event.data ?? event.key;
    if (typeof value === 'string' && bad.test(value)) {
      event.preventDefault();
      event.stopImmediatePropagation();
    }
  };
  const sanitize = (target) => {
    if (!target) return;
    if (typeof target.value === 'string') {
      if (bad.test(target.value)) target.value = target.value.replace(badAll, '');
      return;
    }
    if (!target.isContentEditable && !target.querySelector) return;
    const walker = document.createTreeWalker(target, NodeFilter.SHOW_TEXT);
    let node;
    while ((node = walker.nextNode())) {
      if (bad.test(node.data)) node.data = node.data.replace(badAll, '');
    }
  };
  addEventListener('beforeinput', block, true);
  addEventListener('keydown', block, true);
  addEventListener('keypress', block, true);
  addEventListener('paste', (event) => {
    const text = event.clipboardData?.getData('text/plain') ?? '';
    if (bad.test(text)) {
      event.preventDefault();
      event.stopImmediatePropagation();
    }
  }, true);
  addEventListener('input', (event) => sanitize(event.target), true);
})();
"#;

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
}
