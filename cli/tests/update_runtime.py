"""End-to-end checks for `dshctl dsh update` using a fake npm and a fake DSH.

The fake DSH prints the same startup line as the real one and answers the
gateway bootstrap, so the real supervisor/proxy/control code is exercised
without touching any installed DSH or live service.
"""

import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

DSHCTL = Path(sys.argv[1] if len(sys.argv) > 1 else "cli/target/debug/dshctl").resolve()

FAKE_DSH = r'''#!/usr/bin/env python3
import http.server, os, socketserver, sys
VERSION = "__VERSION__"
if "--version" in sys.argv:
    print("0.0.1" if VERSION == "0.8.0" and "runtime-switch.json" in
          os.listdir(os.environ["FAKE_STATE"]) else VERSION); sys.exit(0)
if os.environ.get("FAKE_DSH_FAIL_VERSION") == VERSION:
    print("boom: cannot start " + VERSION, file=sys.stderr); sys.exit(3)
port_arg = sys.argv[sys.argv.index("--port") + 1] if "--port" in sys.argv else "0"
class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/?token="):
            self.send_response(303)
            self.send_header("Set-Cookie", "dsh-auth-fixture=ok; Path=/")
            self.send_header("Location", "/")
            self.end_headers()
        else:
            body = ("<html><body>fake dsh " + VERSION + "</body></html>").encode()
            self.send_response(503 if VERSION == "0.7.0" else 200)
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
if [ "$1" = "view" ]; then echo "${FAKE_NPM_LATEST:-0.2.0}"; exit 0; fi
if [ "$1" = "install" ]; then
  if [ -n "$STAGE_GATE" ]; then
    touch "$STAGE_GATE"
    while [ ! -e "$STAGE_GATE.go" ]; do sleep 0.05; done
  fi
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


def main():
    root = Path(tempfile.mkdtemp(prefix="dsh-update-e2e-"))
    bin_dir = root / "bin"
    bin_dir.mkdir()
    state = root / "ctl"
    template = root / "fake-dsh.py"
    template.write_text(FAKE_DSH)
    (bin_dir / "dsh").write_text(FAKE_DSH.replace("__VERSION__", "0.1.0"))
    os.chmod(bin_dir / "dsh", 0o755)
    (bin_dir / "npm").write_text(FAKE_NPM)
    os.chmod(bin_dir / "npm", 0o755)
    env = dict(os.environ)
    env["PATH"] = str(bin_dir) + os.pathsep + env.get("PATH", "")
    env["FAKE_STATE"] = str(state)
    env["FAKE_DSH_TEMPLATE"] = str(template)
    env["FAKE_NPM_LATEST"] = "0.2.0"
    # The stable supervisor launches both the candidate and the rollback.
    env["FAKE_DSH_FAIL_VERSION"] = "0.9.0"
    env.pop("DSHCTL_LISTEN", None)
    env.pop("DSHCTL_PUBLIC_URL", None)
    env.pop("DSHCTL_DSH_BIN", None)
    env.pop("DSHCTL_STATE_DIR", None)

    def run(*args, check=True, extra_env=None):
        e = dict(env)
        if extra_env:
            e.update(extra_env)
        result = subprocess.run(
            [str(DSHCTL), "--state-dir", str(state), *args],
            env=e, capture_output=True, text=True, timeout=120,
        )
        if check and result.returncode:
            raise RuntimeError(f"{args}: {result.stderr.strip()}")
        return result

    def status():
        return json.loads(run("status", "--json").stdout)

    def active():
        return json.loads((state / "runtime.json").read_text())

    try:
        first = json.loads(run("start", "--listen", free_listener()).stdout)
        assert first["dsh_version"] == "0.1.0", first
        listen = first["listen"]

        report = json.loads(run("dsh", "update", "0.2.0", "--json").stdout)
        assert report == {"updated": True, "previous": "0.1.0", "version": "0.2.0", "restarted": True}, report
        after = status()
        assert after["dsh_version"] == "0.2.0", after
        assert after["listen"] == listen, after
        assert active()["version"] == "0.2.0"
        assert (state / "runtimes" / "0.2.0" / "node_modules" / ".bin" / "dsh").is_file()
        assert run("dsh", "version").stdout.strip() == "0.2.0"

        again = json.loads(run("dsh", "update", "0.2.0", "--json").stdout)
        assert again["updated"] is False and again["version"] == "0.2.0", again

        # Default target comes from `npm view ... version`.
        latest = json.loads(run("dsh", "update", "--json").stdout)
        assert latest["updated"] is False, latest

        # A version that installs fine but fails to boot must roll back to 0.2.0.
        failed = run("dsh", "update", "0.9.0", "--json", check=False)
        assert failed.returncode != 0, failed
        assert "restored" in failed.stderr, failed.stderr
        rolled = status()
        assert rolled["dsh_version"] == "0.2.0", rolled
        assert active()["version"] == "0.2.0", active()

        # A different launch-time version or a broken authenticated root
        # must never be reported as successfully updated.
        for target in ("0.8.0", "0.7.0"):
            failed = run("dsh", "update", target, "--json", check=False)
            assert failed.returncode and "restored" in failed.stderr
            assert status()["dsh_version"] == "0.2.0"
            assert active()["version"] == "0.2.0"
            assert status()["listen"] == listen

        # A replacement instance (even with identical version and listen
        # address) must not be stopped by a stale local CLI update.
        gate = root / "stage.gate"
        proc = subprocess.Popen([str(DSHCTL), "--state-dir", str(state), "dsh", "update", "0.4.0"],
                                env={**env, "STAGE_GATE": str(gate)}, stderr=subprocess.PIPE)
        try:
            deadline = time.monotonic() + 10
            while not gate.exists() and time.monotonic() < deadline:
                time.sleep(0.05)
            assert gate.exists()
            run("stop")
            replacement = json.loads(run("start").stdout)
        finally:
            (root / "stage.gate.go").touch()
        _, err = proc.communicate(timeout=15)
        assert proc.returncode and b"gateway changed" in err
        assert status() == replacement
        assert active()["version"] == "0.2.0"

        # Per-version install keeps requiring a stopped service.
        while_running = run("dsh", "install", "0.2.0", check=False)
        assert while_running.returncode != 0
        assert "stop the service" in while_running.stderr.lower(), while_running.stderr

        run("stop")
        installed = run("dsh", "install", "0.2.0")
        assert installed.stdout.strip() == "0.2.0"
        restarted = json.loads(run("start").stdout)
        assert restarted["dsh_version"] == "0.2.0"
        assert restarted["listen"] == listen
        assert run("dsh", "version").stdout.strip() == "0.2.0"

        print("dsh update e2e OK:", json.dumps(report))
    finally:
        run("stop", check=False)
        shutil.rmtree(root, ignore_errors=True)


if __name__ == "__main__":
    main()
