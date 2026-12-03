use std::{
    net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr},
    path::PathBuf,
    process::Stdio,
};

use anyhow::{Context, Result, bail, ensure};
use clap::Subcommand;
use serde_json::Value;
use tokio::process::Command;

use crate::{proxy, state::Service};

#[derive(Subcommand)]
pub enum Tailscale {
    Status,
    /// Connect using the installed Tailscale client.
    Up,
    /// Print this machine's Tailnet HTTPS URL.
    Url {
        #[arg(long, default_value_t = 8443)]
        port: u16,
    },
    /// Publish the running loopback gateway over private Tailnet HTTPS.
    Serve {
        #[arg(long, default_value_t = 8443)]
        port: u16,
    },
    /// Remove just this gateway's Tailnet HTTPS mapping.
    Unserve {
        #[arg(long, default_value_t = 8443)]
        port: u16,
    },
}

#[derive(Subcommand)]
pub enum Vpn {
    /// Show WireGuard interfaces and their latest handshakes.
    Status,
    /// Bring up a tunnel from a trusted wg-quick configuration.
    Up { config: PathBuf },
    /// Bring down a tunnel started by wg-quick.
    Down { config: PathBuf },
}

pub async fn tailscale(action: Tailscale, service: Option<Service>) -> Result<()> {
    match action {
        Tailscale::Status => run(Command::new("tailscale").arg("status")).await,
        Tailscale::Up => run(Command::new("tailscale").arg("up")).await,
        Tailscale::Url { port } => {
            println!("{}", tailscale_url(port).await?);
            Ok(())
        }
        Tailscale::Serve { port } | Tailscale::Unserve { port } => {
            let service =
                service.context("start the gateway before changing its Tailnet mapping")?;
            let target = tailscale_proxy_target(service.listen)?;
            let local_origin = proxy::public_base(&target)?;
            ensure!(
                service.urls.iter().any(|url| url == local_origin.as_str()),
                "Tailscale Serve needs a loopback HTTP gateway"
            );
            let public = tailscale_url(port).await?;
            ensure!(
                matches!(action, Tailscale::Unserve { .. })
                    || service.urls.iter().any(|url| url == public.as_str()),
                "add {public} to the gateway's advertised addresses before enabling Tailscale Serve"
            );

            let config =
                json_output(Command::new("tailscale").args(["serve", "status", "--json"])).await?;
            let authority = format!(
                "{}:{port}",
                public.host_str().expect("Tailnet URL has a host")
            );
            ensure!(
                config["AllowFunnel"][&authority].as_bool() != Some(true),
                "the selected Tailscale port has public Funnel enabled; choose a private port",
            );
            let root = &config["Web"][&authority]["Handlers"]["/"];
            let proxy = root["Proxy"].as_str();
            let mut command = Command::new("tailscale");
            command.arg("serve");
            if matches!(action, Tailscale::Serve { .. }) {
                if proxy == Some(target.as_str()) {
                    println!("{public}");
                    return Ok(());
                }
                ensure!(
                    root.is_null(),
                    "the Tailnet HTTPS root already serves another application"
                );
                command
                    .arg("--bg")
                    .arg(format!("--https={port}"))
                    .arg(&target);
            } else {
                ensure!(
                    proxy == Some(target.as_str()),
                    "the Tailnet HTTPS root does not belong to this gateway"
                );
                command
                    .arg(format!("--https={port}"))
                    .arg(&target)
                    .arg("off");
            }
            run(&mut command).await
        }
    }
}

fn tailscale_proxy_target(listen: SocketAddr) -> Result<String> {
    let loopback = match listen.ip() {
        IpAddr::V4(ip) if ip.is_unspecified() || ip == Ipv4Addr::LOCALHOST => {
            IpAddr::V4(Ipv4Addr::LOCALHOST)
        }
        IpAddr::V6(ip) if ip.is_unspecified() => IpAddr::V6(Ipv6Addr::LOCALHOST),
        _ => {
            bail!("Tailscale Serve requires a gateway listening on 127.0.0.1 or a wildcard address")
        }
    };
    Ok(format!(
        "http://{}",
        SocketAddr::new(loopback, listen.port())
    ))
}

async fn tailscale_url(port: u16) -> Result<url::Url> {
    ensure!(port != 0, "Tailscale HTTPS port must be nonzero");
    let status = json_output(Command::new("tailscale").args(["status", "--json"])).await?;
    ensure!(
        status["BackendState"] == "Running",
        "connect Tailscale first"
    );
    let host = status["Self"]["DNSName"]
        .as_str()
        .context("Tailscale did not report its DNS name")?
        .trim_end_matches('.');
    proxy::public_base(&format!("https://{host}:{port}/"))
}

pub async fn vpn(action: Vpn) -> Result<()> {
    match action {
        Vpn::Status => run(Command::new("wg").arg("show")).await,
        Vpn::Up { ref config } | Vpn::Down { ref config } => {
            let path = config
                .canonicalize()
                .context("find WireGuard configuration")?;
            ensure!(
                path.is_file() && path.extension().is_some_and(|value| value == "conf"),
                "supply a WireGuard .conf file"
            );
            let verb = if matches!(action, Vpn::Up { .. }) {
                "up"
            } else {
                "down"
            };
            run(Command::new("wg-quick").arg(verb).arg(path)).await
        }
    }
}

async fn json_output(command: &mut Command) -> Result<Value> {
    let output = command
        .stdin(Stdio::null())
        .output()
        .await
        .context("run tailscale command")?;
    ensure!(
        output.status.success(),
        "tailscale command exited with {}",
        output.status
    );
    serde_json::from_slice(&output.stdout).context("parse tailscale status JSON")
}

pub async fn run(command: &mut Command) -> Result<()> {
    let program = command.as_std().get_program().to_owned();
    let status = command
        .status()
        .await
        .with_context(|| format!("run {}", program.to_string_lossy()))?;
    ensure!(
        status.success(),
        "{} exited with {status}",
        program.to_string_lossy()
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::tailscale_proxy_target;

    #[test]
    fn tailscale_proxy_uses_same_family_loopback_for_wildcard() {
        for (listener, target) in [
            ("127.0.0.1:8048", "http://127.0.0.1:8048"),
            ("0.0.0.0:8048", "http://127.0.0.1:8048"),
            ("[::]:8048", "http://[::1]:8048"),
        ] {
            assert_eq!(
                tailscale_proxy_target(listener.parse().unwrap()).unwrap(),
                target
            );
        }
        assert!(tailscale_proxy_target("192.0.2.1:8048".parse().unwrap()).is_err());
        assert!(tailscale_proxy_target("[2001:db8::1]:8048".parse().unwrap()).is_err());
    }
}
