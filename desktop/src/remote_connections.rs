use std::{
    collections::HashSet,
    fs::{self, DirBuilder, File, OpenOptions, Permissions},
    io::{ErrorKind, Read, Write},
    net::{IpAddr, Ipv4Addr},
    os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt, PermissionsExt},
    path::{Path, PathBuf},
};

use anyhow::{Context, Result, bail, ensure};
use serde::{Deserialize, Serialize};
use tempfile::NamedTempFile;
use url::{Host, Url};

use crate::locale::Language;

const MAX_LINK_BYTES: usize = 8192;
const MAX_STORE_BYTES: usize = 8 * 1024 * 1024;
const STORE_FILE: &str = "connections.json";

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Connection {
    id: String,
    access_url: String,
    #[serde(skip)]
    address: String,
}

impl Connection {
    pub fn id(&self) -> &str {
        &self.id
    }

    pub fn address(&self) -> &str {
        &self.address
    }

    pub fn access_url(&self) -> &str {
        &self.access_url
    }
}

fn parse(raw: &str) -> Option<(String, String)> {
    let raw = raw.trim();
    if raw.len() > MAX_LINK_BYTES
        || raw.contains('\\')
        || raw.chars().any(|c| c.is_control() || c.is_whitespace())
        || raw.as_bytes().iter().enumerate().any(|(index, byte)| {
            *byte == b'%'
                && !raw
                    .as_bytes()
                    .get(index + 1..index + 3)
                    .is_some_and(|escape| escape.iter().all(u8::is_ascii_hexdigit))
        })
    {
        return None;
    }
    let (_, rest) = raw.split_once("://")?;
    let authority = rest.split(['/', '?', '#']).next()?;
    let path = rest[authority.len()..].split(['?', '#']).next()?;
    if authority.is_empty() || authority.contains('@') || !matches!(path, "" | "/") {
        return None;
    }
    let mut url = Url::parse(raw).ok()?;
    if !matches!(url.scheme(), "http" | "https")
        || url.port() == Some(0)
        || url.path() != "/"
        || url.fragment().is_some()
    {
        return None;
    }
    let ip = match url.host()? {
        Host::Domain(host) if !host.contains('*') => None,
        Host::Domain(_) => return None,
        Host::Ipv4(ip) => Some(IpAddr::V4(ip)),
        Host::Ipv6(ip) => Some(IpAddr::V6(ip).to_canonical()),
    };
    if ip.is_some_and(|ip| {
        ip.is_unspecified() || ip.is_multicast() || ip == IpAddr::V4(Ipv4Addr::BROADCAST)
    }) {
        return None;
    }

    let token = match url.query() {
        None => None,
        Some(query) if query.starts_with("token=") && !query.contains('&') => {
            let (_, token) = url.query_pairs().next()?;
            if token.is_empty()
                || token
                    .chars()
                    .any(|c| c.is_control() || c.is_whitespace() || c == '\u{fffd}')
            {
                return None;
            }
            Some(token.into_owned())
        }
        Some(_) => return None,
    };
    url.set_query(None);
    let address = url.to_string();
    if let Some(token) = token {
        url.query_pairs_mut().append_pair("token", &token);
    }
    (url.as_str().len() <= MAX_LINK_BYTES).then(|| (address, url.into()))
}

pub fn load(config_dir: &Path) -> Result<Vec<Connection>> {
    match private_directory(config_dir, false)? {
        Some(directory) => read(&directory),
        None => Ok(Vec::new()),
    }
}

pub fn save(config_dir: &Path, raw: &str, language: Language) -> Result<Vec<Connection>> {
    let (address, access_url) = parse(raw).context(language.text(
        "Enter an HTTP or HTTPS gateway link with at most one nonempty token.",
        "请输入 HTTP 或 HTTPS 网关链接，链接只能包含一个非空令牌。",
    ))?;
    let directory = private_directory(config_dir, true)?.context("Open remote connections")?;
    let _lock = lock(&directory)?;
    let mut connections = read(&directory)?;
    let index = connections
        .iter()
        .position(|entry| entry.address == address);
    if index
        .is_some_and(|index| connections[index].access_url == access_url || access_url == address)
    {
        return Ok(connections);
    }

    // Keep a nonsecret workspace ID stable until the link's credential changes.
    let file = tempfile::Builder::new()
        .prefix("connection-")
        .rand_bytes(24)
        .permissions(Permissions::from_mode(0o600))
        .tempfile_in(&directory)
        .context("Create a private remote connection file")?;
    let id = file
        .path()
        .file_name()
        .and_then(|name| name.to_str())
        .context("Generate remote connection ID")?
        .to_owned();
    ensure!(
        connections.iter().all(|entry| entry.id != id),
        "Could not generate a unique remote connection ID"
    );
    let entry = Connection {
        id,
        access_url,
        address,
    };
    if let Some(index) = index {
        connections[index] = entry;
    } else {
        connections.push(entry);
    }
    write(&directory, file, &connections)?;
    Ok(connections)
}

pub fn remove(config_dir: &Path, id: &str) -> Result<Vec<Connection>> {
    let Some(directory) = private_directory(config_dir, false)? else {
        return Ok(Vec::new());
    };
    let _lock = lock(&directory)?;
    let mut connections = read(&directory)?;
    let previous = connections.len();
    connections.retain(|entry| entry.id != id);
    if connections.len() != previous {
        let file =
            NamedTempFile::new_in(&directory).context("Create a temporary connection file")?;
        write(&directory, file, &connections)?;
    }
    Ok(connections)
}

fn metadata(path: &Path) -> Result<Option<fs::Metadata>> {
    match fs::symlink_metadata(path) {
        Ok(metadata) => Ok(Some(metadata)),
        Err(error) if error.kind() == ErrorKind::NotFound => Ok(None),
        Err(error) => Err(error).context("Check remote connection directory"),
    }
}

fn private_directory(config_dir: &Path, create: bool) -> Result<Option<PathBuf>> {
    if create {
        fs::create_dir_all(config_dir).context("Create the application settings directory")?;
    }
    let Some(parent) = metadata(config_dir)? else {
        return Ok(None);
    };
    // The private directory must not be replaceable by another local user.
    let uid = unsafe { libc::geteuid() };
    ensure!(
        parent.is_dir() && parent.uid() == uid && parent.mode() & 0o022 == 0,
        "Application settings directory is not owned by the current user or is writable by other users"
    );

    let directory = config_dir.join("remote-connections");
    if create {
        match DirBuilder::new().mode(0o700).create(&directory) {
            Ok(()) => {}
            Err(error) if error.kind() == ErrorKind::AlreadyExists => {}
            Err(error) => {
                return Err(error).context("Create the private remote connection directory");
            }
        }
    }
    let Some(private) = metadata(&directory)? else {
        return Ok(None);
    };
    ensure!(
        private.is_dir() && private.uid() == uid && private.mode() & 0o777 == 0o700,
        "Remote connection directory must be owned by the current user and have mode 0700"
    );
    Ok(Some(directory))
}

fn open_private(path: &Path, create: bool) -> Result<Option<File>> {
    let file = match OpenOptions::new()
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_NONBLOCK)
        .read(true)
        .write(create)
        .create(create)
        .open(path)
    {
        Ok(file) => file,
        Err(error) if !create && error.kind() == ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error).context("Open the private remote connection file"),
    };
    let permissions = file
        .metadata()
        .context("Check remote connection permissions")?;
    ensure!(
        permissions.is_file()
            && permissions.uid() == unsafe { libc::geteuid() }
            && permissions.mode() & 0o777 == 0o600,
        "Remote connection file must be owned by the current user and have mode 0600"
    );
    Ok(Some(file))
}

fn lock(directory: &Path) -> Result<File> {
    let file = open_private(&directory.join("connections.lock"), true)?
        .context("Open remote connection lock")?;
    file.lock().context("Lock the remote connection list")?;
    Ok(file)
}

fn read(directory: &Path) -> Result<Vec<Connection>> {
    let Some(file) = open_private(&directory.join(STORE_FILE), false)? else {
        return Ok(Vec::new());
    };
    let mut contents = Vec::new();
    file.take((MAX_STORE_BYTES + 1) as u64)
        .read_to_end(&mut contents)
        .context("Read remote connections")?;
    ensure!(
        contents.len() <= MAX_STORE_BYTES,
        "Remote connection list is too large"
    );
    let mut entries: Vec<Connection> = serde_json::from_slice(&contents)
        .map_err(|_| anyhow::anyhow!("Remote connection list is invalid"))?;
    let mut ids = HashSet::new();
    let mut addresses = HashSet::new();
    for entry in &mut entries {
        let Some((address, access_url)) = parse(&entry.access_url) else {
            bail!("Remote connection list contains an invalid link");
        };
        ensure!(
            !entry.id.is_empty()
                && entry.id.len() <= 64
                && entry
                    .id
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || byte == b'-')
                && ids.insert(&entry.id)
                && addresses.insert(address.clone()),
            "Remote connection list contains invalid identifiers or duplicate addresses"
        );
        entry.address = address;
        entry.access_url = access_url;
    }
    Ok(entries)
}

fn write(directory: &Path, mut file: NamedTempFile, entries: &[Connection]) -> Result<()> {
    let bytes = serde_json::to_vec(entries).context("Encode the remote connection list")?;
    ensure!(
        bytes.len() <= MAX_STORE_BYTES,
        "Remote connection list is too large"
    );
    file.as_file()
        .set_permissions(Permissions::from_mode(0o600))?;
    file.write_all(&bytes)
        .context("Write the remote connection list")?;
    file.as_file().sync_all()?;
    file.persist(directory.join(STORE_FILE))
        .context("Save the remote connection list")?;
    File::open(directory)?.sync_all()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn link_validation_keeps_tokens_out_of_the_display_address() {
        assert_eq!(
            parse("  HTTPS://DSH.Example:443/?token=dshctl_test%2fvalue\n"),
            Some((
                "https://dsh.example/".into(),
                "https://dsh.example/?token=dshctl_test%2Fvalue".into()
            ))
        );
        assert_eq!(
            parse("http://100.100.100.100:8048"),
            Some((
                "http://100.100.100.100:8048/".into(),
                "http://100.100.100.100:8048/".into()
            ))
        );
        for invalid in [
            "https://dsh.test/path?token=test",
            "https://dsh.test/path/..?token=test",
            "https://user:password@dsh.test/?token=test",
            "https://@dsh.test/?token=test",
            "https://dsh.test/?token=test#fragment",
            "https://dsh.test/?token=test&token=again",
            "https://dsh.test/?token=test&redirect=unsafe",
            "https://dsh.test/?token=%0D%0Avalue",
            "https://dsh.test/?token=%FF",
            "https://dsh.test/?token=broken%encoding",
            "https://dsh.test/?token=",
            "https://dsh.test/?token=+",
            "https://dsh.\ttest/",
            "https:///dsh.test/",
            "http://0.0.0.0:8048/?token=test",
            "http://[::]:8048/",
            "http://239.0.0.1:8048/",
            "http://255.255.255.255:8048/",
            "http://dsh.test:0/",
            "dsh.test:8048/?token=test",
            "file:///tmp/test?token=test",
        ] {
            assert!(parse(invalid).is_none(), "accepted {invalid}");
        }
    }

    #[test]
    fn saves_updates_and_removes_by_origin_without_reusing_a_stale_workspace() -> Result<()> {
        let root = tempfile::tempdir()?;
        let config = root.path().join("settings");
        assert!(load(&config)?.is_empty());
        assert!(!config.exists());
        let initial = save(
            &config,
            "http://192.168.1.100:8048/?token=first",
            Language::English,
        )?;
        let original_id = initial[0].id().to_owned();
        assert_eq!(load(&config)?[0].address(), "http://192.168.1.100:8048/");
        let duplicate = save(
            &config,
            "HTTP://192.168.1.100:8048?token=first",
            Language::English,
        )?;
        assert_eq!(duplicate.len(), 1);
        assert_eq!(duplicate[0].id(), original_id);
        let address_only = save(&config, "http://192.168.1.100:8048/", Language::English)?;
        assert_eq!(address_only[0].id(), original_id);
        assert_eq!(address_only[0].access_url(), initial[0].access_url());

        let updated = save(
            &config,
            "http://192.168.1.100:8048/?token=second",
            Language::English,
        )?;
        assert_eq!(updated.len(), 1);
        assert_ne!(updated[0].id(), original_id);
        let restored = load(&config)?;
        assert_eq!(
            restored[0].access_url(),
            "http://192.168.1.100:8048/?token=second"
        );
        assert_eq!(restored[0].id(), updated[0].id());
        assert_eq!(remove(&config, &original_id)?.len(), 1);
        assert!(remove(&config, restored[0].id())?.is_empty());
        assert!(load(&config)?.is_empty());
        Ok(())
    }

    #[test]
    fn requires_private_permissions_and_rejects_symlinks() -> Result<()> {
        let root = tempfile::tempdir()?;
        let config = root.path();
        save(config, "https://dsh.test/?token=fixture", Language::English)?;
        let directory = config.join("remote-connections");
        let file = directory.join(STORE_FILE);
        assert_eq!(directory.metadata()?.mode() & 0o777, 0o700);
        assert_eq!(file.metadata()?.mode() & 0o777, 0o600);

        fs::set_permissions(&file, Permissions::from_mode(0o640))?;
        assert!(load(config).is_err());
        fs::set_permissions(&file, Permissions::from_mode(0o600))?;
        let elsewhere = config.join("elsewhere");
        fs::rename(&file, &elsewhere)?;
        std::os::unix::fs::symlink(&elsewhere, &file)?;
        assert!(load(config).is_err());
        assert!(save(config, "https://next.test/", Language::English).is_err());

        fs::rename(&directory, config.join("other-directory"))?;
        std::os::unix::fs::symlink(config.join("other-directory"), directory)?;
        assert!(load(config).is_err());
        Ok(())
    }

    #[test]
    fn concurrent_writes_preserve_both_origins() -> Result<()> {
        let root = tempfile::tempdir()?;
        std::thread::scope(|scope| {
            let first = scope.spawn(|| save(root.path(), "https://one.test/", Language::English));
            let second = scope.spawn(|| save(root.path(), "https://two.test/", Language::English));
            first.join().expect("first writer")?;
            second.join().expect("second writer")?;
            anyhow::Ok(())
        })?;
        assert_eq!(load(root.path())?.len(), 2);
        Ok(())
    }
}
