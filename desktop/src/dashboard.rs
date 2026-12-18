use gpui::{
    ClipboardItem, Context, Div, FontWeight, IntoElement, Render, SharedString, Stateful, Window,
    div, prelude::*, px, rgb,
};
use semver::Version;

use crate::{
    APP_NAME, CloseWindow, Home, Pairing, Work,
    locale::{Language, Preference},
    pairing, self_update,
    smartisan::{
        BUTTON_HEIGHT, BUTTON_RADIUS, CARD_RADIUS, Palette as Colors, ROW_HEIGHT,
        TEXT_BUTTON_HEIGHT,
    },
    updates,
};

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Section {
    Workspace,
    Connections,
    Updates,
    Settings,
}

impl Section {
    fn label(self, language: Language) -> &'static str {
        match self {
            Self::Workspace => language.text("Workspace", "工作区"),
            Self::Connections => language.text("Connections", "连接"),
            Self::Updates => language.text("Updates", "更新"),
            Self::Settings => language.text("Settings", "设置"),
        }
    }
}

#[derive(Clone, Copy)]
enum ButtonStyle {
    Primary,
    Secondary,
    Quiet,
    Segment,
    Selected,
}

fn button(
    colors: &Colors,
    id: impl Into<SharedString>,
    label: impl Into<SharedString>,
    style: ButtonStyle,
    enabled: bool,
) -> Stateful<Div> {
    let (background, border, text, height, horizontal) = match style {
        ButtonStyle::Primary => (
            colors.accent,
            colors.accent,
            rgb(0xffffff),
            BUTTON_HEIGHT,
            16.0,
        ),
        ButtonStyle::Selected => (
            colors.accent,
            colors.accent,
            rgb(0xffffff),
            BUTTON_HEIGHT,
            16.0,
        ),
        ButtonStyle::Quiet => (
            gpui::rgba(0),
            gpui::rgba(0),
            colors.muted,
            TEXT_BUTTON_HEIGHT,
            10.0,
        ),
        ButtonStyle::Segment => (
            gpui::rgba(0),
            gpui::rgba(0),
            colors.muted,
            BUTTON_HEIGHT,
            14.0,
        ),
        ButtonStyle::Secondary => (
            colors.surface,
            colors.border,
            colors.text,
            BUTTON_HEIGHT,
            16.0,
        ),
    };
    let hover = match style {
        ButtonStyle::Primary => colors.accent_hover,
        ButtonStyle::Selected => colors.accent_hover,
        _ => colors.hover,
    };
    let id: SharedString = id.into();
    let label: SharedString = label.into();
    let button = div()
        .id(id)
        .flex()
        .items_center()
        .justify_center()
        .h(px(height))
        .px(px(horizontal))
        .rounded(px(BUTTON_RADIUS))
        .border_1()
        .border_color(border)
        .bg(background)
        .font_weight(FontWeight::MEDIUM)
        .text_sm()
        .text_color(if enabled { text } else { colors.muted })
        .whitespace_nowrap()
        .child(label);
    if enabled {
        let focus = colors.accent;
        button
            .cursor_pointer()
            .tab_index(0)
            .hover(move |button| button.bg(hover))
            .focus(move |button| button.border_color(focus))
    } else {
        button.opacity(0.55)
    }
}

/// Smartisan 开关：48×28 轨道 + 22 圆钮。状态切换只用它，不再用一对按钮。
fn switch(colors: &Colors, id: &'static str, checked: bool, enabled: bool) -> Stateful<Div> {
    let track = if checked {
        colors.accent
    } else {
        colors.switch_off
    };
    let border = if checked {
        colors.accent
    } else {
        colors.border
    };
    let switch = div()
        .id(id)
        .flex()
        .items_center()
        .w(px(48.))
        .h(px(28.))
        .p(px(3.))
        .rounded_full()
        .border_1()
        .border_color(border)
        .bg(track)
        .when(checked, |switch| switch.justify_end())
        .when(!checked, |switch| switch.justify_start())
        .child(
            div()
                .size(px(22.))
                .rounded_full()
                .bg(colors.switch_knob)
                .border_1()
                .border_color(colors.border),
        );
    if enabled {
        switch
            .cursor_pointer()
            .tab_index(0)
            .focus(move |switch| switch.border_color(colors.accent))
    } else {
        switch.opacity(0.5)
    }
}

fn format_bytes(bytes: u64) -> String {
    if bytes >= 1024 * 1024 {
        format!("{:.1} MB", bytes as f64 / (1024.0 * 1024.0))
    } else if bytes >= 1024 {
        format!("{:.0} KB", bytes as f64 / 1024.0)
    } else {
        format!("{bytes} B")
    }
}

fn install_panel(
    colors: &Colors,
    cx: &Context<Home>,
    language: Language,
    install: &crate::self_update::InstallStatus,
    can_download: bool,
    release_url: Option<&str>,
) -> Div {
    use crate::self_update::InstallStatus;

    let mut card = panel(colors)
        .flex()
        .flex_col()
        .gap_2()
        .p_3()
        .bg(colors.surface);
    match install {
        InstallStatus::Idle => card,
        InstallStatus::Downloading {
            latest,
            downloaded,
            total,
        } => {
            let progress = match total {
                Some(total) => format!("{} / {}", format_bytes(*downloaded), format_bytes(*total)),
                None => format_bytes(*downloaded),
            };
            card.child(
                div()
                    .text_sm()
                    .text_color(colors.text)
                    .child(format!(
                        "{}{latest}…",
                        language.text("Downloading DSH Connect ", "正在下载 DSH Connect ")
                    )),
            )
            .child(
                div()
                    .text_xs()
                    .text_color(colors.muted)
                    .child(progress),
            )
            .child(
                button(
                    colors,
                    "cancel-app-download",
                    language.text("Cancel download", "取消下载"),
                    ButtonStyle::Secondary,
                    true,
                )
                .on_click(cx.listener(|_, _, _, cx| self_update::cancel_install(cx))),
            )
        }
        InstallStatus::Ready { latest, .. } => card
            .child(
                div()
                    .text_sm()
                    .text_color(colors.success)
                    .child(language.text(
                        "Download verified with SHA-256",
                        "安装包已下载并通过 SHA-256 校验",
                    )),
            )
            .child(div().text_sm().text_color(colors.text).child(format!(
                "{}{latest}？{}{}",
                language.text("Install DSH Connect ", "确认安装 DSH Connect "),
                language.text(
                    "The installer opens Finder; drag the app into Applications and eject the disk image. The app will quit after Finder opens, while the running DSH gateway stays available.",
                    "安装器会在 Finder 中打开，请将应用拖入 Applications 并推出磁盘映像。交接成功后本应用会退出，正在运行的 DSH 网关保持可用。",
                ),
                ""
            )))
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .gap_2()
                    .child(
                        button(
                            colors,
                            "confirm-app-install",
                            language.text("Install now", "立即安装"),
                            ButtonStyle::Primary,
                            true,
                        )
                        .on_click(cx.listener(|_, _, _, cx| self_update::confirm_install(cx))),
                    )
                    .child(
                        button(
                            colors,
                            "cancel-app-install",
                            language.text("Cancel", "取消"),
                            ButtonStyle::Secondary,
                            true,
                        )
                        .on_click(cx.listener(|_, _, _, cx| {
                            self_update::cancel_install(cx)
                        })),
                    ),
            ),
        InstallStatus::Installing { latest } => card
            .child(
                div()
                    .text_sm()
                    .text_color(colors.text)
                    .child(format!(
                        "{}{latest}…",
                        language.text(
                            "Loading installer for DSH Connect ",
                            "正在加载 DSH Connect 安装器："
                        )
                    )),
            )
            .child(
                div()
                    .text_xs()
                    .text_color(colors.muted)
                    .child(language.text(
                        "Verifying the disk image and opening Finder.",
                        "正在校验磁盘映像并打开 Finder。",
                    )),
            ),
        InstallStatus::HandedOff { latest } => card
            .child(
                div()
                    .text_sm()
                    .text_color(colors.success)
                    .child(format!(
                        "{}{latest}{}",
                        language.text("Finder is open for DSH Connect ", "已在 Finder 中打开 DSH Connect "),
                        language.text(
                            ". Drag it into Applications, then eject the disk image.",
                            "，请拖入 Applications 后推出磁盘映像。"
                        )
                    )),
            ),
        InstallStatus::Installed { version } => card
            .child(
                div()
                    .text_sm()
                    .text_color(colors.success)
                    .child(format!(
                        "{}{version}",
                        language.text(
                            "DSH Connect updated and started successfully: ",
                            "DSH Connect 已更新并成功启动："
                        )
                    )),
            )
            .child(
                div()
                    .text_xs()
                    .text_color(colors.muted)
                    .child(language.text(
                        "The previous-version backup is kept so you can restore it manually if the new version has a problem.",
                        "上一版本备份仍保留；如新版本异常，可在下方用 Finder 显示备份并手动恢复。",
                    )),
            ),
        InstallStatus::Cancelled { latest } => {
            card = card.child(
                div()
                    .text_sm()
                    .text_color(colors.muted)
                    .child(language.text("Download cancelled.", "已取消下载。")),
            );
            if can_download && latest.is_some() {
                card = card.child(
                    button(
                        colors,
                        "download-app-installer",
                        language.text("Download again", "重新下载"),
                        ButtonStyle::Secondary,
                        true,
                    )
                    .on_click(cx.listener(|_, _, _, cx| self_update::start_download(cx))),
                );
            } else if let Some(url) = release_url {
                let url = url.to_owned();
                card = card.child(
                    button(
                        colors,
                        "open-app-download",
                        language.text("Open release page", "打开发布页"),
                        ButtonStyle::Secondary,
                        true,
                    )
                    .on_click(cx.listener(move |home, _, _, cx| {
                        home.open_release(&url, cx);
                    })),
                );
            }
            card
        }
        InstallStatus::Failed {
            latest,
            kind,
            detail,
            release_url: failed_url,
            retry_candidate,
        } => {
            card = card
                .child(
                    div()
                        .text_sm()
                        .text_color(colors.error)
                        .child(self_update::install_failure_text(language, *kind)),
                )
                .child(
                    div()
                        .text_xs()
                        .text_color(colors.muted)
                        .child(detail.clone()),
                );
            let mut actions = div().flex().flex_wrap().gap_2();
            if retry_candidate.is_some() {
                actions = actions.child(
                    button(
                        colors,
                        "retry-app-install",
                        language.text("Retry installer", "重试安装"),
                        ButtonStyle::Primary,
                        true,
                    )
                    .on_click(cx.listener(|_, _, _, cx| self_update::retry_install(cx))),
                );
            } else if can_download && latest.is_some() {
                actions = actions.child(
                    button(
                        colors,
                        "retry-app-download",
                        language.text("Retry download", "重新下载"),
                        ButtonStyle::Primary,
                        true,
                    )
                    .on_click(cx.listener(|_, _, _, cx| self_update::start_download(cx))),
                );
            }
            if let Some(url) = failed_url.as_deref().or(release_url) {
                let url = url.to_owned();
                actions = actions.child(
                    button(
                        colors,
                        "open-app-download",
                        language.text("Open release page", "打开发布页"),
                        ButtonStyle::Secondary,
                        true,
                    )
                    .on_click(cx.listener(move |home, _, _, cx| {
                        home.open_release(&url, cx);
                    })),
                );
            }
            card.child(actions)
        }
    }
}

fn backup_panel(
    colors: &Colors,
    cx: &Context<Home>,
    language: Language,
    backup: &crate::self_install::BackupInfo,
) -> Div {
    let path = backup.path.to_string_lossy().into_owned();
    let version = backup
        .version
        .clone()
        .unwrap_or_else(|| language.text("previous version", "上一版本").to_owned());
    panel(colors)
        .flex()
        .flex_col()
        .gap_2()
        .p_3()
        .bg(colors.surface)
        .child(
            div()
                .text_xs()
                .text_color(colors.muted)
                .child(format!(
                    "{}{version}{}",
                    language.text("Previous-version backup: ", "上一版本备份："),
                    language.text(
                        " (drag it back into Applications to restore if needed).",
                        "（如新版本异常，可在 Finder 中拖回 Applications 恢复）。"
                    )
                )),
        )
        .child(div().text_xs().text_color(colors.muted).child(path))
        .child(
            button(
                colors,
                "reveal-app-backup",
                language.text(
                    "Show previous version in Finder",
                    "在 Finder 中显示旧版备份",
                ),
                ButtonStyle::Secondary,
                true,
            )
            .on_click(cx.listener(|home, _, _, cx| {
                if let Err(error) = crate::self_install::reveal_backup_in_finder() {
                    home.message = Some(format!(
                        "{} {}",
                        home.language.text(
                            "Couldn’t show the previous-version backup.",
                            "无法在 Finder 中显示上一版本备份。"
                        ),
                        error
                    ));
                }
                cx.notify();
            })),
        )
}

fn panel(colors: &Colors) -> Div {
    div()
        .rounded(px(CARD_RADIUS))
        .border_1()
        .border_color(colors.border)
        .bg(colors.surface)
}

fn heading(label: &'static str) -> Div {
    div().text_xl().font_weight(FontWeight::BOLD).child(label)
}

fn metric(label: &'static str, value: impl Into<SharedString>, colors: &Colors) -> Div {
    let value: SharedString = value.into();
    div()
        .flex()
        .flex_col()
        .gap_1()
        .min_w_0()
        .child(div().text_xs().text_color(colors.muted).child(label))
        .child(div().text_sm().font_weight(FontWeight::MEDIUM).child(value))
}

fn accent_row(
    colors: &Colors,
    accent: crate::appearance::Accent,
    selected: bool,
    language: Language,
    cx: &Context<Home>,
) -> Stateful<Div> {
    let swatch = accent.rgb();
    div()
        .id(accent.label(Language::English))
        .flex()
        .items_center()
        .justify_between()
        .h(px(ROW_HEIGHT))
        .mt_1()
        .border_t_1()
        .border_color(colors.divider)
        .cursor_pointer()
        .tab_index(0)
        .hover(move |row| row.bg(colors.hover))
        .on_click(cx.listener(move |home, _, _, cx| home.select_accent(accent, cx)))
        .child(
            div()
                .flex()
                .items_center()
                .gap_3()
                .child(div().size(px(20.)).rounded_full().bg(rgb(swatch)))
                .child(div().text_sm().child(accent.label(language))),
        )
        .when(selected, |row| {
            row.child(
                div()
                    .text_sm()
                    .font_weight(FontWeight::BOLD)
                    .text_color(colors.accent_text)
                    .child("✓"),
            )
        })
}

impl Render for Home {
    fn render(&mut self, window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let colors = Colors::for_window(window, self.accent);
        let page = match self.section {
            Section::Workspace => self.workspace_page(&colors, cx),
            Section::Connections => self.connections_page(&colors, cx),
            Section::Updates => self.updates_page(&colors, cx),
            Section::Settings => self.settings_page(&colors, cx),
        };
        let update_banner = self.update_ready_banner(&colors, cx);
        div()
            .size_full()
            .flex()
            .bg(colors.background)
            .text_color(colors.text)
            .track_focus(&self.focus)
            .tab_group()
            .on_action(|_: &CloseWindow, window, _| window.remove_window())
            .on_key_down(|event, window, cx| {
                let stroke = &event.keystroke;
                let keys = stroke.modifiers;
                if stroke.key == "tab"
                    && !keys.alt
                    && !keys.control
                    && !keys.platform
                    && !keys.function
                {
                    if keys.shift {
                        window.focus_prev();
                    } else {
                        window.focus_next();
                    }
                    cx.stop_propagation();
                }
            })
            .child(self.sidebar(&colors, cx))
            .child(
                div()
                    .id(match self.section {
                        Section::Workspace => "workspace-scroll",
                        Section::Connections => "connections-scroll",
                        Section::Updates => "updates-scroll",
                        Section::Settings => "settings-scroll",
                    })
                    .flex_1()
                    .h_full()
                    .min_w_0()
                    .overflow_y_scroll()
                    .px_6()
                    .py_5()
                    .when_some(update_banner, |body, banner| body.child(banner))
                    .child(page)
                    .when_some(
                        self.busy
                            .map(|(english, chinese)| {
                                self.language.text(english, chinese).to_owned()
                            })
                            .or_else(|| self.message.clone())
                            .filter(|_| self.section != Section::Connections),
                        |body, message| {
                            let color = if self.busy.is_some() {
                                colors.muted
                            } else {
                                colors.error
                            };
                            body.child(div().mt_3().text_sm().text_color(color).child(message))
                        },
                    ),
            )
    }
}

impl Home {
    /// 下载完成/校验通过后即使用户已切到其他页面，也在内容区顶部显示入口，
    /// 避免确认安装只在「设置 → 关于」里静默等待。
    fn update_ready_banner(&self, colors: &Colors, cx: &Context<Self>) -> Option<Div> {
        if self.section == Section::Settings {
            return None;
        }
        let update = cx.global::<self_update::AppUpdate>();
        let crate::self_update::InstallStatus::Ready { latest, .. } = update.install() else {
            return None;
        };
        let language = self.language;
        Some(
            panel(colors)
                .mb_4()
                .p_3()
                .bg(colors.surface)
                .child(
                    div()
                        .flex()
                        .items_center()
                        .justify_between()
                        .gap_3()
                        .child(
                            div()
                                .text_sm()
                                .text_color(colors.success)
                                .child(format!(
                                    "{latest}{}",
                                    language.text(
                                        " is downloaded and verified. Review the confirmation to install.",
                                        " 安装包已下载并通过校验，请前往设置确认安装。"
                                    )
                                )),
                        )
                        .child(
                            button(
                                colors,
                                "review-app-install",
                                language.text("Review and install", "查看并确认安装"),
                                ButtonStyle::Primary,
                                true,
                            )
                            .on_click(cx.listener(|home, _, _, cx| {
                                home.section = Section::Settings;
                                home.confirm = None;
                                #[cfg(target_os = "macos")]
                                home.refresh_login_startup(cx);
                                self_update::maybe_check(cx);
                                cx.notify();
                            })),
                        ),
                ),
        )
    }

    fn sidebar(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let selected_bg = colors.selected;
        let hover_bg = colors.hover;
        div()
            .flex()
            .flex_col()
            .flex_shrink_0()
            .w(px(176.))
            .h_full()
            .px_3()
            .pt(px(36.))
            .pb(px(16.))
            .gap_5()
            .border_r_1()
            .border_color(colors.border)
            .bg(colors.sidebar)
            .child(
                div()
                    .flex()
                    .items_center()
                    .gap_2()
                    .px_2()
                    .child(
                        div()
                            .size(px(24.))
                            .rounded(px(4.))
                            .flex()
                            .items_center()
                            .justify_center()
                            .bg(colors.accent)
                            .text_color(rgb(0xffffff))
                            .text_xs()
                            .font_weight(FontWeight::BOLD)
                            .child(">_"),
                    )
                    .child(
                        div()
                            .text_sm()
                            .font_weight(FontWeight::BOLD)
                            .child(APP_NAME),
                    ),
            )
            .child(
                div().flex().flex_col().gap_1().children(
                    [
                        Section::Workspace,
                        Section::Connections,
                        Section::Updates,
                        Section::Settings,
                    ]
                    .into_iter()
                    .map(|section| {
                        let active = self.section == section;
                        div()
                            .id(section.label(Language::English))
                            .flex()
                            .items_center()
                            .h(px(ROW_HEIGHT))
                            .px_3()
                            .rounded(px(6.))
                            .border_1()
                            .border_color(gpui::rgba(0))
                            .text_sm()
                            .font_weight(if active {
                                FontWeight::SEMIBOLD
                            } else {
                                FontWeight::MEDIUM
                            })
                            .text_color(if active { rgb(0xffffff) } else { colors.muted })
                            .when(active, |nav| nav.bg(selected_bg))
                            .cursor_pointer()
                            .tab_index(0)
                            .hover(move |nav| {
                                nav.bg(if active {
                                    colors.accent_hover
                                } else {
                                    hover_bg
                                })
                            })
                            .focus(move |nav| nav.border_color(colors.accent))
                            .on_click(cx.listener(move |home, _, _, cx| {
                                home.section = section;
                                home.confirm = None;
                                if section == Section::Settings {
                                    #[cfg(target_os = "macos")]
                                    home.refresh_login_startup(cx);
                                    self_update::maybe_check(cx);
                                }
                                cx.notify();
                            }))
                            .child(section.label(self.language))
                    }),
                ),
            )
    }

    fn connections_page(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let ready = !self.editing_dialog;
        div()
            .flex()
            .flex_col()
            .gap_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_2()
                    .child(heading(Section::Connections.label(language)))
                    .child(
                        button(
                            colors,
                            "add-connection",
                            language.text("Add connection", "添加连接"),
                            ButtonStyle::Primary,
                            ready,
                        )
                        .on_click(cx.listener(|home, _, window, cx| {
                            home.add_connection(window, cx);
                        })),
                    ),
            )
            .when(
                self.connections.is_empty() && self.connection_error.is_none(),
                |page| {
                    page.child(panel(colors).p_4().text_sm().text_color(colors.muted).child(
                    language.text(
                        "Paste a link from DSH Connect on another computer to add its workspace.",
                        "粘贴另一台电脑的 DSH Connect 链接，即可添加它的工作区。",
                    ),
                ))
                },
            )
            .children(self.connections.iter().map(|connection| {
                let id = connection.id().to_owned();
                let confirmed = self.confirm.as_deref() == Some(connection.id());
                let open = id.clone();
                panel(colors)
                    .flex()
                    .items_center()
                    .gap_2()
                    .min_h(px(56.))
                    .px_4()
                    .py_2()
                    .child(
                        div()
                            .flex_1()
                            .min_w_0()
                            .truncate()
                            .text_sm()
                            .font_weight(FontWeight::MEDIUM)
                            .child(connection.address().to_owned()),
                    )
                    .child(
                        button(
                            colors,
                            format!("connection-open-{id}"),
                            if confirmed {
                                language.text("Cancel", "取消")
                            } else {
                                language.text("Open workspace", "打开工作区")
                            },
                            ButtonStyle::Secondary,
                            ready,
                        )
                        .flex_shrink_0()
                        .on_click(cx.listener(move |home, _, _, cx| {
                            if home.editing_dialog {
                                return;
                            }
                            if confirmed {
                                home.confirm = None;
                                cx.notify();
                            } else {
                                home.open_connection(&open, cx);
                            }
                        })),
                    )
                    .child(
                        button(
                            colors,
                            format!("connection-remove-{id}"),
                            if confirmed {
                                language.text("Confirm removal", "确认移除")
                            } else {
                                language.text("Remove", "移除")
                            },
                            ButtonStyle::Quiet,
                            ready,
                        )
                        .flex_shrink_0()
                        .on_click(cx.listener(move |home, _, _, cx| {
                            if home.editing_dialog {
                                return;
                            }
                            if confirmed {
                                home.remove_connection(&id, cx);
                            } else {
                                home.confirm = Some(id.clone());
                                cx.notify();
                            }
                        })),
                    )
            }))
            .when_some(self.connection_error.clone(), |page, error| {
                page.child(div().text_sm().text_color(colors.error).child(error))
            })
    }

    fn settings_page(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let page = div()
            .flex()
            .flex_col()
            .gap_4()
            .child(heading(Section::Settings.label(language)))
            .child(
                panel(colors)
                    .flex()
                    .flex_col()
                    .gap_3()
                    .p_4()
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(language.text("App language", "界面语言")),
                    )
                    .child(
                        div().flex().flex_wrap().gap_2().children(
                            Preference::ALL
                                .into_iter()
                                .enumerate()
                                .map(|(index, preference)| {
                                    button(
                                        colors,
                                        format!("language-option-{index}"),
                                        preference.label(language),
                                        if preference == self.language_preference {
                                            ButtonStyle::Selected
                                        } else {
                                            ButtonStyle::Secondary
                                        },
                                        true,
                                    )
                                    .on_click(cx.listener(
                                        move |home, _, _, cx| {
                                            home.select_language(preference, cx);
                                        },
                                    ))
                                }),
                        ),
                    ),
            )
            .child(
                panel(colors)
                    .flex()
                    .flex_col()
                    .p_4()
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(language.text("Accent color", "主题色")),
                    )
                    .child(
                        div()
                            .text_sm()
                            .text_color(colors.muted)
                            .child(language.text(
                                "Tint buttons, selected rows and links.",
                                "用于按钮、选中行与链接的强调色。",
                            )),
                    )
                    .children(crate::appearance::Accent::ALL.into_iter().map(|accent| {
                        accent_row(colors, accent, self.accent == accent, language, cx)
                    })),
            );
        #[cfg(target_os = "macos")]
        let page = page.child(self.login_startup_settings(colors, cx));
        page.child(self.external_access_settings(colors, cx))
            .child(self.about_update_settings(colors, cx))
    }

    #[cfg(target_os = "macos")]
    fn login_startup_settings(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        use crate::login_startup::Status;

        let language = self.language;
        let status = self.login_startup_status;
        let changing = self.changing_login_startup;
        let available = status != Status::Unavailable;
        let pending = status == Status::RequiresApproval;
        let checked = status == Status::Enabled;
        let can_toggle = !changing && available && !self.editing_dialog && !pending;
        panel(colors)
            .flex()
            .flex_col()
            .gap_3()
            .p_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_3()
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(language.text("Launch at login", "登录时启动")),
                    )
                    .when(available, |row| {
                        row.child(
                            switch(colors, "launch-at-login", checked, can_toggle).on_click(
                                cx.listener(move |home, _, _, cx| {
                                    if can_toggle {
                                        home.set_login_startup(!checked, cx);
                                    }
                                }),
                            ),
                        )
                    }),
            )
            .child(
                div()
                    .text_sm()
                    .text_color(colors.muted)
                    .child(language.text(
                        "Open DSH Connect when you sign in to macOS.",
                        "登录 macOS 时自动打开 DSH Connect。",
                    )),
            )
            .when(pending && !changing, |panel| {
                panel.child(
                    div()
                        .flex()
                        .flex_wrap()
                        .items_center()
                        .gap_2()
                        .child(
                            div()
                                .text_sm()
                                .text_color(colors.muted)
                                .child(language.text(
                                    "Allow this login item in System Settings.",
                                    "请在系统设置中允许此登录项。",
                                )),
                        )
                        .child(
                            button(
                                colors,
                                "open-login-items",
                                language.text("Open System Settings", "打开系统设置"),
                                ButtonStyle::Secondary,
                                true,
                            )
                            .on_click(cx.listener(|home, _, _, cx| home.open_login_items(cx))),
                        ),
                )
            })
            .when(changing, |panel| {
                panel.child(
                    div()
                        .text_sm()
                        .text_color(colors.muted)
                        .child(language.text("Updating the login item…", "正在更改登录项…")),
                )
            })
            .when(!available, |panel| {
                panel.child(
                    div()
                        .text_sm()
                        .text_color(colors.muted)
                        .child(language.text(
                        "Launch at login is available in the installed app on macOS 13 or later.",
                        "登录时启动需要 macOS 13 或更新版本和已安装的应用。",
                    )),
                )
            })
    }

    fn external_access_settings(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let ready = self.busy.is_none() && !self.editing_dialog;
        let pending = self.saved_listener.is_some_and(|saved| {
            self.service
                .as_ref()
                .is_some_and(|service| service.listen != saved)
        });
        panel(colors)
            .flex()
            .flex_col()
            .gap_3()
            .p_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_3()
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(language.text("External access", "对外开放")),
                    )
                    .when_some(self.saved_listener, |row, listener| {
                        let expose = listener.ip() == std::net::Ipv4Addr::UNSPECIFIED;
                        row.child(
                            switch(colors, "expose-lan", expose, ready).on_click(
                                cx.listener(move |home, _, _, cx| {
                                    if ready {
                                        home.run(Work::SetExposure(!expose), cx);
                                    }
                                }),
                            ),
                        )
                    }),
            )
            .child(div().text_sm().text_color(colors.muted).child(language.text(
                "Listen on all IPv4 interfaces (0.0.0.0). HTTP gateways list LAN addresses automatically.",
                "开启后监听所有 IPv4 网卡（0.0.0.0）。HTTP 网关会自动列出局域网地址。",
            )))
            .when_some(self.saved_listener, |panel, listener| {
                panel.child(metric(
                    language.text("Saved listener", "已保存的监听地址"),
                    listener.to_string(),
                    colors,
                ))
            })
            .when(self.saved_listener.is_none() && ready, |panel| {
                panel.child(div().text_sm().text_color(colors.muted).child(language.text(
                    "Listener settings are unavailable.",
                    "无法读取监听设置。",
                )))
            })
            .when(pending, |panel| {
                panel.child(div().flex().flex_wrap().items_center().gap_2()
                    .child(button(
                        colors,
                        "restart-for-exposure",
                        language.text("Restart DSH to apply", "重启 DSH 以应用"),
                        ButtonStyle::Secondary,
                        ready,
                    ).on_click(cx.listener(|home, _, _, cx| home.run(Work::RestartGateway, cx)))))
            })
    }

    fn about_update_settings(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        use crate::self_install::InstallerPlan;
        use crate::self_update::{InstallStatus, Status};

        let language = self.language;
        let update = cx.global::<self_update::AppUpdate>();
        let status = update.status().clone();
        let install = update.install().clone();
        let checking = update.checking();
        let checked = if matches!(status, Status::UpToDate | Status::Available { .. }) {
            update.checked_text(language)
        } else {
            None
        };
        let (can_download, plan_candidate) = match &status {
            Status::Available {
                plan: InstallerPlan::Candidate(_),
                ..
            } => (true, Some(true)),
            Status::Available {
                plan: InstallerPlan::Manual(_),
                ..
            } => (false, Some(false)),
            _ => (false, None),
        };
        let release_url = match &status {
            Status::Available { release_url, .. } => Some(release_url.clone()),
            _ => None,
        };

        let mut panel = panel(colors)
            .flex()
            .flex_col()
            .gap_3()
            .p_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_3()
                    .child(
                        div()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child(language.text("About DSH Connect", "关于 DSH Connect")),
                    )
                    .child(
                        button(
                            colors,
                            "check-app-updates",
                            if checking {
                                language.text("Checking…", "正在检查…")
                            } else {
                                language.text("Check for updates", "检查更新")
                            },
                            ButtonStyle::Secondary,
                            !checking && !install.busy(),
                        )
                        .on_click(cx.listener(|_, _, _, cx| self_update::check(cx))),
                    ),
            )
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .items_end()
                    .gap_6()
                    .child(metric(
                        language.text("Current version", "当前版本"),
                        self_update::CURRENT_VERSION,
                        colors,
                    ))
                    .when_some(checked, |row, checked| {
                        row.child(div().text_xs().text_color(colors.muted).child(checked))
                    }),
            );

        // 下载、校验与安装交接状态独立于版本检查显示。
        if !matches!(install, InstallStatus::Idle) {
            panel = panel.child(install_panel(
                colors,
                cx,
                language,
                &install,
                can_download,
                release_url.as_deref(),
            ));
        }
        if let Some(backup) = update.backup() {
            panel = panel.child(backup_panel(colors, cx, language, backup));
        }

        panel = match status {
            Status::Idle => panel.child(div().text_sm().text_color(colors.muted).child(
                language.text(
                    "Check for updates to see if a new version is available.",
                    "检查更新以确认是否有新版本。",
                ),
            )),
            Status::Checking => panel.child(
                div()
                    .text_sm()
                    .text_color(colors.muted)
                    .child(language.text("Checking for updates…", "正在检查更新…")),
            ),
            Status::UpToDate => panel.child(div().text_sm().text_color(colors.success).child(
                language.text("DSH Connect is up to date.", "DSH Connect 已是最新版本。"),
            )),
            Status::Available {
                latest,
                release_url,
                plan,
            } => {
                let row = div()
                    .flex()
                    .flex_col()
                    .gap_2()
                    .child(
                        div()
                            .text_sm()
                            .text_color(colors.accent_text)
                            .child(format!(
                                "{}{latest}",
                                language.text("New version available: ", "发现新版本："),
                            )),
                    );
                let row = if matches!(
                    install,
                    InstallStatus::Idle | InstallStatus::Installed { .. }
                ) {
                    match plan.clone() {
                        InstallerPlan::Candidate(_) => {
                            let _ = plan_candidate;
                            row.child(
                                button(
                                    colors,
                                    "download-app-installer",
                                    language.text("Download and install", "下载并安装"),
                                    ButtonStyle::Primary,
                                    true,
                                )
                                .on_click(cx.listener(|_, _, _, cx| self_update::start_download(cx))),
                            )
                        }
                        InstallerPlan::Manual(reason) => {
                            let _ = can_download;
                            let url = release_url.clone();
                            row.child(
                                div()
                                    .text_xs()
                                    .text_color(colors.muted)
                                    .child(self_update::manual_reason_text(language, reason)),
                            )
                            .child(
                                button(
                                    colors,
                                    "open-app-download",
                                    language.text("Open release page", "打开发布页"),
                                    ButtonStyle::Secondary,
                                    true,
                                )
                                .on_click(cx.listener(move |home, _, _, cx| {
                                    home.open_release(&url, cx);
                                })),
                            )
                        }
                    }
                } else {
                    row
                };
                panel.child(row)
            }
            Status::Failed { detail } => panel.child(
                div()
                    .flex()
                    .flex_col()
                    .gap_1()
                    .child(
                        div()
                            .text_sm()
                            .text_color(colors.error)
                            .child(language.text(
                                "Could not check GitHub Releases. Try again later.",
                                "无法检查 GitHub 发布版本，请稍后重试。",
                            )),
                    )
                    .child(
                        div()
                            .text_xs()
                            .text_color(colors.muted)
                            .child(detail),
                    ),
            ),
        };
        panel.child(
            div()
                .text_xs()
                .text_color(colors.muted)
                .child(language.text(
                    "Updates are only downloaded after you click. On macOS the app backs up the current version, verifies the DMG, opens Finder for the manual drag to Applications, and checks the actual version on next launch; Linux uses the release page.",
                    "只有点击后才会下载安装包。macOS 会先备份当前版本、校验 DMG、打开 Finder 由你拖入 Applications，并在下次启动按实际版本核对；Linux 继续使用发布页手工安装。",
                )),
        )
    }

    fn open_release(&mut self, url: &str, cx: &mut Context<Self>) {
        match self_update::open_release_page(url) {
            Ok(()) => self.message = None,
            Err(error) => {
                self.message = Some(format!(
                    "{} {error}",
                    self.language
                        .text("Couldn’t open the download page.", "无法打开下载页面。"),
                ))
            }
        }
        cx.notify();
    }

    fn workspace_page(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let running = self.service.is_some();
        let ready = self.busy.is_none() && !self.editing_dialog;
        let pairing_open = !matches!(self.pairing, Pairing::Hidden);
        let version = self
            .service
            .as_ref()
            .map(|service| service.dsh_version.as_str())
            .or(self.installed.as_deref())
            .unwrap_or("—");
        let manual = self.external_address.as_deref();
        let external_addresses: Vec<_> = manual
            .into_iter()
            .chain(
                self.network_addresses()
                    .into_iter()
                    .filter(|address| Some(*address) != manual),
            )
            .collect();

        let status_color = if running {
            colors.success
        } else {
            colors.muted
        };
        let service_card = panel(colors)
            .flex()
            .flex_col()
            .gap_4()
            .p_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_2()
                    .child(
                        div()
                            .text_lg()
                            .font_weight(FontWeight::SEMIBOLD)
                            .child("DeepSeek Harness"),
                    )
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .gap_2()
                            .text_sm()
                            .text_color(status_color)
                            .child(div().size(px(7.)).rounded_full().bg(status_color))
                            .child(if running {
                                language.text("Running", "运行中")
                            } else {
                                language.text("Stopped", "已停止")
                            }),
                    ),
            )
            .child(
                div()
                    .flex()
                    .flex_wrap()
                    .gap_2()
                    .justify_between()
                    .py_3()
                    .border_t_1()
                    .border_b_1()
                    .border_color(colors.border)
                    .when_some(self.service.as_ref(), |row, service| {
                        row.child(metric(
                            language.text("Gateway listener", "网关监听地址"),
                            service.listen.to_string(),
                            colors,
                        ))
                        .child(metric(
                            language.text("DSH Web upstream", "DSH Web 上游地址"),
                            service
                                .upstream
                                .map_or_else(|| "—".into(), |upstream| upstream.to_string()),
                            colors,
                        ))
                    })
                    .child(metric(
                        language.text("DSH version", "DSH 版本"),
                        version.to_owned(),
                        colors,
                    )),
            )
            .child(
                div()
                    .flex()
                    .flex_col()
                    .gap_2()
                    .child(
                        div()
                            .flex()
                            .items_center()
                            .justify_between()
                            .gap_2()
                            .child(
                                div()
                                    .text_xs()
                                    .text_color(colors.muted)
                                    .child(language.text("External address", "外部访问地址")),
                            )
                            .child(
                                button(
                                    colors,
                                    "edit-address",
                                    language.text("Edit", "编辑"),
                                    ButtonStyle::Secondary,
                                    ready,
                                )
                                .on_click(cx.listener(
                                    |home, _, window, cx| {
                                        home.edit_address(window, cx);
                                    },
                                )),
                            ),
                    )
                    .when(external_addresses.is_empty(), |column| {
                        column.child(
                            div()
                                .text_sm()
                                .text_color(colors.muted)
                                .child(language.text("Not configured", "未配置")),
                        )
                    })
                    .children(external_addresses.into_iter().map(|address| {
                        let address: SharedString = address.to_owned().into();
                        div()
                            .flex()
                            .items_center()
                            .gap_2()
                            .child(
                                div()
                                    .flex_1()
                                    .min_w_0()
                                    .truncate()
                                    .text_sm()
                                    .font_weight(FontWeight::MEDIUM)
                                    .child(address.clone()),
                            )
                            .child(
                                button(
                                    colors,
                                    format!("copy-external-address-{address}"),
                                    language.text("Copy", "复制"),
                                    ButtonStyle::Quiet,
                                    true,
                                )
                                .flex_shrink_0()
                                .on_click(move |_, _, cx| {
                                    cx.write_to_clipboard(ClipboardItem::new_string(
                                        address.to_string(),
                                    ));
                                }),
                            )
                    })),
            )
            .child(
                div()
                    .flex()
                    .items_center()
                    .flex_wrap()
                    .gap_2()
                    .when(running, |actions| {
                        actions
                            .child(
                                button(
                                    colors,
                                    "workspace-open",
                                    language.text("Open workspace", "打开工作区"),
                                    ButtonStyle::Primary,
                                    ready,
                                )
                                .on_click(cx.listener(
                                    |home, _, _, cx| {
                                        if home.service.is_some() {
                                            home.run(Work::Open, cx);
                                        }
                                    },
                                )),
                            )
                            .child(
                                button(
                                    colors,
                                    "phone-pair",
                                    match self.pairing {
                                        Pairing::Showing(_) => {
                                            language.text("Hide QR code", "隐藏二维码")
                                        }
                                        Pairing::ChooseAddress => {
                                            language.text("Close pairing", "关闭配对")
                                        }
                                        Pairing::Hidden => language.text("Add device", "添加设备"),
                                    },
                                    ButtonStyle::Secondary,
                                    ready,
                                )
                                .on_click(cx.listener(|home, _, _, cx| home.toggle_pairing(cx))),
                            )
                            .child(
                                button(
                                    colors,
                                    "workspace-copy",
                                    language.text("Copy workspace link", "复制工作区链接"),
                                    ButtonStyle::Quiet,
                                    ready,
                                )
                                .on_click(cx.listener(
                                    |home, _, _, cx| {
                                        if home.service.is_some() {
                                            home.run(Work::Copy, cx);
                                        }
                                    },
                                )),
                            )
                    })
                    .child(
                        button(
                            colors,
                            "service-toggle",
                            if running {
                                language.text("Stop DSH", "停止 DSH")
                            } else {
                                language.text("Start DSH", "启动 DSH")
                            },
                            if running {
                                ButtonStyle::Secondary
                            } else {
                                ButtonStyle::Primary
                            },
                            ready,
                        )
                        .on_click(cx.listener(|home, _, _, cx| {
                            let work = if home.service.is_some() {
                                Work::Stop
                            } else {
                                Work::Start
                            };
                            home.run(work, cx);
                        })),
                    ),
            );

        div()
            .flex()
            .flex_col()
            .gap_4()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_3()
                    .child(heading(Section::Workspace.label(language)))
                    .child(
                        button(
                            colors,
                            "service-refresh",
                            language.text("Refresh", "刷新"),
                            ButtonStyle::Secondary,
                            ready,
                        )
                        .on_click(cx.listener(|home, _, _, cx| home.run(Work::Refresh, cx))),
                    ),
            )
            .child(service_card)
            .when(pairing_open, |page| {
                page.child(self.pairing_panel(colors, cx))
            })
    }

    fn pairing_panel(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let addresses = self.network_addresses();
        let ready = self.busy.is_none() && !self.editing_dialog;
        let view = panel(colors).flex().flex_col().gap_3().p_4().child(
            div()
                .font_weight(FontWeight::SEMIBOLD)
                .child(language.text("Device pairing", "设备配对")),
        );
        if !self.supports_phone_pairing() {
            let note = if self.saved_listener.is_some_and(pairing::supports_listener) {
                language.text(
                    "Restart DSH to apply external access before pairing a device.",
                    "重启 DSH 使对外开放生效后，即可添加设备。",
                )
            } else {
                language.text(
                    "Enable external access in Settings and restart DSH to pair a device.",
                    "在设置中开启「对外开放」并重启 DSH，即可添加设备。",
                )
            };
            return view.child(div().text_sm().text_color(colors.muted).child(note));
        }
        match &self.pairing {
            Pairing::Showing(code) => {
                view.child(
                    div()
                        .flex()
                        .flex_wrap()
                        .items_center()
                        .gap_4()
                        .child(pairing::qr_image(code.matrix.clone()))
                        .child(
                            div()
                                .flex_1()
                                .min_w(px(170.))
                                .flex()
                                .flex_col()
                                .gap_2()
                                .text_sm()
                                .child(language.text(
                                    "Scan the code on a phone, or copy the pairing link to add this workspace on another computer.",
                                    "用手机扫码，或复制配对链接到另一台电脑添加此工作区。",
                                ))
                                .child(
                                    div()
                                        .text_color(colors.muted)
                                        .child(code.address.trim_end_matches('/').to_owned()),
                                )
                                .when(code.address.starts_with("http://"), |column| {
                                    column.child(div().text_color(colors.muted).child(language.text(
                                        "Use an address the other device can reach. Use HTTPS over the public internet.",
                                        "请选择另一台设备可以访问的地址。经公网连接时请使用 HTTPS。",
                                    )))
                                })
                                .child(
                                    div().flex().flex_wrap().gap_2().mt_1().child(
                                        button(
                                            colors,
                                            "copy-pairing-link",
                                            language.text("Copy pairing link", "复制配对链接"),
                                            ButtonStyle::Secondary,
                                            ready,
                                        )
                                        .on_click(cx.listener(|home, _, _, cx| {
                                            if home.busy.is_none()
                                                && !home.editing_dialog
                                                && let Pairing::Showing(code) = &home.pairing
                                            {
                                                cx.write_to_clipboard(ClipboardItem::new_string(code.link.clone()));
                                            }
                                        })),
                                    ).when(addresses.len() > 1, |actions| {
                                        actions.child(
                                            button(
                                                colors,
                                                "change-pairing-address",
                                                language
                                                    .text("Choose another address", "选择其他地址"),
                                                ButtonStyle::Secondary,
                                                ready,
                                            )
                                            .on_click(
                                                cx.listener(|home, _, _, cx| {
                                                    if home.busy.is_none() && !home.editing_dialog
                                                    {
                                                        home.pairing = Pairing::ChooseAddress;
                                                        cx.notify();
                                                    }
                                                }),
                                            ),
                                        )
                                    }),
                                ),
                        ),
                )
            }
            Pairing::ChooseAddress => {
                if addresses.is_empty() {
                    view.child(
                        div()
                            .text_sm()
                            .text_color(colors.muted)
                            .child(language.text(
                                "The gateway has not reported a pairing address yet.",
                                "网关还没有报告可用于配对的地址。",
                            )),
                    )
                } else {
                    view.child(
                        div()
                            .text_sm()
                            .text_color(colors.muted)
                            .child(language.text(
                                "Choose an address the other device can reach. Use the LAN address when both devices are on the same network.",
                                "请选择另一台设备可以访问的地址。两台设备在同一局域网时，可选局域网地址。",
                            )),
                    )
                    .child(div().flex().flex_wrap().gap_2().children(
                        addresses.into_iter().enumerate().map(|(index, address)| {
                            let address = address.to_owned();
                            button(
                                colors,
                                format!("phone-address-{index}"),
                                address.clone(),
                                ButtonStyle::Secondary,
                                ready,
                            )
                            .on_click(cx.listener(
                                move |home, _, _, cx| {
                                    home.run(Work::PairPhone(address.clone()), cx);
                                },
                            ))
                        }),
                    ))
                }
            }
            Pairing::Hidden => view,
        }
    }

    fn updates_page(&self, colors: &Colors, cx: &Context<Self>) -> Div {
        let language = self.language;
        let installed = self.installed.as_deref().unwrap_or("—");
        let installed_version = self
            .installed
            .as_deref()
            .and_then(|version| Version::parse(version).ok());
        let channel = self
            .channel
            .or_else(|| installed_version.as_ref().map(updates::Channel::of))
            .unwrap_or(updates::Channel::Stable);
        let feed = cx.global::<updates::Feed>();
        let versions = feed.versions(channel);
        let latest_version = versions.first().copied().cloned();
        let latest = latest_version
            .as_ref()
            .map(ToString::to_string)
            .unwrap_or_else(|| "—".into());
        let can_check = !feed.checking;
        let up_to_date = matches!(
            (&installed_version, &latest_version),
            (Some(installed), Some(latest)) if latest <= installed
        );
        let can_update = self.busy.is_none() && latest_version.is_some() && !up_to_date;
        let pages = versions.len().div_ceil(updates::PAGE_SIZE).max(1);
        let page = self.version_page.min(pages - 1);
        let can_install = self.busy.is_none() && self.service.is_none();

        let mut history = panel(colors).flex().flex_col().child(
            div()
                .flex()
                .items_center()
                .justify_between()
                .px_4()
                .py_3()
                .child(
                    div()
                        .font_weight(FontWeight::SEMIBOLD)
                        .child(language.text("Release history", "历史版本")),
                )
                .when(self.service.is_some(), |header| {
                    header.child(div().text_xs().text_color(colors.muted).child(
                        language.text(
                            "Updates restart DSH automatically; per-version installs need DSH stopped",
                            "更新会自动重启 DSH；单独安装版本需先停止 DSH",
                        ),
                    ))
                }),
        );
        if versions.is_empty() {
            history = history.child(
                div()
                    .px_4()
                    .pb_4()
                    .text_sm()
                    .text_color(colors.muted)
                    .child(language.text("No releases to show.", "暂无版本。")),
            );
        } else {
            history = history.children(
                versions
                    .iter()
                    .skip(page * updates::PAGE_SIZE)
                    .take(updates::PAGE_SIZE)
                    .map(|version| {
                        let version = version.to_string();
                        let current = installed == version;
                        let confirm = self.confirm.as_deref() == Some(version.as_str());
                        let row = div()
                            .flex()
                            .items_center()
                            .justify_between()
                            .gap_3()
                            .min_h(px(ROW_HEIGHT))
                            .px_4()
                            .py_1()
                            .border_t_1()
                            .border_color(colors.divider)
                            .child(
                                div()
                                    .font_weight(FontWeight::MEDIUM)
                                    .text_sm()
                                    .child(version.clone()),
                            );
                        if current {
                            row.child(
                                div()
                                    .text_xs()
                                    .text_color(colors.success)
                                    .child(language.text("Installed", "已安装")),
                            )
                        } else {
                            row.child(
                                button(
                                    colors,
                                    format!("install-{version}"),
                                    if confirm {
                                        language.text("Confirm install", "确认安装")
                                    } else {
                                        language.text("Install", "安装")
                                    },
                                    if confirm {
                                        ButtonStyle::Primary
                                    } else {
                                        ButtonStyle::Quiet
                                    },
                                    can_install,
                                )
                                .on_click(cx.listener(
                                    move |home, _, _, cx| {
                                        if home.busy.is_some() || home.service.is_some() {
                                            return;
                                        }
                                        if home.confirm.as_deref() == Some(version.as_str()) {
                                            home.run(Work::Install(version.clone()), cx);
                                        } else {
                                            home.confirm = Some(version.clone());
                                            cx.notify();
                                        }
                                    },
                                )),
                            )
                        }
                    }),
            );
        }

        div()
            .flex()
            .flex_col()
            .gap_3()
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .gap_3()
                    .child(
                        div()
                            .flex()
                            .flex_col()
                            .gap_1()
                            .child(heading(language.text("DSH updates", "DSH 更新")))
                            .child(
                                div()
                                    .text_sm()
                                    .text_color(if feed.failed {
                                        colors.error
                                    } else {
                                        colors.muted
                                    })
                                    .child(feed.status(language)),
                            ),
                    )
                    .child(
                        button(
                            colors,
                            "check-updates",
                            language.text("Check now", "立即检查"),
                            ButtonStyle::Secondary,
                            can_check,
                        )
                        .on_click(cx.listener(|_, _, _, cx| updates::check(cx))),
                    ),
            )
            .child(
                panel(colors)
                    .p_1()
                    .flex()
                    .flex_wrap()
                    .gap_1()
                    .bg(colors.segment_bg)
                    .children(updates::Channel::ALL.into_iter().map(|option| {
                        button(
                            colors,
                            option.label(Language::English),
                            option.label(language),
                            if option == channel {
                                ButtonStyle::Selected
                            } else {
                                ButtonStyle::Segment
                            },
                            true,
                        )
                        .on_click(cx.listener(move |home, _, _, cx| {
                            home.channel = Some(option);
                            home.version_page = 0;
                            home.confirm = None;
                            cx.notify();
                        }))
                    })),
            )
            .child(
                panel(colors)
                    .flex()
                    .child(div().flex_1().px_4().py_3().child(metric(
                        language.text("Installed version", "已安装版本"),
                        installed.to_owned(),
                        colors,
                    )))
                    .child(
                        div()
                            .flex_1()
                            .px_4()
                            .py_3()
                            .border_l_1()
                            .border_color(colors.border)
                            .child(metric(
                                language.text("Latest in this channel", "当前渠道最新版本"),
                                latest,
                                colors,
                            )),
                    )
                    .when(latest_version.is_some() && !up_to_date, |row| {
                        let target = latest_version.clone();
                        row.child(
                            div().px_4().flex().items_center().child(
                                button(
                                    colors,
                                    "update-dsh",
                                    language.text("Update", "更新"),
                                    ButtonStyle::Primary,
                                    can_update,
                                )
                                .on_click(cx.listener(
                                    move |home, _, _, cx| {
                                        let Some(target) = target.clone() else { return };
                                        if home.busy.is_none() {
                                            home.run(Work::Update(target.to_string()), cx);
                                        }
                                    },
                                )),
                            ),
                        )
                    }),
            )
            .child(history)
            .when(pages > 1, |view| {
                view.child(
                    div()
                        .flex()
                        .justify_end()
                        .items_center()
                        .gap_2()
                        .child(
                            div()
                                .text_sm()
                                .text_color(colors.muted)
                                .child(format!("{} / {pages}", page + 1)),
                        )
                        .child(
                            button(
                                colors,
                                "release-prev",
                                language.text("Previous", "上一页"),
                                ButtonStyle::Secondary,
                                page > 0,
                            )
                            .on_click(cx.listener(
                                move |home, _, _, cx| {
                                    if page > 0 {
                                        home.version_page = page - 1;
                                        home.confirm = None;
                                        cx.notify();
                                    }
                                },
                            )),
                        )
                        .child(
                            button(
                                colors,
                                "release-next",
                                language.text("Next", "下一页"),
                                ButtonStyle::Secondary,
                                page + 1 < pages,
                            )
                            .on_click(cx.listener(
                                move |home, _, _, cx| {
                                    if page + 1 < pages {
                                        home.version_page = page + 1;
                                        home.confirm = None;
                                        cx.notify();
                                    }
                                },
                            )),
                        ),
                )
            })
    }
}
