use std::{
    fs::{self, File},
    path::PathBuf,
};

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "kebab-case")]
pub enum Preference {
    #[default]
    System,
    #[serde(rename = "en")]
    English,
    #[serde(rename = "zh-Hans")]
    Chinese,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Language {
    English,
    Chinese,
}

impl Preference {
    pub const ALL: [Self; 3] = [Self::System, Self::Chinese, Self::English];

    pub fn label(self, language: Language) -> &'static str {
        match self {
            Self::System => language.text("Follow system", "跟随系统"),
            Self::English => "English",
            Self::Chinese => "简体中文",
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
        file.persist(path).context("Save the language preference")?;
        Ok(())
    }

    pub fn language(self) -> Language {
        match self {
            Self::System => system_language(),
            Self::English => Language::English,
            Self::Chinese => Language::Chinese,
        }
    }
}

impl Language {
    pub fn current() -> Self {
        Preference::load().language()
    }

    pub fn text<'a>(self, english: &'a str, chinese: &'a str) -> &'a str {
        match self {
            Self::English => english,
            Self::Chinese => chinese,
        }
    }
}

fn path() -> Result<PathBuf> {
    Ok(config_dir()?.join("language.json"))
}

pub fn config_dir() -> Result<PathBuf> {
    #[cfg(target_os = "linux")]
    if let Some(config) = std::env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
    {
        return Ok(config.join("dsh-desktop"));
    }
    let home = std::env::var_os("HOME")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .context("Locate the home directory")?;
    #[cfg(target_os = "macos")]
    // Keep the original directory so the renamed app reads existing preferences.
    return Ok(home.join("Library/Application Support/DSH Desktop"));
    #[cfg(target_os = "linux")]
    return Ok(home.join(".config/dsh-desktop"));
}

fn language_for_tag(tag: &str) -> Option<Language> {
    let primary = tag.trim().split(['-', '_', '.', '@']).next()?;
    match primary.to_ascii_lowercase().as_str() {
        "en" => Some(Language::English),
        "zh" => Some(Language::Chinese),
        _ => None,
    }
}

#[cfg(target_os = "macos")]
fn system_language() -> Language {
    use objc2_foundation::NSLocale;

    let languages = NSLocale::preferredLanguages();
    (0..languages.count())
        .find_map(|index| language_for_tag(&languages.objectAtIndex(index).to_string()))
        .unwrap_or(Language::English)
}

#[cfg(target_os = "linux")]
fn system_language() -> Language {
    for variable in ["LC_ALL", "LC_MESSAGES", "LANGUAGE", "LANG"] {
        if let Ok(value) = std::env::var(variable)
            && !value.trim().is_empty()
        {
            if let Some(language) = value.split(':').find_map(language_for_tag) {
                return language;
            }
            if variable != "LANGUAGE" {
                break;
            }
        }
    }
    Language::English
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_language_tags_and_uses_system_by_default() {
        assert_eq!(Preference::default(), Preference::System);
        assert_eq!(language_for_tag("zh_CN.UTF-8"), Some(Language::Chinese));
        assert_eq!(language_for_tag("zh-Hans-CN"), Some(Language::Chinese));
        assert_eq!(language_for_tag("EN-US"), Some(Language::English));
        assert_eq!(language_for_tag("ja-JP"), None);
        assert_eq!(Preference::English.language(), Language::English);
        assert_eq!(Preference::Chinese.language(), Language::Chinese);
    }
}
