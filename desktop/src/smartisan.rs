//! Smartisan 桌面端视觉 token。
//!
//! 颜色与移动端保持一致（浅色/深色两套），尺寸按桌面指针密度收一档：
//! 行 44、按钮 36、卡片 10 圆角。颜色只在本模块定义，dashboard 不再写死色值。

use gpui::{Rgba, Window, WindowAppearance, rgb};

use crate::appearance::Accent;

#[derive(Clone, Copy)]
pub struct Palette {
    pub background: Rgba,
    pub sidebar: Rgba,
    pub surface: Rgba,
    pub border: Rgba,
    pub divider: Rgba,
    pub text: Rgba,
    pub muted: Rgba,
    pub accent: Rgba,
    pub accent_hover: Rgba,
    pub accent_text: Rgba,
    pub selected: Rgba,
    pub hover: Rgba,
    pub segment_bg: Rgba,
    pub switch_off: Rgba,
    pub switch_knob: Rgba,
    pub success: Rgba,
    pub error: Rgba,
}

/// 桌面密度：行高 44、按钮 36、文字按钮 30、卡片圆角 10。
pub const ROW_HEIGHT: f32 = 44.0;
pub const BUTTON_HEIGHT: f32 = 36.0;
pub const TEXT_BUTTON_HEIGHT: f32 = 30.0;
pub const CARD_RADIUS: f32 = 10.0;
pub const BUTTON_RADIUS: f32 = 8.0;

fn mix(a: Rgba, b: Rgba, t: f32) -> Rgba {
    Rgba {
        r: a.r + (b.r - a.r) * t,
        g: a.g + (b.g - a.g) * t,
        b: a.b + (b.b - a.b) * t,
        a: 1.0,
    }
}

impl Palette {
    pub fn for_window(window: &Window, accent: Accent) -> Self {
        let dark = matches!(
            window.appearance(),
            WindowAppearance::Dark | WindowAppearance::VibrantDark
        );
        if dark {
            Self::dark_with(accent)
        } else {
            Self::light_with(accent)
        }
    }

    pub fn light() -> Self {
        Self::light_with(Accent::Blue)
    }

    pub fn dark() -> Self {
        Self::dark_with(Accent::Blue)
    }

    pub fn light_with(accent: Accent) -> Self {
        let accent = rgb(accent.rgb());
        Self {
            background: rgb(0xF5F5F5),
            sidebar: rgb(0xF0F0F0),
            surface: rgb(0xFFFFFF),
            border: rgb(0xE2E2E2),
            divider: rgb(0xF2F2F2),
            text: rgb(0x333333),
            muted: rgb(0x7F7F7F),
            accent,
            accent_hover: mix(accent, rgb(0x000000), 0.08),
            accent_text: mix(accent, rgb(0x000000), 0.16),
            selected: accent,
            hover: rgb(0xEFEFEF),
            segment_bg: rgb(0xF7F7F7),
            switch_off: rgb(0xD9D9D9),
            switch_knob: rgb(0xFFFFFF),
            success: rgb(0x20825A),
            error: rgb(0xD44D44),
        }
    }

    pub fn dark_with(accent: Accent) -> Self {
        let accent = rgb(accent.rgb());
        Self {
            background: rgb(0x141414),
            sidebar: rgb(0x101010),
            surface: rgb(0x1E1E1E),
            border: rgb(0x343434),
            divider: rgb(0x2C2C2C),
            text: rgb(0xE6E6E6),
            muted: rgb(0x9D9D9D),
            accent,
            accent_hover: mix(accent, rgb(0xFFFFFF), 0.08),
            accent_text: mix(accent, rgb(0xFFFFFF), 0.25),
            selected: accent,
            hover: rgb(0x262626),
            segment_bg: rgb(0x232323),
            switch_off: rgb(0x3A3A3A),
            switch_knob: rgb(0xE6E6E6),
            success: rgb(0x65C898),
            error: rgb(0xE06A60),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn channel(value: f32) -> f32 {
        if value <= 0.03928 {
            value / 12.92
        } else {
            ((value + 0.055) / 1.055).powf(2.4)
        }
    }

    fn luminance(color: Rgba) -> f32 {
        0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b)
    }

    fn contrast(a: Rgba, b: Rgba) -> f32 {
        let (hi, lo) = if luminance(a) >= luminance(b) {
            (luminance(a), luminance(b))
        } else {
            (luminance(b), luminance(a))
        };
        (hi + 0.05) / (lo + 0.05)
    }

    #[test]
    fn text_remains_readable_on_both_surfaces() {
        for palette in [Palette::light(), Palette::dark()] {
            assert!(contrast(palette.text, palette.surface) >= 7.0);
            // 规范里的次级灰 #7F7F7F 在白底上约 4.0，保留原值，按 3.8 兜底。
            assert!(contrast(palette.muted, palette.surface) >= 3.8);
            assert!(contrast(palette.text, palette.background) >= 7.0);
        }
    }

    #[test]
    fn primary_button_text_has_enough_contrast() {
        for palette in [Palette::light(), Palette::dark()] {
            assert!(contrast(rgb(0xffffff), palette.accent) >= 3.0);
        }
    }

    #[test]
    fn page_backgrounds_match_the_expected_mode() {
        assert!(luminance(Palette::light().background) > 0.8);
        assert!(luminance(Palette::dark().background) < 0.02);
    }
}
