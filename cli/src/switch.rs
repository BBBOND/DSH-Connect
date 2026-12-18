//! Private control protocol between the staging process and the supervisor.
//! Only the supervisor is allowed to stop its child. It keeps both listeners
//! bound and holds service.lock until healthy commit or rollback.
use super::*;
use crate::{
    manage,
    state::{hex, random_bytes},
};
use semver::Version;
use std::fs;

#[derive(Serialize, Deserialize)]
pub(super) struct SwitchRequest {
    instance: String,
    target: String,
    job: Option<String>,
}

pub(super) enum Control {
    Continue,
    Stop,
    Switch(SwitchRequest, UnixStream),
}

pub async fn switch_runtime(
    state: &State,
    instance: String,
    target: &str,
    job: Option<&str>,
) -> Result<Service> {
    let request = SwitchRequest {
        instance,
        target: target.to_owned(),
        job: job.map(str::to_owned),
    };
    let mut command = b"switch ".to_vec();
    serde_json::to_writer(&mut command, &request)?;
    time::timeout(Duration::from_secs(180), async {
        let mut stream = UnixStream::connect(state.socket()).await?;
        stream.write_all(&command).await?;
        stream.shutdown().await?;
        let mut data = Vec::new();
        stream.take(16384).read_to_end(&mut data).await?;
        let result: Result<Service, String> = serde_json::from_slice(&data)?;
        result.map_err(anyhow::Error::msg)
    })
    .await
    .context("timed out waiting for the gateway switch")?
}

pub(super) struct Backend {
    pub report: Service,
    pub instance: String,
    pub child: Child,
    pub proxy: Proxy,
    pub launch: Url,
    binary: PathBuf,
    program: PathBuf,
}

impl Backend {
    pub async fn launch(
        state: &State,
        binary: &Path,
        addr: SocketAddr,
        urls: Vec<Url>,
    ) -> Result<Self> {
        use std::os::unix::fs::PermissionsExt;
        let program = if binary.components().count() == 1 {
            std::env::split_paths(&std::env::var_os("PATH").unwrap_or_default())
                .map(|dir| dir.join(binary))
                .find(|path| {
                    path.metadata()
                        .is_ok_and(|meta| meta.is_file() && meta.permissions().mode() & 0o111 != 0)
                })
                .context("DSH executable missing from PATH")?
        } else {
            binary.to_owned()
        };
        Self::launch_program(state, binary, fs::canonicalize(program)?, addr, urls).await
    }

    async fn launch_program(
        state: &State,
        binary: &Path,
        program: PathBuf,
        addr: SocketAddr,
        urls: Vec<Url>,
    ) -> Result<Self> {
        let dsh_version = version(&program).await?;
        let mut command = Command::new(&program);
        command
            .args([
                "--profile",
                "web",
                "--host",
                "127.0.0.1",
                "--port",
                "0",
                "--no-open",
            ])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .kill_on_drop(true);
        if crate::container::enabled()
            && let Some(workspace) = crate::container::workspace_dir()
        {
            command.current_dir(workspace);
        }
        let mut child = command.spawn().context("start dsh --profile web")?;
        let (sender, mut receiver) = mpsc::channel(1);
        tokio::spawn(read_startup(
            child.stdout.take().expect("piped stdout"),
            sender.clone(),
        ));
        tokio::spawn(read_startup(
            child.stderr.take().expect("piped stderr"),
            sender,
        ));

        let launch = tokio::select! {
            result = time::timeout(STARTUP_TIMEOUT, receiver.recv()) => {
                result.context("timed out waiting for the DSH startup URL")?
                    .context("DSH closed its output without reporting a startup URL")?
            }
            result = child.wait() => bail!("DSH exited before startup ({})", result?),
        };
        drop(receiver);
        let upstream = SocketAddr::from(([127, 0, 0, 1], launch.port().expect("explicit port")));
        let cookie = proxy::bootstrap(upstream, &launch).await?;
        let instance = hex(&random_bytes::<16>()?);
        let report = Service {
            listen: addr,
            urls: urls.iter().map(ToString::to_string).collect(),
            dsh_version,
            upstream: Some(upstream),
        };
        let context =
            UpdateContext::for_running(state, report.dsh_version.clone(), binary, instance.clone());
        let proxy = Proxy::new(state.clone(), urls, upstream, cookie, context)?;
        Ok(Self {
            report,
            instance,
            child,
            proxy,
            launch,
            binary: binary.into(),
            program,
        })
    }

    pub fn publish(&self, state: &State) {
        if crate::container::enabled() {
            return;
        }
        if let Ok(version) = Version::parse(&self.report.dsh_version)
            && let Err(error) = update::reconcile_on_start(state, &version)
        {
            eprintln!("Could not initialize DSH update status: {error:#}");
        }
    }

    async fn healthy(
        &mut self,
        listener: &TcpListener,
        tls: Option<(&Path, &tokio_rustls::TlsAcceptor)>,
        expected: &str,
    ) -> Result<()> {
        ensure!(
            self.report.dsh_version == expected,
            "unexpected running DSH version"
        );
        ensure!(
            self.report.listen == listener.local_addr()?,
            "gateway listener changed"
        );
        let origin = Url::parse(&self.report.urls[0])?;
        time::timeout(
            Duration::from_secs(8),
            self.proxy.probe(listener, &origin, tls),
        )
        .await
        .context("gateway health check timed out")??;
        ensure!(
            self.child.try_wait()?.is_none(),
            "DSH exited during health check"
        );
        Ok(())
    }

    pub async fn switch(
        &mut self,
        state: &State,
        options: &Options,
        listener: &TcpListener,
        tls: Option<&tokio_rustls::TlsAcceptor>,
        connections: &mut tokio::task::JoinSet<()>,
        request: &SwitchRequest,
    ) -> Result<()> {
        let tls = options.tls_cert.as_deref().zip(tls);
        let _exclusive = state
            .lock("switch.lock", true)
            .context("gateway lifecycle operation in progress")?;
        ensure!(
            self.instance == request.instance,
            "the original gateway changed"
        );
        ensure!(
            !crate::container::enabled(),
            "{}",
            crate::container::RUNTIME_CHANGE_REJECTED
        );
        ensure!(
            update::supports_managed_update(state, &self.binary),
            "custom runtime cannot be switched"
        );
        let target = Version::parse(&request.target)?;
        let binary = manage::runtime_binary(state, &target.to_string());
        let original = self.report.clone();
        let previous = state.active_dsh()?;
        let urls = original
            .urls
            .iter()
            .map(|url| Url::parse(url))
            .collect::<Result<Vec<_>, _>>()?;
        ensure!(
            version(&binary).await? == request.target,
            "staged runtime changed"
        );
        ensure!(
            version(&self.program).await? == original.dsh_version,
            "rollback runtime changed"
        );
        self.healthy(listener, tls, &original.dsh_version).await?;
        let journal = state.dir().join("runtime-switch.json");
        state.write_json(
            journal.clone(),
            &serde_json::json!({
                "request": request, "previousBinary": self.program, "previousSelection": previous,
                "previousService": original, "options": options, "targetBinary": binary,
            }),
        )?;
        if let Some(id) = &request.job {
            let job = update::read_job(state).context("update job disappeared")?;
            ensure!(
                job.id == *id
                    && job.target == request.target
                    && job.previous.as_deref() == Some(&original.dsh_version),
                "update job changed"
            );
            update::set_job_state(state, id, update::JobState::Switching)?;
        }
        connections.shutdown().await;
        terminate(&mut self.child).await;
        let switched = async {
            ensure!(self.child.try_wait()?.is_some(), "old DSH did not stop");
            let mut candidate = Self::launch(state, &binary, original.listen, urls.clone()).await?;
            let check = async {
                candidate.healthy(listener, tls, &request.target).await?;
                manage::select_runtime(state, &target, &binary)?;
                if let Some(id) = &request.job {
                    update::complete_switch(state, id, &candidate.report.dsh_version)?;
                }
                Ok::<_, anyhow::Error>(())
            }
            .await;
            if let Err(error) = check {
                terminate(&mut candidate.child).await;
                return Err(error);
            }
            Ok(candidate)
        }
        .await;
        let outcome = match switched {
            Ok(candidate) => {
                *self = candidate;
                self.publish(state);
                Ok(())
            }
            Err(error) => {
                // The original selection may differ from the actual running
                // binary. A write error must never short-circuit the restart.
                let restore_config = state.save_active_dsh(previous.as_ref());
                let restore = async {
                    if self.child.try_wait()?.is_some() {
                        *self = Self::launch_program(
                            state,
                            &self.binary,
                            self.program.clone(),
                            original.listen,
                            urls,
                        )
                        .await?;
                    }
                    self.healthy(listener, tls, &original.dsh_version).await
                }
                .await;
                let message = if restore.is_ok() {
                    self.publish(state);
                    format!(
                        "DSH {} failed to start; restored {}",
                        target, original.dsh_version
                    )
                } else {
                    "DSH update failed; original runtime health check failed".into()
                };
                if let Some(id) = &request.job {
                    update::fail_job_if_current(state, id, &message)?;
                }
                restore.context("could not restore the original DSH")?;
                restore_config
                    .context("original DSH is running but its selection could not be restored")?;
                Err(error).context(message)
            }
        };
        let _ = fs::remove_file(journal);
        outcome
    }
}
