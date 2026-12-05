use std::{
    fs::{self, File},
    path::PathBuf,
};

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};

use crate::locale::{self, Language};

/// 桌面端主题色：与 Android 的 SmartisanAccent 前 5 个预制色一致。
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "kebab-case")]
pub enum Accent {
    #[default]
    Blue,
    Red,
    Brown,
    Purple,
    Green,
}

impl Accent {
    pub const ALL: [Self; 5] = [
        Self::Blue,
        Self::Red,
        Self::Brown,
        Self::Purple,
        Self::Green,
    ];

    pub fn label(self, language: Language) -> &'static str {
        match self {
            Self::Blue => language.text("Smartisan blue", "锤子蓝"),
            Self::Red => language.text("Smartisan red", "锤子红"),
            Self::Brown => language.text("Warm brown", "暖棕"),
            Self::Purple => language.text("Dusk purple", "暮紫"),
            Self::Green => language.text("Pine green", "松绿"),
        }
    }

    /// 强调色主色，0xRRGGBB。
    pub fn rgb(self) -> u32 {
        match self {
            Self::Blue => 0x5B87EB,
            Self::Red => 0xE25F55,
            Self::Brown => 0xAA8454,
            Self::Purple => 0x8574D2,
            Self::Green => 0x59A279,
        }
    }

    pub fn load() -> Self {
        path()
            .ok()
            .and_then(|path| File::open(path).ok())
            .and_then(|file| serde_json::from_reader(file).ok())
            .unwrap_or_default()
    }

    pub fn save(self) -> Result<()> {
        let path = path()?;
        let parent = path.parent().context("Resolve the settings directory")?;
        fs::create_dir_all(parent).context("Create the settings directory")?;
        let mut file = tempfile::NamedTempFile::new_in(parent)?;
        serde_json::to_writer(file.as_file_mut(), &self)?;
        file.as_file().sync_all()?;
        file.persist(path).context("Save the accent color")?;
        Ok(())
    }
}

fn path() -> Result<PathBuf> {
    Ok(locale::config_dir()?.join("accent.json"))
}