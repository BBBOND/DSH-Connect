//! 镜像管理模式的进程级回归：不需要 Docker 也能验证 CLI 的策略边界。
//!
//! 每个用例通过 `DSHCTL_CONTAINER_MODE=1` 启动真实可执行文件，并用隔离的
//! `DSHCTL_CONTAINER_DSH_ROOT` 放置假 DSH / 假 npm。发行镜像在编译期打开
//! `container` feature，始终使用 `/opt/dsh`。

use std::{
    fs,
    io::{Read, Write},
    net::{TcpListener, TcpStream},
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    process::{Child, Command, Stdio},
    thread,
    time::{Duration, Instant},
};

const FAKE_DSH: &str = r#"#!/usr/bin/env python3
import http.server, os, socketserver, sys, time

VERSION = os.environ.get("FAKE_DSH_VERSION", "0.3.0-rc.4")
if "--version" in sys.argv:
    print(VERSION)
    sys.exit(0)

port_arg = sys.argv[sys.argv.index("--port") + 1] if "--port" in sys.argv else "0"

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/?token="):
            self.send_response(303)
            self.send_header("Set-Cookie", "dsh-auth-fixture=session; Path=/")
            self.send_header("Location", "/")
            self.send_header("Content-Length", "0")
            self.end_headers()
        else:
            delay_ms = os.environ.get("FAKE_DSH_HOME_DELAY_MS")
            if delay_ms:
                time.sleep(float(delay_ms) / 1000.0)
            body = ("<html><body>fake dsh " + VERSION + "</body></html>").encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
    def log_message(self, *args):
        pass

class Server(socketserver.TCPServer):
    allow_reuse_address = True

server = Server(("127.0.0.1", int(port_arg)), Handler)
print("dsh web: http://127.0.0.1:%d/?token=fixture" % server.server_address[1], flush=True)
try:
    server.serve_forever()
except KeyboardInterrupt:
    pass
"#;

const FAKE_NPM: &str = r#"#!/bin/sh
if [ -n "$FAKE_NPM_MARKER" ]; then
  echo "$@" >> "$FAKE_NPM_MARKER"
fi
exit 1
"#;

fn dshctl() -> PathBuf {
    PathBuf::from(env!("CARGO_BIN_EXE_dshctl"))
}

fn temp_dir(prefix: &str) -> PathBuf {
    let dir = tempfile::Builder::new()
        .prefix(prefix)
        .tempdir()
        .unwrap()
        .keep();
    fs::set_permissions(&dir, fs::Permissions::from_mode(0o700)).unwrap();
    dir
}

fn write_script(path: &Path, body: &str) {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).unwrap();
    }
    fs::write(path, body).unwrap();
    fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
}

fn write_state_dir(path: &Path) {
    fs::create_dir(path).unwrap();
    fs::set_permissions(path, fs::Permissions::from_mode(0o700)).unwrap();
}

struct Fixture {
    root: PathBuf,
    state: PathBuf,
    runtime_root: PathBuf,
    bin_dir: PathBuf,
    marker: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let temp = tempfile::Builder::new().prefix("dshc-").tempdir().unwrap();
        let root = temp.keep();
        let state = root.join("state");
        let runtime_root = root.join("opt-dsh");
        let bin_dir = root.join("bin");
        write_script(&runtime_root.join("bin/dsh"), FAKE_DSH);
        write_script(&bin_dir.join("npm"), FAKE_NPM);
        // 状态卷里遗留一个宿主运行时选择；镜像模式必须忽略它。
        write_state_dir(&state);
        write_script(
            &root.join("host-dsh"),
            &FAKE_DSH.replace("0.3.0-rc.4", "9.9.9"),
        );
        fs::write(
            state.join("runtime.json"),
            format!(
                "{{\"version\":\"9.9.9\",\"binary\":\"{}\"}}",
                root.join("host-dsh").display()
            ),
        )
        .unwrap();
        let marker = root.join("npm-called");
        Self {
            root,
            state,
            runtime_root,
            bin_dir,
            marker,
        }
    }

    fn command(&self, args: &[&str]) -> Command {
        let mut command = Command::new(dshctl());
        command
            .args(["--state-dir", self.state.to_str().unwrap()])
            .args(args)
            .env("DSHCTL_CONTAINER_MODE", "1")
            .env("DSHCTL_CONTAINER_DSH_ROOT", &self.runtime_root)
            .env("FAKE_NPM_MARKER", &self.marker)
            .env(
                "PATH",
                format!(
                    "{}:{}",
                    self.bin_dir.display(),
                    std::env::var("PATH").unwrap_or_default()
                ),
            )
            .env_remove("DSHCTL_DSH_BIN")
            .env_remove("DSHCTL_LISTEN")
            .env_remove("DSHCTL_PUBLIC_URL")
            .env_remove("DSHCTL_STATE_DIR");
        command
    }

    fn run(&self, args: &[&str]) -> std::process::Output {
        self.command(args).output().unwrap()
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.root);
    }
}

fn free_port() -> u16 {
    TcpListener::bind(("127.0.0.1", 0))
        .unwrap()
        .local_addr()
        .unwrap()
        .port()
}

fn http(port: u16, method: &str, path: &str, headers: &[(&str, &str)], body: &str) -> (u16, Vec<(String, String)>, String) {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
    stream
        .set_read_timeout(Some(Duration::from_secs(5)))
        .unwrap();
    let mut request = format!("{method} {path} HTTP/1.1\r\n");
    if !headers.iter().any(|(name, _)| name.eq_ignore_ascii_case("host")) {
        request.push_str(&format!("Host: 127.0.0.1:{port}\r\n"));
    }
    request.push_str("Connection: close\r\n");
    for (name, value) in headers {
        request.push_str(&format!("{name}: {value}\r\n"));
    }
    if !body.is_empty() {
        request.push_str(&format!("Content-Length: {}\r\n", body.len()));
    }
    request.push_str("\r\n");
    request.push_str(body);
    stream.write_all(request.as_bytes()).unwrap();
    let mut response = String::new();
    stream.read_to_string(&mut response).unwrap();
    let mut lines = response.split("\r\n");
    let status = lines
        .next()
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|code| code.parse().ok())
        .unwrap_or(0);
    let mut headers_out = Vec::new();
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((name, value)) = line.split_once(':') {
            headers_out.push((name.trim().to_ascii_lowercase(), value.trim().to_owned()));
        }
    }
    let body = response
        .split_once("\r\n\r\n")
        .map(|(_, body)| body.to_owned())
        .unwrap_or_default();
    (status, headers_out, body)
}

fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(key, _)| key == name)
        .map(|(_, value)| value.as_str())
}

fn stop(child: &mut Child) {
    unsafe {
        libc::kill(child.id() as libc::pid_t, libc::SIGTERM);
    }
    let deadline = Instant::now() + Duration::from_secs(8);
    while Instant::now() < deadline {
        if child.try_wait().unwrap().is_some() {
            return;
        }
        thread::sleep(Duration::from_millis(50));
    }
    let _ = child.kill();
    let _ = child.wait();
}

#[test]
fn self_update_is_rejected_before_any_state_or_network_use() {
    let fixture = Fixture::new("container-self-update");
    let missing_state = fixture.root.join("not-created");
    for args in [
        vec!["--state-dir", missing_state.to_str().unwrap(), "self", "update"],
        vec!["--state-dir", missing_state.to_str().unwrap(), "self", "update", "--json"],
        vec!["--state-dir", missing_state.to_str().unwrap(), "self", "update", "--check"],
    ] {
        let mut command = Command::new(dshctl());
        command
            .args(&args)
            .env("DSHCTL_CONTAINER_MODE", "1")
            .env("DSHCTL_CONTAINER_DSH_ROOT", &fixture.runtime_root)
            .env("HTTPS_PROXY", "http://127.0.0.1:9");
        let output = command.output().unwrap();
        assert!(!output.status.success(), "{args:?} should fail");
        let stderr = String::from_utf8_lossy(&output.stderr);
        assert!(stderr.contains("容器镜像"), "{stderr}");
        assert!(!missing_state.exists(), "state must not be created");
    }
}

#[test]
fn runtime_changes_and_daemon_commands_are_rejected_without_touching_state() {
    let fixture = Fixture::new("container-runtime");
    let missing_state = fixture.root.join("fresh-state");
    let state = missing_state.to_str().unwrap();
    for args in [
        vec!["--state-dir", state, "dsh", "install", "0.4.0"],
        vec!["--state-dir", state, "dsh", "update"],
        vec!["--state-dir", state, "dsh", "update", "0.4.0", "--json"],
        vec!["--state-dir", state, "dsh", "update-worker", "id", "0.4.0", "--instance", "x"],
        vec!["--state-dir", state, "start"],
        vec!["--state-dir", state, "stop"],
    ] {
        let mut command = Command::new(dshctl());
        command
            .args(&args)
            .env("DSHCTL_CONTAINER_MODE", "1")
            .env("DSHCTL_CONTAINER_DSH_ROOT", &fixture.runtime_root)
            .env("FAKE_NPM_MARKER", &fixture.marker);
        let output = command.output().unwrap();
        assert!(!output.status.success(), "{args:?} should fail");
        let stderr = String::from_utf8_lossy(&output.stderr);
        assert!(stderr.contains("容器镜像"), "{stderr}");
        assert!(!missing_state.exists(), "state must not be created for {args:?}");
        assert!(!fixture.marker.exists(), "npm must not run for {args:?}");
    }
}

#[test]
fn container_runtime_ignores_saved_host_runtime_and_reports_fixed_version() {
    let fixture = Fixture::new("container-version");
    let output = fixture.run(&["dsh", "version"]);
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    assert_eq!(String::from_utf8_lossy(&output.stdout).trim(), "0.3.0-rc.4");
    // 旧的 runtime.json 保留作诊断，不被改写或删除。
    assert!(fixture.state.join("runtime.json").is_file());

    // 只有镜像内路径可作为显式覆盖。
    let bad = fixture.run(&["--dsh-bin", "/usr/local/bin/dsh", "dsh", "version"]);
    assert!(!bad.status.success());
    assert!(String::from_utf8_lossy(&bad.stderr).contains("只允许"));
    let allowed = fixture.run(&[
        "--dsh-bin",
        fixture.runtime_root.join("bin/dsh").to_str().unwrap(),
        "dsh",
        "version",
    ]);
    assert!(allowed.status.success());
}

#[test]
fn container_gateway_reports_image_managed_updates_without_npm_checks() {
    let fixture = Fixture::new("container-gateway");
    // 卷里残留旧任务与可用更新缓存；镜像模式仍不提供更新，也不覆盖旧记录。
    let old_job = r#"{"id":"update-old","state":"staging","target":"0.4.0","previous":"0.3.0-rc.4","updated":false,"restarted":false,"error":null,"startedAt":1,"finishedAt":null}"#;
    let old_status = r#"{"protocol":1,"current":"0.3.0-rc.4","channel":"rc","latest":"0.4.0","updateAvailable":true,"checkedAt":1}"#;
    fs::write(fixture.state.join("update-job.json"), old_job).unwrap();
    fs::write(fixture.state.join("update-status.json"), old_status).unwrap();
    // 宿主导入的旧外部地址必须被容器模式忽略，只保留显式 DSHCTL_PUBLIC_URL。
    fs::write(
        fixture.state.join("gateway-address.json"),
        "\"http://192.168.50.9:8048/\"",
    )
    .unwrap();

    let token = fixture.run(&["token", "create", "fixture", "--raw", "--json"]);
    assert!(token.status.success(), "{}", String::from_utf8_lossy(&token.stderr));
    let token: serde_json::Value = serde_json::from_slice(&token.stdout).unwrap();
    let token = token["token"].as_str().unwrap().to_owned();

    let port = free_port();
    let listen = format!("127.0.0.1:{port}");
    let public = format!("http://127.0.0.1:{port}/");
    let mut child = fixture
        .command(&[
            "serve",
            "--listen",
            &listen,
            "--public-url",
            &public,
        ])
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();

    // 等待控制套接字可用。
    let deadline = Instant::now() + Duration::from_secs(15);
    let mut running = false;
    while Instant::now() < deadline {
        if let Some(status) = child.try_wait().unwrap() {
            let mut stderr = String::new();
            child.stderr.take().unwrap().read_to_string(&mut stderr).unwrap();
            panic!("gateway exited early ({status}): {stderr}");
        }
        let status = fixture.run(&["status", "--json"]);
        if status.status.success() {
            if let Ok(value) = serde_json::from_slice::<serde_json::Value>(&status.stdout)
                && !value.is_null()
            {
                running = true;
                break;
            }
        }
        thread::sleep(Duration::from_millis(100));
    }
    assert!(running, "gateway did not become reachable");

    let status = fixture.run(&["status", "--json"]);
    let service: serde_json::Value = serde_json::from_slice(&status.stdout).unwrap();
    assert_eq!(service["dsh_version"], "0.3.0-rc.4");
    assert_eq!(service["urls"], serde_json::json!([public]));

    let health = fixture.run(&["health"]);
    assert!(health.status.success(), "{}", String::from_utf8_lossy(&health.stderr));
    assert_eq!(String::from_utf8_lossy(&health.stdout).trim(), "ok");

    // 更新接口：有效 Bearer → v1 契约 + 镜像管理提示，旧任务不暴露。
    let auth = format!("Bearer {token}");
    let (code, _, body) = http(
        port,
        "GET",
        "/__dshctl/v1/dsh/update",
        &[("Authorization", &auth)],
        "",
    );
    assert_eq!(code, 200, "{body}");
    let view: serde_json::Value = serde_json::from_str(&body).unwrap();
    assert_eq!(view["protocol"], 1);
    assert_eq!(view["supported"], false);
    assert_eq!(view["updateAvailable"], false);
    assert!(view["job"].is_null(), "{body}");
    assert!(view["reason"].as_str().unwrap().contains("container image"), "{body}");

    // 未授权仍经过原有 Bearer 校验；错误 Host 被拒绝。
    let (code, _, _) = http(port, "GET", "/__dshctl/v1/dsh/update", &[], "");
    assert_eq!(code, 401);
    let (code, _, _) = http(
        port,
        "GET",
        "/__dshctl/v1/dsh/update",
        &[("Authorization", &auth), ("Host", "evil.example")],
        "",
    );
    assert_eq!(code, 403, "unexpected status {code}");

    // 合法 POST 明确拒绝且不写入新任务。
    let (code, _, body) = http(
        port,
        "POST",
        "/__dshctl/v1/dsh/update",
        &[("Authorization", &auth), ("Content-Type", "application/json")],
        "{}",
    );
    assert_eq!(code, 400, "{body}");
    let reply: serde_json::Value = serde_json::from_str(&body).unwrap();
    assert_eq!(reply["accepted"], false);
    assert_eq!(reply["reason"], "unsupported");
    assert_eq!(
        fs::read_to_string(fixture.state.join("update-job.json")).unwrap(),
        old_job
    );
    assert_eq!(
        fs::read_to_string(fixture.state.join("update-status.json")).unwrap(),
        old_status
    );

    // 普通代理路径仍可用：签发启动链接后登录并读取首页。
    let created = fixture.run(&["token", "create", "browser", "--json"]);
    assert!(created.status.success(), "{}", String::from_utf8_lossy(&created.stderr));
    let created: serde_json::Value = serde_json::from_slice(&created.stdout).unwrap();
    let launch = created["url"].as_str().unwrap();
    let path = launch
        .split_once("://")
        .and_then(|(_, rest)| rest.find('/').map(|index| &rest[index..]))
        .expect("launch path");
    let (code, headers, body) = http(port, "GET", path, &[], "");
    assert_eq!(code, 303, "{body}");
    let cookie = header(&headers, "set-cookie").expect("login cookie").to_owned();
    let cookie = cookie.split(';').next().unwrap().to_owned();
    let (code, _, body) = http(port, "GET", "/", &[("Cookie", &cookie)], "");
    assert_eq!(code, 200, "{body}");
    assert!(body.contains("fake dsh"), "{body}");

    // 周期 npm 检查在镜像模式下不启动。
    thread::sleep(Duration::from_millis(400));
    assert!(!fixture.marker.exists(), "npm must not be queried in container mode");

    stop(&mut child);
    assert!(fixture.state.join("control.sock").exists() == false, "control socket should be removed after stop");
    let stopped = fixture.run(&["health"]);
    assert!(!stopped.status.success(), "health must fail when the gateway is stopped");
}

#[test]
fn health_probe_waits_for_delayed_upstream_without_blocking_accept_loop() {
    let fixture = Fixture::new("container-health-delay");
    let port = free_port();
    let listen = format!("127.0.0.1:{port}");
    let public = format!("http://127.0.0.1:{port}/");
    let mut child = fixture
        .command(&["serve", "--listen", &listen, "--public-url", &public])
        .env("FAKE_DSH_HOME_DELAY_MS", "1500")
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();

    let deadline = Instant::now() + Duration::from_secs(15);
    let mut running = false;
    while Instant::now() < deadline {
        if let Some(status) = child.try_wait().unwrap() {
            let mut stderr = String::new();
            child.stderr.take().unwrap().read_to_string(&mut stderr).unwrap();
            panic!("gateway exited early ({status}): {stderr}");
        }
        let status = fixture.run(&["status", "--json"]);
        if status.status.success()
            && let Ok(value) = serde_json::from_slice::<serde_json::Value>(&status.stdout)
            && !value.is_null()
        {
            running = true;
            break;
        }
        thread::sleep(Duration::from_millis(100));
    }
    assert!(running, "gateway did not become reachable");

    // 上游首页延迟 1.5s：health 必须等它完成（旧的 1s 控制超时会误报），
    // 同时 supervisor 的 accept 循环在 health 等待期间仍能立即服务其他请求。
    let dshctl_bin = dshctl();
    let state = fixture.state.clone();
    let runtime_root = fixture.runtime_root.clone();
    let bin_dir = fixture.bin_dir.clone();
    let marker = fixture.marker.clone();
    let started = Instant::now();
    let health = thread::spawn(move || {
        let mut command = Command::new(dshctl_bin);
        command
            .args(["--state-dir", state.to_str().unwrap(), "health"])
            .env("DSHCTL_CONTAINER_MODE", "1")
            .env("DSHCTL_CONTAINER_DSH_ROOT", &runtime_root)
            .env("FAKE_NPM_MARKER", &marker)
            .env(
                "PATH",
                format!(
                    "{}:{}",
                    bin_dir.display(),
                    std::env::var("PATH").unwrap_or_default()
                ),
            )
            .env_remove("DSHCTL_DSH_BIN")
            .env_remove("DSHCTL_LISTEN")
            .env_remove("DSHCTL_PUBLIC_URL")
            .env_remove("DSHCTL_STATE_DIR");
        command.output().unwrap()
    });
    thread::sleep(Duration::from_millis(300));
    let concurrent_started = Instant::now();
    let (code, _, _) = http(port, "GET", "/__dshctl/v1/dsh/update", &[], "");
    let concurrent_elapsed = concurrent_started.elapsed();
    let output = health.join().unwrap();
    let health_elapsed = started.elapsed();
    assert_eq!(code, 401);
    assert!(
        output.status.success(),
        "health should wait for the delayed upstream: {}",
        String::from_utf8_lossy(&output.stderr)
    );
    assert_eq!(String::from_utf8_lossy(&output.stdout).trim(), "ok");
    assert!(
        health_elapsed >= Duration::from_millis(1200),
        "health returned too early to have checked the delayed upstream: {health_elapsed:?}"
    );
    assert!(
        concurrent_elapsed < Duration::from_millis(700),
        "supervisor accept loop was blocked during health probe: {concurrent_elapsed:?}"
    );
    stop(&mut child);
}