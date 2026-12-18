"""End-to-end checks for the gateway's remote DSH update API.

Uses an isolated state directory, a fake npm that can pause an install, and a
fake DSH that can deliberately fail to start one version. The real gateway,
worker, supervisor, lock, restart, and rollback code all run.
"""

import fcntl
import http.client
import json
import os
import shutil
import signal
import socket
import stat
import subprocess
import sys
import tempfile
import time
import urllib.parse
from pathlib import Path

DSHCTL = Path(sys.argv[1] if len(sys.argv) > 1 else "cli/target/debug/dshctl").resolve()

CONTROL_PATH = "/__dshctl/v1/dsh/update"

FAKE_DSH = r'''#!/usr/bin/env python3
import http.server, os, socketserver, sys, time
VERSION = "__VERSION__"
if "--version" in sys.argv:
    print(VERSION); sys.exit(0)
gate = os.environ.get("FAKE_START_GATE")
if gate and os.environ.get("FAKE_GATE_VERSION") == VERSION:
    open(gate + ".entered", "w").close()
    for _ in range(400):
        if os.path.exists(gate + ".release"):
            break
        time.sleep(0.05)
    else:
        sys.exit(4)
if os.environ.get("FAKE_DSH_FAIL_VERSION") == VERSION:
    print("boom: cannot start " + VERSION, file=sys.stderr); sys.exit(3)
delay = os.environ.get("FAKE_DSH_DELAY")
if delay:
    time.sleep(float(delay))
port_arg = sys.argv[sys.argv.index("--port") + 1] if "--port" in sys.argv else "0"
class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/?token="):
            self.send_response(303)
            self.send_header("Set-Cookie", "dsh-auth-test=fixture; Path=/")
            self.send_header("Location", "/")
            self.send_header("Content-Length", "0")
            self.end_headers()
        else:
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
srv = Server(("127.0.0.1", int(port_arg)), Handler)
port = srv.server_address[1]
print("dsh web: http://127.0.0.1:%d/?token=fixture" % port, flush=True)
try:
    srv.serve_forever()
except KeyboardInterrupt:
    pass
'''

FAKE_NPM = r'''#!/bin/bash
set -e
if [ "$1" = "view" ]; then
  if [ "$3" = "versions" ]; then
    cat "$FAKE_NPM_VERSIONS_FILE"
    exit 0
  fi
  echo "${FAKE_NPM_LATEST:-0.1.0}"
  exit 0
fi
if [ "$1" = "install" ]; then
  echo "$PPID" > "$FAKE_WORKER_PID"
  shift
  prefix=""; pkg=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --prefix) prefix="$2"; shift 2;;
      --no-audit|--no-fund) shift;;
      *) pkg="$1"; shift;;
    esac
  done
  version="${pkg##*@}"
  if [ -n "$FAKE_NPM_GATE_STARTED" ] && [ -n "$FAKE_NPM_GATE_RELEASE" ]; then
    : > "$FAKE_NPM_GATE_STARTED"
    while [ ! -e "$FAKE_NPM_GATE_RELEASE" ]; do sleep 0.05; done
  fi
  mkdir -p "$prefix/node_modules/.bin"
  sed "s/__VERSION__/$version/g" "$FAKE_DSH_TEMPLATE" > "$prefix/node_modules/.bin/dsh"
  chmod +x "$prefix/node_modules/.bin/dsh"
  exit 0
fi
echo "fake npm: unsupported args: $*" >&2; exit 1
'''


def free_listener():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return f"127.0.0.1:{listener.getsockname()[1]}"


def file_mode(path):
    return stat.S_IMODE(os.stat(path).st_mode)


def main():
    root = Path(tempfile.mkdtemp(prefix="dsh-update-gateway-e2e-"))
    bin_dir = root / "bin"
    bin_dir.mkdir()
    state = root / "ctl"
    template = root / "fake-dsh.py"
    template.write_text(FAKE_DSH)
    (bin_dir / "dsh").write_text(FAKE_DSH.replace("__VERSION__", "0.3.0-rc.3"))
    os.chmod(bin_dir / "dsh", 0o755)
    (bin_dir / "npm").write_text(FAKE_NPM)
    os.chmod(bin_dir / "npm", 0o755)
    versions_file = root / "versions.json"
    gate_started = root / "gate.started"
    gate_release = root / "gate.release"

    env = dict(os.environ)
    for name in (
        "DSHCTL_STATE_DIR",
        "DSHCTL_DSH_BIN",
        "DSHCTL_LISTEN",
        "DSHCTL_PUBLIC_URL",
    ):
        env.pop(name, None)
    env["PATH"] = str(bin_dir) + os.pathsep + env.get("PATH", "")
    env["FAKE_DSH_TEMPLATE"] = str(template)
    env["FAKE_NPM_VERSIONS_FILE"] = str(versions_file)
    env["FAKE_NPM_GATE_STARTED"] = str(gate_started)
    env["FAKE_NPM_GATE_RELEASE"] = str(gate_release)
    env["FAKE_DSH_DELAY"] = "0.5"
    env["FAKE_WORKER_PID"] = str(root / "worker.pid")
    env["FAKE_START_GATE"] = str(root / "candidate")
    env["FAKE_GATE_VERSION"] = "0.3.0-rc.4"

    def run(*args, check=True, extra_env=None, timeout=120):
        e = dict(env)
        if extra_env:
            e.update(extra_env)
        result = subprocess.run(
            [str(DSHCTL), "--state-dir", str(state), *args],
            env=e,
            capture_output=True,
            text=True,
            timeout=timeout,
        )
        if check and result.returncode:
            raise RuntimeError(f"{args}: {result.stderr.strip()}")
        return result

    def status():
        output = run("status", "--json", check=False)
        if output.returncode:
            return None
        return json.loads(output.stdout)

    def stopped():
        return status() is None

    def stop():
        deadline = time.time() + 15
        while time.time() < deadline:
            run("stop", check=False)
            if stopped():
                return
            time.sleep(0.1)
        raise RuntimeError("gateway did not stop")

    def start(extra_env=None):
        run("start", extra_env=extra_env)

    def request(method, path, headers=(), body=None, timeout=5):
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
        try:
            conn.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
            present = {name.lower() for name, _ in headers}
            if "host" not in present:
                conn.putheader("Host", authority)
            for name, value in headers:
                conn.putheader(name, value)
            data = body
            if data is not None:
                if "content-length" not in present:
                    conn.putheader("Content-Length", str(len(data)))
                conn.endheaders(data)
            else:
                conn.endheaders()
            response = conn.getresponse()
            raw = response.read()
            response_headers = {
                name.lower(): value for name, value in response.getheaders()
            }
            return response.status, response_headers, raw
        finally:
            conn.close()

    def bearer(token):
        return [("Authorization", f"Bearer {token}")]

    def assert_control_headers(headers):
        assert headers.get("content-type", "").split(";")[0] == "application/json", headers
        assert headers.get("cache-control") == "private, no-store", headers
        assert headers.get("referrer-policy") == "no-referrer", headers

    def get_update(token, timeout=5):
        return request("GET", CONTROL_PATH, bearer(token), timeout=timeout)

    def get_ok(token):
        code, headers, raw = get_update(token)
        assert code == 200, (code, raw)
        assert_control_headers(headers)
        return json.loads(raw)

    def post_update(token, body=b""):
        return request("POST", CONTROL_PATH, bearer(token), body=body)

    def wait_update(predicate, token, timeout=30, description="update state"):
        deadline = time.time() + timeout
        last = None
        while time.time() < deadline:
            try:
                code, headers, raw = get_update(token, timeout=2)
                if code == 200:
                    assert_control_headers(headers)
                    last = json.loads(raw)
                    if predicate(last):
                        return last
            except (OSError, http.client.HTTPException, json.JSONDecodeError) as error:
                last = error
            time.sleep(0.1)
        raise AssertionError(f"timed out waiting for {description}: {last!r}")

    def new_token(label):
        output = json.loads(run("token", "create", label, "--raw", "--json").stdout)
        return output

    def assert_no_secrets(text, secrets):
        lowered = text.lower()
        for secret in secrets:
            assert secret and secret not in text, f"leaked {secret!r}"
        for marker in ("http://", "https://"):
            assert marker not in lowered, f"leaked URL in {text[:200]!r}"

    def kill_worker_during_restart(job, block_selection=False):
        entered = root / "candidate.entered"
        release = root / "candidate.release"
        try:
            deadline = time.monotonic() + 15
            while not entered.exists() and time.monotonic() < deadline:
                time.sleep(0.02)
            assert entered.exists(), "candidate not launched"
            assert json.loads(job_path.read_text())["state"] == "switching"
            journal = state / "runtime-switch.json"
            assert file_mode(journal) == 0o600
            txn = json.loads(journal.read_text())
            assert txn["request"]["job"] == job["id"]
            assert txn["previousService"]["listen"] == authority
            assert txn["options"]["listen"] == authority
            assert txn["previousBinary"]
            assert primary not in journal.read_text()
            pid = int((root / "worker.pid").read_text())
            # Only signal our own fixture worker, even if a pid was reused.
            args = subprocess.check_output(["ps", "-p", str(pid), "-o", "command="], text=True)
            assert str(state) in args and "update-worker" in args and job["id"] in args
            os.kill(pid, signal.SIGKILL)
            assert run("stop", check=False).returncode != 0
            assert run("start", check=False).returncode != 0
            if block_selection:
                selection = state / "runtime.json"
                selection.rename(state / "saved-selection")
                selection.mkdir()
        finally:
            release.touch()

    job_path = state / "update-job.json"
    status_path = state / "update-status.json"
    primary = ""
    cookie_pair = ""
    try:
        # ----- 1. First check fails: defaults are null/false, no update. -----
        versions_file.write_text("not-json")
        listen = free_listener()
        first = json.loads(
            run("start", "--listen", listen, extra_env=env).stdout
        )
        assert first["dsh_version"] == "0.3.0-rc.3", first
        port = int(first["listen"].rsplit(":", 1)[1])
        authority = first["listen"]

        primary = new_token("e2e primary")["token"]
        revoked = new_token("e2e revoked")
        run("token", "revoke", revoked["id"])

        code, headers, raw = request(
            "GET", "/?token=" + urllib.parse.quote(primary), timeout=5
        )
        assert code == 303, (code, raw)
        cookie_pair = headers["set-cookie"].split(";", 1)[0]
        assert cookie_pair.startswith("dshctl_session="), cookie_pair

        time.sleep(0.8)
        initial = get_ok(primary)
        assert set(initial) == {
            "protocol",
            "supported",
            "current",
            "channel",
            "latest",
            "updateAvailable",
            "checkedAt",
            "job",
        }, initial
        assert initial["protocol"] == 1
        assert initial["supported"] is True
        assert initial["current"] == "0.3.0-rc.3"
        assert initial["channel"] == "rc"
        assert initial["latest"] is None
        assert initial["updateAvailable"] is False
        assert initial["checkedAt"] is None
        assert initial["job"] is None
        assert file_mode(status_path) == 0o600
        status_text = status_path.read_text()
        saved_status = json.loads(status_text)
        assert saved_status["latest"] is None
        assert saved_status["checkedAt"] is None
        assert saved_status["protocol"] == 1
        assert not job_path.exists()
        assert_no_secrets(status_text, [primary, cookie_pair])

        # ----- 2. A successful check picks only the current channel. -----
        stop()
        versions_file.write_text(
            json.dumps(
                [
                    "0.2.2",
                    "0.3.0-rc.3",
                    "0.3.0-rc.4",
                    "0.3.0-beta.99",
                    "0.3.0-alpha.9",
                    "0.4.0",
                ]
            )
        )
        start(env)
        available = wait_update(
            lambda d: d.get("checkedAt") is not None, primary, description="first success"
        )
        assert available["latest"] == "0.3.0-rc.4", available
        assert available["updateAvailable"] is True, available
        assert available["channel"] == "rc", available
        assert isinstance(available["checkedAt"], int)
        assert available["job"] is None
        assert_no_secrets(json.dumps(available), [primary, cookie_pair])
        assert file_mode(status_path) == 0o600

        # ----- 3. Bearer-only authentication and Host/Origin checks. -----
        code, headers, raw = request(
            "GET", CONTROL_PATH, [("Cookie", cookie_pair)]
        )
        assert code == 401, (code, raw)
        assert_control_headers(headers)
        assert "job" not in json.loads(raw)

        code, headers, _ = request(
            "GET", CONTROL_PATH, [("Cookie", cookie_pair)] + bearer(primary)
        )
        assert code == 200, code

        for description, headers in [
            ("missing", []),
            ("invalid", bearer("dshctl_invalid")),
            ("revoked", bearer(revoked["token"])),
            ("non-Bearer", [("Authorization", f"Basic {primary}")]),
            ("duplicate", bearer(primary) + bearer(primary)),
        ]:
            code, headers, raw = request("GET", CONTROL_PATH, headers)
            assert code == 401, (description, code, raw)
            assert_control_headers(headers)

        code, headers, raw = request(
            "GET", CONTROL_PATH, [("Host", "evil.example")] + bearer(primary)
        )
        assert code == 403, (code, raw)
        assert_control_headers(headers)
        code, headers, raw = request(
            "GET",
            CONTROL_PATH,
            [("Origin", "http://evil.example")] + bearer(primary),
        )
        assert code == 403, (code, raw)
        assert_control_headers(headers)
        code, headers, raw = request(
            "GET",
            CONTROL_PATH,
            [("Origin", f"http://{authority}")] + bearer(primary),
        )
        assert code == 200, (code, raw)
        code, headers, _ = request("PUT", CONTROL_PATH, bearer(primary))
        assert code == 405, code
        code, headers, _ = request("PUT", CONTROL_PATH, [])
        assert code == 401, code
        code, headers, _ = request("GET", "/__dshctl/v1/unknown", bearer(primary))
        assert code == 404, code
        code, headers, _ = request("GET", "/__dshctl/v1/unknown", [])
        assert code == 401, code

        # Authenticated slow uploads must have a total deadline, not a per-chunk timer.
        slow = http.client.HTTPConnection("127.0.0.1", port, timeout=8)
        try:
            slow.putrequest("POST", CONTROL_PATH)
            slow.putheader("Authorization", "Bearer " + primary)
            slow.putheader("Content-Length", "128")
            slow.endheaders(b"{")
            for _ in range(4):
                time.sleep(1)
                slow.send(b" ")
            response = slow.getresponse()
            assert response.status == 408
            assert json.loads(response.read())["code"] == "body_timeout"
            assert not job_path.exists()
        finally:
            slow.close()

        # ----- 4. POST 202, staging while the old gateway still serves. -----
        code, headers, raw = request(
            "POST",
            CONTROL_PATH,
            bearer(primary) + [("Content-Type", "application/json")],
            body=b'{"version":"0.2.2"}',
        )
        assert code == 202, (code, raw)
        assert_control_headers(headers)
        accepted = json.loads(raw)
        assert accepted["accepted"] is True, accepted
        job = accepted["job"]
        assert job["state"] == "queued", job
        assert job["target"] == "0.3.0-rc.4", job
        assert job["previous"] == "0.3.0-rc.3", job
        assert job["updated"] is False and job["restarted"] is False
        assert job["error"] is None and job["finishedAt"] is None
        assert isinstance(job["startedAt"], int) and isinstance(job["id"], str)
        assert set(job) == {
            "id",
            "state",
            "target",
            "previous",
            "updated",
            "restarted",
            "error",
            "startedAt",
            "finishedAt",
        }, job
        job_id = job["id"]

        deadline = time.time() + 15
        while not gate_started.exists() and time.time() < deadline:
            time.sleep(0.05)
        assert gate_started.exists(), "worker never reached npm install"

        staging = wait_update(
            lambda d: (d.get("job") or {}).get("id") == job_id
            and d["job"]["state"] == "staging",
            primary,
            description="staging",
        )
        assert staging["current"] == "0.3.0-rc.3"
        assert staging["updateAvailable"] is True
        assert file_mode(state / "update-worker.log") == 0o600

        # The old DSH workspace keeps serving during staging.
        code, headers, raw = request("GET", "/", bearer(primary))
        assert code == 200, (code, raw)
        assert "fake dsh 0.3.0-rc.3" in raw.decode(), raw

        # A second POST while the task is live returns 409 and keeps the task.
        code, headers, raw = post_update(primary)
        assert code == 409, (code, raw)
        conflict = json.loads(raw)
        assert conflict["accepted"] is False
        assert conflict["job"]["id"] == job_id
        assert conflict["job"]["state"] == "staging"
        assert conflict["error"]
        assert json.loads(job_path.read_text())["id"] == job_id

        disk_job = json.loads(job_path.read_text())
        assert disk_job["state"] == "staging" and disk_job["id"] == job_id
        assert file_mode(job_path) == 0o600
        job_text = job_path.read_text()
        assert_no_secrets(job_text, [primary, cookie_pair])

        # ----- 5. Release staging, observe switching, new gateway completes. -----
        gate_release.write_text("go")
        kill_worker_during_restart(job)
        saw_switching = False
        deadline = time.time() + 15
        while time.time() < deadline:
            try:
                disk_job = json.loads(job_path.read_text())
            except (FileNotFoundError, json.JSONDecodeError):
                time.sleep(0.02)
                continue
            if disk_job.get("id") == job_id:
                if disk_job.get("state") == "switching":
                    saw_switching = True
                if disk_job.get("state") in ("completed", "failed"):
                    break
            time.sleep(0.02)
        assert saw_switching, "job never reported switching"

        completed = wait_update(
            lambda d: (d.get("job") or {}).get("id") == job_id
            and d["job"]["state"] in ("completed", "failed"),
            primary,
            timeout=60,
            description="restart completion",
        )
        assert completed["job"]["state"] == "completed", completed
        assert completed["current"] == "0.3.0-rc.4", completed
        assert completed["channel"] == "rc"
        assert completed["latest"] == "0.3.0-rc.4"
        assert completed["updateAvailable"] is False
        assert isinstance(completed["checkedAt"], int)
        done_job = completed["job"]
        assert done_job["updated"] is True and done_job["restarted"] is True
        assert done_job["target"] == "0.3.0-rc.4"
        assert done_job["previous"] == "0.3.0-rc.3"
        assert done_job["error"] is None
        assert isinstance(done_job["finishedAt"], int)
        assert_no_secrets(
            json.dumps(completed), [primary, cookie_pair]
        )
        assert json.loads(job_path.read_text()) == done_job
        assert file_mode(job_path) == 0o600
        assert_no_secrets(job_path.read_text(), [primary, cookie_pair])
        current_status = status()
        assert current_status["dsh_version"] == "0.3.0-rc.4", current_status
        assert current_status["listen"] == first["listen"], current_status
        active = json.loads((state / "runtime.json").read_text())
        assert active["version"] == "0.3.0-rc.4", active

        # ----- 6. POST when no update is available returns 200 up_to_date. -----
        code, headers, raw = request(
            "POST", CONTROL_PATH, bearer(primary), body=b"{}"
        )
        assert code == 200, (code, raw)
        assert_control_headers(headers)
        up_to_date = json.loads(raw)
        assert up_to_date == {
            "accepted": False,
            "reason": "up_to_date",
            "current": "0.3.0-rc.4",
            "latest": "0.3.0-rc.4",
        }, up_to_date
        assert json.loads(job_path.read_text())["id"] == job_id

        # ----- 7. A target that installs but fails to boot rolls back. -----
        stop()
        versions_file.write_text(
            json.dumps(
                [
                    "0.3.0-rc.3",
                    "0.3.0-rc.4",
                    "0.3.0-rc.5",
                    "0.4.0",
                ]
            )
        )
        (root / "candidate.entered").unlink()
        (root / "candidate.release").unlink()
        env["FAKE_GATE_VERSION"] = "0.3.0-rc.5"
        start({**env, "FAKE_DSH_FAIL_VERSION": "0.3.0-rc.5"})
        ready = wait_update(
            lambda d: d.get("current") == "0.3.0-rc.4"
            and d.get("latest") == "0.3.0-rc.5"
            and d.get("updateAvailable") is True
            and d.get("job", {}).get("state") == "completed",
            primary,
            description="rc.5 available",
        )
        assert ready["job"]["id"] == job_id

        code, headers, raw = post_update(primary)
        assert code == 202, (code, raw)
        second_job = json.loads(raw)["job"]
        assert second_job["id"] != job_id
        assert second_job["target"] == "0.3.0-rc.5"
        assert second_job["previous"] == "0.3.0-rc.4"
        second_id = second_job["id"]
        kill_worker_during_restart(second_job, block_selection=True)

        failed = wait_update(
            lambda d: (d.get("job") or {}).get("id") == second_id
            and d["job"]["state"] in ("failed", "completed"),
            primary,
            timeout=60,
            description="rollback failure",
        )
        assert failed["job"]["state"] == "failed", failed
        assert failed["current"] == "0.3.0-rc.4", failed
        failed_job = failed["job"]
        assert failed_job["updated"] is False and failed_job["restarted"] is False
        assert failed_job["target"] == "0.3.0-rc.5"
        assert failed_job["previous"] == "0.3.0-rc.4"
        assert "0.3.0-rc.5" in failed_job["error"], failed_job
        assert "restored" in failed_job["error"], failed_job
        assert isinstance(failed_job["finishedAt"], int)
        assert failed["updateAvailable"] is True, failed
        assert failed["latest"] == "0.3.0-rc.5"
        assert status()["dsh_version"] == "0.3.0-rc.4"
        assert request("GET", "/", bearer(primary))[0] == 200
        (state / "runtime.json").rmdir()
        (state / "saved-selection").rename(state / "runtime.json")
        (state / "runtime-switch.json").unlink(missing_ok=True)
        assert json.loads((state / "runtime.json").read_text())["version"] == "0.3.0-rc.4"
        assert_no_secrets(json.dumps(failed), [primary, cookie_pair])
        assert_no_secrets(job_path.read_text(), [primary, cookie_pair])

        # ----- 8. An existing dsh-install.lock makes a new POST return 409. -----
        lock_path = state / "dsh-install.lock"
        with open(lock_path, "a+") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            try:
                code, headers, raw = post_update(primary)
                assert code == 409, (code, raw)
                locked = json.loads(raw)
                assert locked["accepted"] is False
                assert locked["job"] is None, locked
                assert "already running" in locked["error"], locked
                unchanged = json.loads(job_path.read_text())
                assert unchanged["id"] == second_id and unchanged["state"] == "failed"
            finally:
                fcntl.flock(lock, fcntl.LOCK_UN)

        # ----- 9. A failed npm check keeps the last successful cache. -----
        before = get_ok(primary)
        assert before["latest"] == "0.3.0-rc.5"
        assert before["checkedAt"] is not None
        assert before["updateAvailable"] is True
        stop()
        versions_file.write_text("temporarily unavailable")
        start(env)
        time.sleep(1.0)
        after = get_ok(primary)
        assert after["current"] == "0.3.0-rc.4"
        assert after["latest"] == before["latest"], (before, after)
        assert after["checkedAt"] == before["checkedAt"], (before, after)
        assert after["updateAvailable"] == before["updateAvailable"] is True
        assert after["job"]["id"] == second_id
        assert file_mode(status_path) == 0o600

        # ----- 10. A stale non-terminal job is marked failed on startup. -----
        stop()
        versions_file.write_text(
            json.dumps(["0.3.0-rc.4", "0.3.0-rc.5"])
        )
        interrupted_id = "update-interrupted-e2e"
        interrupted_started = int(time.time()) - 30
        interrupted = {
            "id": interrupted_id,
            "state": "staging",
            "target": "0.3.0-rc.5",
            "previous": "0.3.0-rc.4",
            "updated": False,
            "restarted": False,
            "error": None,
            "startedAt": interrupted_started,
            "finishedAt": None,
        }
        job_path.write_text(json.dumps(interrupted))
        os.chmod(job_path, 0o600)
        start(env)
        recovered = wait_update(
            lambda d: (d.get("job") or {}).get("id") == interrupted_id
            and d["job"]["state"] == "failed",
            primary,
            description="interrupted recovery",
        )
        assert recovered["current"] == "0.3.0-rc.4", recovered
        recovered_job = recovered["job"]
        assert recovered_job["updated"] is False
        assert recovered_job["restarted"] is False
        assert recovered_job["target"] == "0.3.0-rc.5"
        assert recovered_job["previous"] == "0.3.0-rc.4"
        assert "interrupted" in recovered_job["error"], recovered_job
        assert "更新进程中断" in recovered_job["error"], recovered_job
        assert isinstance(recovered_job["finishedAt"], int)
        assert recovered_job["finishedAt"] != interrupted_started

        # After recovery the same version can be installed again.
        code, headers, raw = request(
            "POST", CONTROL_PATH, bearer(primary), body=b"{}"
        )
        assert code == 202, (code, raw)
        retry_job = json.loads(raw)["job"]
        assert retry_job["id"] != interrupted_id
        assert retry_job["target"] == "0.3.0-rc.5"
        assert retry_job["previous"] == "0.3.0-rc.4"
        retry_id = retry_job["id"]
        retried = wait_update(
            lambda d: (d.get("job") or {}).get("id") == retry_id
            and d["job"]["state"] in ("failed", "completed"),
            primary,
            timeout=60,
            description="retry completion",
        )
        assert retried["job"]["state"] == "completed", retried
        assert retried["current"] == "0.3.0-rc.5", retried
        assert retried["job"]["updated"] is True
        assert retried["job"]["restarted"] is True
        assert status()["dsh_version"] == "0.3.0-rc.5"
        assert json.loads((state / "runtime.json").read_text())["version"] == "0.3.0-rc.5"

        # ----- 11. Rollback uses the managed binary that is actually running, not runtime.json. -----
        stop()
        versions_file.write_text(
            json.dumps(["0.3.0-rc.4", "0.3.0-rc.5", "0.3.0-rc.6", "0.4.0"])
        )
        explicit_old = (
            state
            / "runtimes"
            / "0.3.0-rc.4"
            / "node_modules"
            / ".bin"
            / "dsh"
        )
        assert explicit_old.is_file()
        start(
            {
                **env,
                "DSHCTL_DSH_BIN": str(explicit_old),
                "FAKE_DSH_FAIL_VERSION": "0.3.0-rc.6",
            }
        )
        explicit_ready = wait_update(
            lambda d: d.get("current") == "0.3.0-rc.4"
            and d.get("latest") == "0.3.0-rc.6"
            and d.get("updateAvailable") is True,
            primary,
            description="explicit managed runtime is ready",
        )
        assert json.loads((state / "runtime.json").read_text())["version"] == "0.3.0-rc.5"
        assert explicit_ready["job"]["state"] == "completed"

        code, headers, raw = post_update(primary)
        assert code == 202, (code, raw)
        explicit_job = json.loads(raw)["job"]
        assert explicit_job["target"] == "0.3.0-rc.6"
        assert explicit_job["previous"] == "0.3.0-rc.4"
        explicit_failed = wait_update(
            lambda d: (d.get("job") or {}).get("id") == explicit_job["id"]
            and d["job"]["state"] in ("failed", "completed"),
            primary,
            timeout=60,
            description="explicit managed runtime rollback",
        )
        assert explicit_failed["job"]["state"] == "failed", explicit_failed
        assert explicit_failed["job"]["previous"] == "0.3.0-rc.4"
        assert "restored 0.3.0-rc.4" in explicit_failed["job"]["error"], explicit_failed
        assert explicit_failed["current"] == "0.3.0-rc.4", explicit_failed
        assert status()["dsh_version"] == "0.3.0-rc.4"
        assert json.loads((state / "runtime.json").read_text())["version"] == "0.3.0-rc.5"

        # Failure to persist the handoff must leave even the original upstream untouched.
        before = status()
        journal = state / "runtime-switch.json"
        journal.mkdir()
        code, _, raw = post_update(primary)
        assert code == 202
        blocked_id = json.loads(raw)["job"]["id"]
        wait_update(lambda d: d["job"]["id"] == blocked_id and d["job"]["state"] == "failed",
                    primary, description="handoff write failed")
        assert before == status()
        journal.rmdir()
        print("remote DSH update gateway e2e OK")
    finally:
        try:
            gate_release.write_text("go")
            deadline = time.time() + 30
            while time.time() < deadline:
                try:
                    job = json.loads(job_path.read_text())
                    if job.get("state") in ("completed", "failed"):
                        break
                except (FileNotFoundError, json.JSONDecodeError):
                    break
                time.sleep(0.1)
        except OSError:
            pass
        for _ in range(3):
            run("stop", check=False)
            time.sleep(0.2)
        shutil.rmtree(root, ignore_errors=True)


if __name__ == "__main__":
    main()
