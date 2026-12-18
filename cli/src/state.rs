use std::{
    fs::{self, File, OpenOptions},
    io::{ErrorKind, Read, Write},
    os::{
        fd::AsRawFd,
        unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt},
    },
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, bail, ensure};
use ring::hmac;
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

const DESKTOP_TOKEN_LABEL: &str = "DSH Connect";

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Service {
    pub listen: std::net::SocketAddr,
    pub urls: Vec<String>,
    pub dsh_version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub upstream: Option<std::net::SocketAddr>,
}

#[derive(Serialize, Deserialize)]
pub struct Token {
    pub id: String,
    pub label: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    hash: Option<String>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    desktop: bool,
}

#[derive(Clone)]
pub struct State {
    dir: PathBuf,
}

/// 由 `dshctl dsh install/update` 安装并选中的 DSH 运行时；`binary` 指向该版本目录里的 `dsh`。
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ActiveDsh {
    pub version: String,
    pub binary: PathBuf,
}

impl State {
    pub fn open(dir: PathBuf) -> Result<Self> {
        ensure!(
            dir.is_absolute(),
            "state directory must be an absolute path"
        );
        match fs::DirBuilder::new().mode(0o700).create(&dir) {
            Ok(()) => {}
            Err(error) if error.kind() == ErrorKind::AlreadyExists => {}
            Err(error) => return Err(error).context("create state directory"),
        }
        Self::validate(&dir)?;
        Ok(Self { dir })
    }

    /// Open an already initialized state directory without creating it.
    pub fn open_existing(dir: PathBuf) -> Result<Self> {
        ensure!(
            dir.is_absolute(),
            "state directory must be an absolute path"
        );
        ensure!(
            dir.is_dir(),
            "state directory {} does not exist",
            dir.display()
        );
        Self::validate(&dir)?;
        Ok(Self { dir })
    }

    fn validate(dir: &Path) -> Result<()> {
        let metadata = fs::symlink_metadata(dir)?;
        ensure!(
            metadata.is_dir()
                && metadata.uid() == unsafe { libc::geteuid() }
                && metadata.mode() & 0o077 == 0,
            "state directory must be owned by the current user and have mode 0700"
        );
        Ok(())
    }

    pub fn socket(&self) -> PathBuf {
        self.dir.join("control.sock")
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn active_dsh(&self) -> Result<Option<ActiveDsh>> {
        match File::open(self.dir.join("runtime.json")) {
            Ok(file) => Ok(Some(
                serde_json::from_reader(file).context("read selected DSH runtime")?,
            )),
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
            Err(error) => Err(error).context("open selected DSH runtime"),
        }
    }

    /// `None` 表示回到 PATH 上的 `dsh`（没有用 `dshctl` 安装过运行时）。
    pub fn save_active_dsh(&self, active: Option<&ActiveDsh>) -> Result<()> {
        let path = self.dir.join("runtime.json");
        match active {
            Some(active) => self
                .write_json(path, active)
                .context("save selected DSH runtime"),
            None => {
                match fs::remove_file(&path) {
                    Ok(()) => {}
                    Err(error) if error.kind() == ErrorKind::NotFound => {}
                    Err(error) => return Err(error).context("clear selected DSH runtime"),
                }
                File::open(&self.dir)
                    .and_then(|dir| dir.sync_all())
                    .context("sync state directory")?;
                Ok(())
            }
        }
    }

    pub fn lock(&self, name: &str, nonblocking: bool) -> Result<File> {
        let file = OpenOptions::new()
            .create(true)
            .truncate(false)
            .read(true)
            .write(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW)
            .open(self.dir.join(name))?;
        let flags = libc::LOCK_EX | if nonblocking { libc::LOCK_NB } else { 0 };
        if unsafe { libc::flock(file.as_raw_fd(), flags) } != 0 {
            return Err(std::io::Error::last_os_error()).context("acquire state lock");
        }
        Ok(file)
    }

    pub fn attempt_log(&self) -> Result<tempfile::NamedTempFile> {
        tempfile::Builder::new()
            .prefix(".startup-")
            .tempfile_in(&self.dir)
            .context("open private startup log")
    }

    fn token_path(&self) -> PathBuf {
        self.dir.join("tokens.json")
    }

    fn tokens(&self) -> Result<Vec<Token>> {
        match File::open(self.token_path()) {
            Ok(file) => Ok(serde_json::from_reader(file)?),
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(Vec::new()),
            Err(error) => Err(error).context("read token store"),
        }
    }

    /// Atomically replace a JSON file in the state directory. `NamedTempFile`
    /// creates the replacement with mode 0600 before it is renamed into place.
    pub(crate) fn write_json(
        &self,
        path: PathBuf,
        value: &(impl Serialize + ?Sized),
    ) -> Result<()> {
        let mut file = tempfile::NamedTempFile::new_in(&self.dir)?;
        serde_json::to_writer(file.as_file_mut(), value)?;
        file.as_file_mut().write_all(b"\n")?;
        file.as_file().sync_all()?;
        file.persist(path)?;
        File::open(&self.dir)?.sync_all()?;
        Ok(())
    }

    pub fn gateway_options<T: DeserializeOwned>(&self) -> Result<Option<T>> {
        match File::open(self.dir.join("gateway.json")) {
            Ok(file) => Ok(Some(serde_json::from_reader(file)?)),
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
            Err(error) => Err(error).context("read saved gateway options"),
        }
    }

    pub fn save_gateway_options<T: Serialize>(&self, options: &T) -> Result<()> {
        self.write_json(self.dir.join("gateway.json"), options)
            .context("save gateway options")
    }

    pub fn lock_gateway_settings(&self) -> Result<File> {
        self.lock("gateway-settings.lock", false)
    }

    pub fn gateway_address(&self) -> Result<Option<String>> {
        match File::open(self.dir.join("gateway-address.json")) {
            Ok(file) => {
                serde_json::from_reader(file).context("read saved external gateway address")
            }
            Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
            Err(error) => Err(error).context("open saved external gateway address"),
        }
    }

    pub fn save_gateway_address(&self, address: Option<&str>) -> Result<()> {
        self.write_json(self.dir.join("gateway-address.json"), &address)
            .context("save external gateway address")
    }

    pub fn session_key(&self) -> Result<[u8; 32]> {
        self.private_key("session.key")
    }

    fn private_key(&self, name: &str) -> Result<[u8; 32]> {
        let _lock = self.lock("keys.lock", false)?;
        let path = self.dir.join(name);
        let mut file = match OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
            .open(&path)
        {
            Ok(file) => file,
            Err(error) if error.kind() == ErrorKind::NotFound => {
                let key = random_bytes::<32>()?;
                let mut file = tempfile::NamedTempFile::new_in(&self.dir)?;
                file.write_all(&key)?;
                file.as_file().sync_all()?;
                file.persist_noclobber(path)?;
                File::open(&self.dir)?.sync_all()?;
                return Ok(key);
            }
            Err(error) => return Err(error).with_context(|| format!("open private key {name}")),
        };
        let metadata = file.metadata()?;
        ensure!(
            metadata.is_file()
                && metadata.uid() == unsafe { libc::geteuid() }
                && metadata.mode() & 0o777 == 0o600
                && metadata.len() == 32,
            "invalid private key file {name}"
        );
        let mut key = [0; 32];
        file.read_exact(&mut key)?;
        Ok(key)
    }

    pub fn create_token(&self, label: String) -> Result<(String, String)> {
        ensure!(
            !label.trim().is_empty() && label.len() <= 100 && !label.chars().any(char::is_control),
            "label must be between 1 and 100 bytes with no control characters"
        );
        let _lock = self.lock("tokens.lock", false)?;
        let mut tokens = self.tokens()?;
        let id = random_hex::<12>()?;
        let secret = format!("dshctl_{id}_{}", random_hex::<32>()?);
        tokens.push(Token {
            id: id.clone(),
            label,
            hash: Some(hash(&secret)),
            desktop: false,
        });
        self.write_json(self.token_path(), &tokens)?;
        Ok((id, secret))
    }

    pub fn desktop_token(&self) -> Result<(String, String)> {
        let _lock = self.lock("tokens.lock", false)?;
        let mut tokens = self.tokens()?;
        let key = hmac::Key::new(hmac::HMAC_SHA256, &self.private_key("desktop.key")?);
        if let Some(token) = tokens.iter().find(|token| token.desktop) {
            let secret = desktop_secret(&key, &token.id);
            if token.hash.as_deref() == Some(&hash(&secret)) {
                return Ok((token.id.clone(), secret));
            }
        }

        let id = random_hex::<12>()?;
        let secret = desktop_secret(&key, &id);
        tokens.retain(|token| !token.desktop);
        tokens.push(Token {
            id: id.clone(),
            label: DESKTOP_TOKEN_LABEL.into(),
            hash: Some(hash(&secret)),
            desktop: true,
        });
        self.write_json(self.token_path(), &tokens)?;
        Ok((id, secret))
    }

    pub fn list_tokens(&self) -> Result<Vec<Token>> {
        Ok(self
            .tokens()?
            .into_iter()
            .map(|mut token| {
                if token.desktop {
                    token.label = DESKTOP_TOKEN_LABEL.into();
                }
                token.hash = None;
                token.desktop = false;
                token
            })
            .collect())
    }

    pub fn revoke_token(&self, id: &str) -> Result<()> {
        let _lock = self.lock("tokens.lock", false)?;
        let mut tokens = self.tokens()?;
        let previous = tokens.len();
        tokens.retain(|token| token.id != id);
        if previous == tokens.len() {
            bail!("token id not found");
        }
        self.write_json(self.token_path(), &tokens)
    }

    pub fn token_id<'a>(&self, raw: &'a str) -> Option<&'a str> {
        let (id, secret) = raw
            .strip_prefix("dshctl_")
            .and_then(|value| value.split_once('_'))?;
        if id.len() != 24 || secret.len() != 64 {
            return None;
        }
        let digest = hash(raw);
        self.tokens()
            .is_ok_and(|tokens| {
                tokens.into_iter().any(|token| {
                    token.id == id
                        && token.hash.is_some_and(|stored| {
                            bool::from(stored.as_bytes().ct_eq(digest.as_bytes()))
                        })
                })
            })
            .then_some(id)
    }

    pub fn token_exists(&self, id: &str) -> bool {
        self.tokens()
            .is_ok_and(|tokens| tokens.into_iter().any(|token| token.id == id))
    }
}

pub fn random_bytes<const N: usize>() -> Result<[u8; N]> {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).map_err(|error| anyhow::anyhow!("OS random generator: {error}"))?;
    Ok(bytes)
}

fn random_hex<const N: usize>() -> Result<String> {
    Ok(hex(&random_bytes::<N>()?))
}

fn hash(raw: &str) -> String {
    hex(&Sha256::digest(raw.as_bytes()))
}

fn desktop_secret(key: &hmac::Key, id: &str) -> String {
    let signature = hmac::sign(key, id.as_bytes());
    format!("dshctl_{id}_{}", hex(signature.as_ref()))
}

pub fn hex(bytes: &[u8]) -> String {
    use std::fmt::Write;
    let mut output = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        write!(output, "{byte:02x}").expect("write to String");
    }
    output
}

pub fn default_dir() -> Result<PathBuf> {
    std::env::var_os("HOME")
        .filter(|value| !value.is_empty())
        .map(|home| Path::new(&home).join(".dshctl"))
        .context("HOME is unset; pass --state-dir")
}
