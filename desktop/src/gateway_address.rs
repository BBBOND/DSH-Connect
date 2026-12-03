use anyhow::{Context, Result, ensure};
use gpui::{ForegroundExecutor, Task, Window};
use url::Url;

use crate::locale::Language;

struct EditorText {
    title: &'static str,
    description: &'static str,
    save: &'static str,
    cancel: &'static str,
    placeholder: &'static str,
    secure: bool,
}

impl EditorText {
    fn external_address(language: Language) -> Self {
        Self {
            title: language.text("External address", "外部地址"),
            description: language.text(
                "Enter the HTTP or HTTPS address clients use. An empty field removes the manual address.",
                "输入客户端使用的 HTTP 或 HTTPS 地址。留空可清除手动设置的地址。",
            ),
            save: language.text("Save", "保存"),
            cancel: language.text("Cancel", "取消"),
            placeholder: "https://dsh.example.com:8443/",
            secure: false,
        }
    }

    fn remote_connection(language: Language) -> Self {
        Self {
            title: language.text("Add connection", "添加连接"),
            description: language.text(
                "Paste a launch link or gateway address from another device running DSH Connect.",
                "粘贴另一台设备上 DSH Connect 的启动链接或网关地址。",
            ),
            save: language.text("Add", "添加"),
            cancel: language.text("Cancel", "取消"),
            placeholder: "https://gateway.example.com:8443/",
            secure: true,
        }
    }
}

pub fn normalize(value: &str) -> Result<Option<String>> {
    let value = value.trim();
    if value.is_empty() {
        return Ok(None);
    }
    let language = Language::current();
    let url = Url::parse(value).context(language.text(
        "Enter a full HTTP or HTTPS URL",
        "请输入完整的 HTTP 或 HTTPS 地址",
    ))?;
    ensure!(
        matches!(url.scheme(), "http" | "https")
            && url.host().is_some()
            && url.username().is_empty()
            && url.password().is_none()
            && url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none(),
        language.text(
            "Enter a root HTTP or HTTPS URL without credentials, a path, query parameters, or a fragment",
            "请输入 HTTP 或 HTTPS 根地址，请移除凭据、路径、查询参数和片段",
        )
    );
    Ok(Some(url.into()))
}

pub fn edit(
    current: String,
    window: &Window,
    executor: &ForegroundExecutor,
) -> Result<Task<Result<Option<String>>>> {
    prompt(
        current,
        EditorText::external_address(Language::current()),
        window,
        executor,
    )
}

pub fn add_connection(
    window: &Window,
    executor: &ForegroundExecutor,
) -> Result<Task<Result<Option<String>>>> {
    prompt(
        String::new(),
        EditorText::remote_connection(Language::current()),
        window,
        executor,
    )
}

#[cfg(target_os = "macos")]
fn prompt(
    current: String,
    text: EditorText,
    window: &Window,
    executor: &ForegroundExecutor,
) -> Result<Task<Result<Option<String>>>> {
    use std::cell::Cell;

    use block2::RcBlock;
    use futures_channel::oneshot;
    use objc2::{MainThreadMarker, rc::Retained};
    use objc2_app_kit::{
        NSAlert, NSAlertFirstButtonReturn, NSSecureTextField, NSTextField, NSView,
    };
    use objc2_foundation::{NSPoint, NSRect, NSSize, NSString};
    use raw_window_handle::{HasWindowHandle, RawWindowHandle};

    let language = Language::current();
    let mtm = MainThreadMarker::new().context(language.text(
        "Open address editor on the main thread",
        "请在主线程打开地址编辑器",
    ))?;
    let handle = HasWindowHandle::window_handle(window)?;
    let RawWindowHandle::AppKit(handle) = handle.as_raw() else {
        anyhow::bail!(language.text("Couldn’t open the address editor", "无法打开地址编辑器"));
    };
    // The AppKit handle borrows an NSView from the GPUI window. Retain its
    // parent before leaving the event callback to present the sheet later.
    let parent = unsafe { Retained::<NSView>::retain(handle.ns_view.cast().as_ptr()) }
        .and_then(|view| view.window())
        .context(language.text(
            "The address editor needs a window",
            "地址编辑器需要一个窗口",
        ))?;

    Ok(executor.spawn(async move {
        if !parent.isVisible() {
            return Ok(None);
        }
        let alert = NSAlert::new(mtm);
        alert.setMessageText(&NSString::from_str(text.title));
        alert.setInformativeText(&NSString::from_str(text.description));
        let _ = alert.addButtonWithTitle(&NSString::from_str(text.save));
        let cancel = alert.addButtonWithTitle(&NSString::from_str(text.cancel));
        cancel.setKeyEquivalent(&NSString::from_str("\u{1b}"));
        let frame = NSRect::new(NSPoint::ZERO, NSSize::new(360., 24.));
        let field = if text.secure {
            NSSecureTextField::initWithFrame(mtm.alloc(), frame).into_super()
        } else {
            NSTextField::initWithFrame(mtm.alloc(), frame)
        };
        field.setEditable(true);
        field.setSelectable(true);
        field.setStringValue(&NSString::from_str(&current));
        field.setPlaceholderString(Some(&NSString::from_str(text.placeholder)));
        alert.setAccessoryView(Some(&field));
        alert.window().setInitialFirstResponder(Some(&field));

        // Neither presenting the sheet nor waiting for it holds a GPUI app
        // borrow. Input method notifications can arrive while it is open.
        let (send, reply) = oneshot::channel();
        let send = Cell::new(Some(send));
        let complete = RcBlock::new(move |response| {
            if let Some(send) = send.take() {
                let value =
                    (response == NSAlertFirstButtonReturn).then(|| field.stringValue().to_string());
                let _ = send.send(value);
            }
        });
        alert.beginSheetModalForWindow_completionHandler(&parent, Some(&complete));
        drop(complete);
        Ok(reply.await.unwrap_or(None))
    }))
}

#[cfg(target_os = "linux")]
fn prompt(
    current: String,
    text: EditorText,
    _window: &Window,
    executor: &ForegroundExecutor,
) -> Result<Task<Result<Option<String>>>> {
    Ok(executor.spawn(async move { edit_gtk(&current, text) }))
}

#[cfg(target_os = "linux")]
fn edit_gtk(current: &str, text: EditorText) -> Result<Option<String>> {
    use gtk::prelude::*;

    let language = Language::current();
    gtk::init().context(language.text("Open address editor", "打开地址编辑器"))?;
    let dialog = gtk::Dialog::with_buttons(
        Some(text.title),
        None::<&gtk::Window>,
        gtk::DialogFlags::MODAL,
        &[
            (text.cancel, gtk::ResponseType::Cancel),
            (text.save, gtk::ResponseType::Accept),
        ],
    );
    dialog.set_default_response(gtk::ResponseType::Accept);
    let description = gtk::Label::new(Some(text.description));
    description.set_line_wrap(true);
    description.set_xalign(0.);
    let field = gtk::Entry::new();
    field.set_width_chars(48);
    field.set_placeholder_text(Some(text.placeholder));
    field.set_visibility(!text.secure);
    field.set_text(current);
    field.set_activates_default(true);
    let content = dialog.content_area();
    content.set_border_width(12);
    content.set_spacing(8);
    content.add(&description);
    content.add(&field);
    dialog.show_all();
    field.grab_focus();
    let value = (dialog.run() == gtk::ResponseType::Accept).then(|| field.text().to_string());
    dialog.close();
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::normalize;

    #[test]
    fn only_accepts_root_urls_without_login_credentials() {
        assert_eq!(normalize(" ").unwrap(), None);
        assert_eq!(
            normalize(" http://192.168.1.2:8048 ").unwrap().as_deref(),
            Some("http://192.168.1.2:8048/")
        );
        assert!(normalize("https://dsh.example.com:8443/").is_ok());
        for url in [
            "https://dsh.example.com/?token=test",
            "https://dsh.example.com/dsh/",
            "https://admin@dsh.example.com/",
            "file:///tmp/dsh",
        ] {
            assert!(normalize(url).is_err(), "{url}");
        }
    }
}
