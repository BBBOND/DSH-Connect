mod network;
mod proxy;
mod selfupdate;
mod service;
mod state;

use std::path::{Path, PathBuf};

use anyhow::{Context, Result, ensure};
use clap::{Parser, Subcommand};
use serde_json::json;
use tokio::process::Command;
use url::Url;

use state::State;

const DSH_PACKAGE: &str = "@deepseek-ai/dsh";

#[derive(Parser)]
#[command(
    version,
    about = "Run DSH Web and manage client access on this machine"
)]
struct Cli {
    #[arg(long, global = true, env = "DSHCTL_STATE_DIR")]
    state_dir: Option<PathBuf>,
    #[arg(long, global = true, env = "DSHCTL_DSH_BIN", default_value = "dsh")]
    dsh_bin: PathBuf,
    #[command(subcommand)]
    action: Action,
}

#[derive(Subcommand)]
enum Action {
    /// Start DSH Web and its gateway in the background.
    Start(service::Options),
    /// Run DSH Web and its gateway in the foreground.
    Serve(service::Options),
    /// Show the managed service and aliases.
    Status {
        #[arg(long)]
        json: bool,
    },
    /// Stop the managed DSH Web process and gateway.
    Stop,
    #[command(subcommand)]
    Gateway(Gateway),
    #[command(subcommand)]
    Token(Token),
    #[command(subcommand)]
    Tailscale(network::Tailscale),
    #[command(subcommand)]
    Vpn(network::Vpn),
    #[command(subcommand)]
    Dsh(Dsh),
    /// Check for and install newer releases of this CLI.
    #[command(subcommand, name = "self")]
    SelfCommand(selfupdate::Command),
}

#[derive(Subcommand)]
enum Gateway {
    /// Print, set, or clear the external gateway URL as JSON.
    Address {
        /// An HTTP or HTTPS root URL for reaching the gateway.
        url: Option<String>,
        #[arg(long, conflicts_with = "url")]
        clear: bool,
    },
    /// Print or change the saved gateway listener for the next start as JSON.
    Listen {
        /// Enable listening on all IPv4 interfaces or restrict it to loopback.
        #[arg(value_enum)]
        exposure: Option<service::Exposure>,
    },
}

#[derive(Subcommand)]
enum Token {
    /// Issue a revocable token. Its secret is printed only once.
    Create {
        label: String,
        /// Choose a running service's advertised URL. Defaults to the local URL.
        #[arg(long, conflicts_with = "raw")]
        url: Option<String>,
        /// Print a terminal QR of the launch URL.
        #[arg(long, conflicts_with = "raw")]
        qr: bool,
        /// Print a Bearer token instead of a launch URL.
        #[arg(long)]
        raw: bool,
        #[arg(long, conflicts_with = "qr")]
        json: bool,
    },
    /// Open the workspace using this desktop's revocable gateway token.
    Desktop {
        #[arg(long)]
        json: bool,
    },
    List {
        #[arg(long)]
        json: bool,
    },
    Revoke {
        id: String,
    },
}

#[derive(Subcommand)]
enum Dsh {
    /// Report the installed DSH version.
    Version,
    /// List versions published by DeepSeek on npm.
    Versions,
    /// Install, upgrade or roll back to this exact published version.
    Install { version: semver::Version },
}

#[tokio::main]
async fn main() -> Result<()> {
    let cli = Cli::parse();
    let action = match cli.action {
        Action::Vpn(action) => return network::vpn(action).await,
        Action::Dsh(Dsh::Version) => {
            println!("{}", service::version(&cli.dsh_bin).await?);
            return Ok(());
        }
        Action::Dsh(Dsh::Versions) => {
            return network::run(Command::new("npm").args([
                "view",
                DSH_PACKAGE,
                "versions",
                "--json",
            ]))
            .await;
        }
        Action::SelfCommand(command) => return selfupdate::run(command).await,
        action => action,
    };
    let dir = match cli.state_dir {
        Some(dir) => dir,
        None => state::default_dir()?,
    };
    let state = State::open(dir.clone())?;
    match action {
        Action::Start(options) => {
            let service = service::start(&state, &dir, &cli.dsh_bin, options).await?;
            println!("{}", serde_json::to_string(&service)?);
        }
        Action::Serve(options) => service::serve(state, &cli.dsh_bin, options).await?,
        Action::Status { json } => {
            let status = service::status(&state).await?;
            if json {
                println!("{}", serde_json::to_string(&status)?);
            } else if let Some(service) = status {
                println!("DSH {} is running", service.dsh_version);
                println!("Gateway listener {}", service.listen);
                if let Some(upstream) = service.upstream {
                    println!("DSH upstream {upstream}");
                }
                for url in service.urls {
                    println!("{url}");
                }
            } else {
                println!("DSH is stopped");
            }
        }
        Action::Stop => service::stop(&state).await?,
        Action::Gateway(Gateway::Address { url, clear }) => {
            let address = match url {
                Some(value) => {
                    service::set_gateway_address(&state, Some(proxy::public_base(&value)?)).await?
                }
                None if clear => service::set_gateway_address(&state, None).await?,
                None => state.gateway_address()?,
            };
            println!("{}", serde_json::to_string(&address)?);
        }
        Action::Gateway(Gateway::Listen { exposure }) => {
            let listen = service::gateway_listen(&state, exposure)?;
            println!("{}", serde_json::to_string(&listen)?);
        }
        Action::Token(action) => token(&state, action).await?,
        Action::Tailscale(action) => {
            let running = service::status(&state).await?;
            network::tailscale(action, running).await?;
        }
        Action::Dsh(Dsh::Install { version }) => {
            ensure!(
                cli.dsh_bin == Path::new("dsh"),
                "npm version management requires the default dsh binary"
            );
            let _lock = state
                .lock("service.lock", true)
                .context("stop the service before installing a DSH version")?;
            network::run(Command::new("npm").args([
                "install",
                "--global",
                &format!("{DSH_PACKAGE}@{version}"),
            ]))
            .await?;
            let installed = service::version(&cli.dsh_bin).await?;
            ensure!(
                installed == version.to_string(),
                "npm finished, but dsh on PATH reports {installed}; check the global npm bin directory"
            );
            println!("{installed}");
        }
        Action::Dsh(Dsh::Version | Dsh::Versions) | Action::Vpn(_) | Action::SelfCommand(_) => {
            unreachable!()
        }
    }
    Ok(())
}

async fn token(state: &State, action: Token) -> Result<()> {
    match action {
        Token::Create {
            label,
            url,
            qr,
            raw,
            json,
        } => {
            let base = if raw {
                None
            } else {
                let running = service::status(state)
                    .await?
                    .context("start the service to issue a launch URL")?;
                let selected = match url {
                    Some(url) => {
                        let url = Url::parse(&url).context("parse launch URL base")?;
                        ensure!(
                            running.urls.iter().any(|allowed| allowed == url.as_str()),
                            "URL is not advertised by the gateway"
                        );
                        url
                    }
                    None => Url::parse(
                        running
                            .urls
                            .first()
                            .context("service has no advertised URL")?,
                    )?,
                };
                Some(selected)
            };
            let (id, secret) = state.create_token(label)?;
            let value = match base {
                Some(base) => launch_url(base, &secret),
                None => secret,
            };
            if json {
                println!(
                    "{}",
                    json!({ "id": id, if raw { "token" } else { "url" }: value })
                );
            } else {
                eprintln!("Token ID {id}");
                if qr {
                    use qrcode::render::unicode::Dense1x2;
                    let code = qrcode::QrCode::new(value.as_bytes())?;
                    println!("\x1b[30;47m{}\x1b[0m", code.render::<Dense1x2>().build());
                }
                println!("{value}");
            }
        }
        Token::Desktop { json } => {
            let service = service::status(state)
                .await?
                .context("start the gateway to open the workspace")?;
            let base = Url::parse(service.urls.first().context("gateway has no address")?)?;
            let (id, secret) = state.desktop_token()?;
            let url = launch_url(base, &secret);
            if json {
                println!("{}", json!({"id": id, "url": url}));
            } else {
                println!("{url}");
            }
        }
        Token::List { json } => {
            let tokens = state.list_tokens()?;
            if json {
                println!("{}", serde_json::to_string(&tokens)?);
            } else {
                for token in tokens {
                    println!("{}\t{}", token.id, token.label);
                }
            }
        }
        Token::Revoke { id } => state.revoke_token(&id)?,
    }
    Ok(())
}

fn launch_url(mut base: Url, secret: &str) -> String {
    base.query_pairs_mut().append_pair("token", secret);
    base.into()
}
