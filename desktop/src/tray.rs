use std::cell::RefCell;

use anyhow::Result;
use tray_icon::{
    Icon, TrayIcon, TrayIconBuilder,
    menu::{Menu, MenuEvent, MenuItem, PredefinedMenuItem, Submenu},
};

use crate::{APP_NAME, locale::Language, remote_connections::Connection};

struct ConnectionItem {
    id: String,
    address: String,
    item: MenuItem,
}

pub struct Tray {
    _icon: TrayIcon,
    open: MenuItem,
    workspace: MenuItem,
    connections: Submenu,
    connection_items: RefCell<Vec<ConnectionItem>>,
    quit: MenuItem,
}

pub enum Action {
    Open,
    OpenWorkspace,
    OpenConnection(String),
    Quit,
}

impl Tray {
    pub fn new(language: Language) -> Result<Self> {
        let menu = Menu::new();
        let open = MenuItem::new("Open DSH Connect", true, None);
        let workspace = MenuItem::new("Open workspace", true, None);
        let connections = Submenu::new("Remote connections", false);
        let separator = PredefinedMenuItem::separator();
        let quit = MenuItem::new("Quit DSH Connect", true, None);
        menu.append_items(&[&open, &workspace, &connections, &separator, &quit])?;
        let builder = TrayIconBuilder::new()
            .with_menu(Box::new(menu))
            .with_tooltip(APP_NAME)
            .with_icon(icon()?);
        #[cfg(target_os = "macos")]
        let builder = builder
            .with_icon_as_template(true)
            .with_menu_on_left_click(true);

        let tray = Self {
            _icon: builder.build()?,
            open,
            workspace,
            connections,
            connection_items: RefCell::new(Vec::new()),
            quit,
        };
        tray.set_language(language);
        Ok(tray)
    }

    pub fn set_language(&self, language: Language) {
        self.open
            .set_text(language.text("Open DSH Connect", "打开 DSH Connect"));
        self.workspace
            .set_text(language.text("Open workspace", "打开工作区"));
        self.connections
            .set_text(language.text("Remote connections", "远程连接"));
        self.quit
            .set_text(language.text("Quit DSH Connect", "退出 DSH Connect"));
    }

    pub fn set_connections(&self, connections: &[Connection]) -> Result<()> {
        let mut items = self.connection_items.borrow_mut();
        if items.len() == connections.len()
            && items.iter().zip(connections).all(|(item, connection)| {
                item.id == connection.id() && item.address == connection.address()
            })
        {
            return Ok(());
        }

        // Update the event mapping alongside the native menu so it stays
        // consistent even if a partial menu update fails.
        let result = (|| {
            while let Some(entry) = items.last() {
                self.connections.remove(&entry.item)?;
                items.pop();
            }
            for connection in connections {
                let address = connection.address().to_owned();
                let item = MenuItem::new(address.replace('&', "&&"), true, None);
                self.connections.append(&item)?;
                items.push(ConnectionItem {
                    id: connection.id().to_owned(),
                    address,
                    item,
                });
            }
            Ok(())
        })();
        self.connections.set_enabled(!items.is_empty());
        result
    }

    pub fn next(&self) -> Option<Action> {
        while let Ok(event) = MenuEvent::receiver().try_recv() {
            if &event.id == self.open.id() {
                return Some(Action::Open);
            }
            if &event.id == self.workspace.id() {
                return Some(Action::OpenWorkspace);
            }
            if &event.id == self.quit.id() {
                return Some(Action::Quit);
            }
            if let Some(entry) = self
                .connection_items
                .borrow()
                .iter()
                .find(|entry| &event.id == entry.item.id())
            {
                return Some(Action::OpenConnection(entry.id.clone()));
            }
        }
        None
    }
}

fn icon() -> Result<Icon> {
    // Two terminals strokes in a small, monochrome panel glyph.
    let mut rgba = Vec::with_capacity(24 * 24 * 4);
    for y in 0_i32..24 {
        for x in 0_i32..24 {
            let prompt = (6..=12).contains(&x) && (x - (12 - (y - 10).abs())).abs() <= 1;
            let cursor = (13..=19).contains(&x) && (15..=16).contains(&y);
            let ink = if cfg!(target_os = "macos") { 0 } else { 235 };
            rgba.extend([ink, ink, ink, if prompt || cursor { 255 } else { 0 }]);
        }
    }
    Ok(Icon::from_rgba(rgba, 24, 24)?)
}
