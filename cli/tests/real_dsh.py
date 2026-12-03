"""Isolated HTTP, HTTPS and reverse-proxy integration tests for an installed DSH Web."""

import base64
import http.client
from ipaddress import IPv4Address
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit

GATEWAY = Path(sys.argv[1] if len(sys.argv) > 1 else "cli/target/debug/dshctl").resolve()


def available_listener(host="127.0.0.1"):
    with socket.socket() as listener:
        listener.bind((host, 0))
        return f"{host}:{listener.getsockname()[1]}"


def gateway_cli(root):
    env = dict(os.environ, DSH_HOME=str(root / "dsh"), DSHCTL_STATE_DIR=str(root / "ctl"))
    env.pop("DSHCTL_LISTEN", None)
    env.pop("DSHCTL_PUBLIC_URL", None)

    def run(*args):
        result = subprocess.run([GATEWAY, *args], env=env, capture_output=True, text=True, timeout=55)
        if result.returncode:
            raise RuntimeError(result.stderr.strip())
        return result.stdout

    return run


def request(base, path, *, tls=None, **headers):
    if tls is None:
        connection = http.client.HTTPConnection(base.hostname, base.port, timeout=8)
    else:
        connection = http.client.HTTPSConnection("localhost", base.port, context=tls, timeout=8)
    try:
        connection.request("GET", path, headers=headers)
        response = connection.getresponse()
        return response.status, response.headers, response.read()
    finally:
        connection.close()


def same_gateway(before, after):
    # The managed DSH upstream may pick a different port on every start.
    assert all(before[field] == after[field] for field in ("listen", "urls", "dsh_version"))


def check(root):
    run = gateway_cli(root)

    def get(path, *, tls=None, **headers):
        return request(base, path, tls=tls, **headers)

    try:
        service = json.loads(run(
            "start", "--listen", available_listener(), "--public-url", "https://dsh.test:8443",
        ))
        base = urlsplit(service["urls"][0])
        assert json.loads(run("status", "--json")) == service
        assert get("/")[0] == 401
        assert get("/", Host="other.test")[0] == 403

        device = json.loads(run("token", "create", "integration-test", "--json"))
        launch = urlsplit(device["url"])
        assert launch.query not in (root / "ctl" / "tokens.json").read_text()
        secret = launch.query.split("=", 1)[1]
        assert secret not in (root / "ctl" / "tokens.json").read_text()
        assert (root / "ctl" / "tokens.json").stat().st_mode & 0o777 == 0o600
        path = f"/?{launch.query}"
        bearer = {"Authorization": f"Bearer {secret}"}
        status, headers, _ = get(path)
        assert status == 303 and headers["Location"] == "./"
        session = headers["Set-Cookie"]
        assert "HttpOnly" in session and secret not in session
        cookie = session.split(";", 1)[0]
        status, headers, page = get("/", Cookie=cookie)
        assert status == 200 and "Set-Cookie" not in headers and b"<html" in page
        assert get("/", **bearer)[0] == 200
        assert get("/", Cookie=cookie, Origin="https://other.test")[0] == 403
        assert get("/connect", Cookie=cookie)[0] == 404

        remote = {"Host": "dsh.test:8443", "Origin": "https://dsh.test:8443"}
        assert get("/", Cookie=cookie, **remote)[0] == 401
        status, headers, _ = get(path, **remote)
        assert status == 303 and "; Secure" in headers["Set-Cookie"]
        remote_cookie = headers["Set-Cookie"].split(";", 1)[0]
        assert get("/", Cookie=remote_cookie, **remote)[0] == 200

        desktop = json.loads(run("token", "desktop", "--json"))
        assert desktop["id"] != device["id"]
        token_store = root / "ctl" / "tokens.json"
        tokens = json.loads(token_store.read_text())
        desktop_record = next(token for token in tokens if token["id"] == desktop["id"])
        assert desktop_record["label"] == "DSH Connect"
        desktop_record["label"] = "DSH Desktop"
        legacy_store = json.dumps(tokens)
        token_store.write_text(legacy_store)
        listed = json.loads(run("token", "list", "--json"))
        assert next(token for token in listed if token["id"] == desktop["id"])["label"] == "DSH Connect"
        assert json.loads(run("token", "desktop", "--json")) == desktop
        assert token_store.read_text() == legacy_store
        desktop_launch = urlsplit(desktop["url"])
        assert desktop_launch.netloc == base.netloc
        desktop_path = f"/?{desktop_launch.query}"
        status, headers, _ = get(desktop_path)
        assert status == 303
        desktop_cookie = headers["Set-Cookie"].split(";", 1)[0]

        run("stop")
        assert json.loads(run("status", "--json")) is None
        same_gateway(service, json.loads(run("start")))
        # Use the saved sessions before exchanging any launch link again.
        status, headers, page = get("/", Cookie=cookie)
        assert status == 200 and "Set-Cookie" not in headers and b"<html" in page
        assert get("/", Cookie=remote_cookie, **remote)[0] == 200
        assert get("/", Cookie=cookie, **remote)[0] == 401
        assert get("/", Cookie=desktop_cookie)[0] == 200
        assert get("/", **bearer)[0] == 200
        assert get(path)[0] == 303
        assert json.loads(run("token", "desktop", "--json")) == desktop

        with socket.create_connection((base.hostname, base.port), timeout=8) as stream:
            key = base64.b64encode(os.urandom(16)).decode("ascii")
            handshake = [
                "GET /api/remote.mux HTTP/1.1",
                f"Host: {base.netloc}", f"Origin: http://{base.netloc}",
                "Upgrade: websocket", "Connection: Upgrade",
                f"Sec-WebSocket-Key: {key}", "Sec-WebSocket-Version: 13",
                f"Cookie: {cookie}", "", "",
            ]
            stream.sendall("\r\n".join(handshake).encode())
            with stream.makefile("rb") as incoming:
                assert b" 101 " in incoming.readline()
                for header in incoming:
                    if header == b"\r\n":
                        break
                mask = os.urandom(4)
                payload = b"dsh"
                stream.sendall(bytes([0x89, 0x83]) + mask +
                               bytes(byte ^ mask[index] for index, byte in enumerate(payload)))
                assert incoming.read(2) == bytes([0x8A, len(payload)])
                assert incoming.read(len(payload)) == payload
                run("token", "revoke", device["id"])
                assert get("/", Cookie=cookie)[0] == 401
                assert get("/", Cookie=remote_cookie, **remote)[0] == 401
                assert get("/", **bearer)[0] == 401
                assert get(path)[0] == 401
                deadline = time.monotonic() + 5
                while incoming.read(4096):
                    assert time.monotonic() < deadline
                assert time.monotonic() < deadline

        run("token", "revoke", desktop["id"])
        assert get("/", Cookie=desktop_cookie)[0] == 401
        assert get(desktop_path)[0] == 401
        replacement = json.loads(run("token", "desktop", "--json"))
        assert replacement["id"] != desktop["id"]
        assert get(f"/?{urlsplit(replacement['url']).query}")[0] == 303
        print(f"DSH {service['dsh_version']}: restart-stable login, desktop ticket, WebSocket and revocation verified")
        run("stop")

        cert, key = root / "cert.pem", root / "key.pem"
        subprocess.run([
            "openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
            "-keyout", key, "-out", cert,
        ], check=True, capture_output=True, timeout=15)
        listen = available_listener("0.0.0.0")
        port = listen.rsplit(":", 1)[1]
        local = f"127.0.0.1:{port}"
        service = json.loads(run(
            "start", "--listen", local, "--public-url", "https://localhost:8443",
            "--tls-cert", str(cert), "--tls-key", str(key),
        ))
        base = urlsplit(f"https://{local}")
        tls = ssl.create_default_context(cafile=str(cert))
        device = json.loads(run("token", "create", "tls-test", "--json"))
        path = f"/?{urlsplit(device['url']).query}"
        status, headers, _ = get(path, tls=tls, Host="localhost:8443")
        assert status == 303 and "; Secure" in headers["Set-Cookie"]
        cookie = headers["Set-Cookie"].split(";", 1)[0]
        assert get("/", tls=tls, Host="localhost:8443", Cookie=cookie)[0] == 200
        run("stop")
        assert json.loads(run("gateway", "listen", "all")) == listen
        assert json.loads(run("gateway", "listen")) == listen
        assert json.loads(run("status", "--json")) is None
        same_gateway({**service, "listen": listen}, json.loads(run("start")))
        assert get("/", tls=tls, Host="localhost:8443", Cookie=cookie)[0] == 200
        print("Changing the stopped listener kept the native HTTPS setup and login")
    finally:
        run("stop")
        assert json.loads(run("status", "--json")) is None


def check_lan_urls(run, local_url, lan_urls, bearer):
    assert json.loads(run("gateway", "address", "--clear")) is None
    assert json.loads(run("status", "--json"))["urls"] == [local_url, *lan_urls]
    assert len(set(lan_urls)) == len(lan_urls)

    port = urlsplit(local_url).port
    for url in lan_urls:
        lan = urlsplit(url)
        ip = IPv4Address(lan.hostname)
        assert lan.scheme == "http" and lan.port == port and lan.path == "/"
        assert not (ip.is_loopback or ip.is_unspecified or ip.is_multicast or ip.is_link_local)
        assert request(lan, "/")[0] == 401
        assert request(lan, "/", Origin=url.rstrip("/"), **bearer)[0] == 200
        assert request(lan, "/", Origin=f"http://{lan.hostname}", **bearer)[0] == 403
        assert request(lan, "/", Host=lan.hostname, **bearer)[0] == 403

    if lan_urls:
        manual = lan_urls[-1]
        device = json.loads(run("token", "create", "lan-test", "--url", manual, "--json"))
        launch = urlsplit(device["url"])
        origin = manual.rstrip("/")
        assert launch.netloc == urlsplit(manual).netloc
        status, headers, _ = request(launch, f"/?{launch.query}", Origin=origin)
        assert status == 303 and "; Secure" not in headers["Set-Cookie"]
        cookie = headers["Set-Cookie"].split(";", 1)[0]
        assert request(launch, "/", Cookie=cookie, Origin=origin)[0] == 200

        assert json.loads(run("gateway", "address", manual)) == manual
        assert json.loads(run("status", "--json"))["urls"] == [local_url, manual, *lan_urls[:-1]]
        assert request(launch, "/", Cookie=cookie, Origin=origin)[0] == 200

    print(f"Wildcard HTTP gateway advertised {len(lan_urls)} LAN address(es) and enforced exact origins")


def check_reverse_proxy(root):
    run = gateway_cli(root)
    listen = available_listener("0.0.0.0")
    port = listen.rsplit(":", 1)[1]
    local = f"127.0.0.1:{port}"
    local_url = f"http://{local}/"
    base = urlsplit(local_url)

    def get(path, **headers):
        return request(base, path, **headers)

    http_url = "http://reverse-http.example.test:18080/"
    https_url = "https://reverse-https.example.test:18443/"
    http = {"Host": "reverse-http.example.test:18080", "Origin": http_url.rstrip("/")}
    https = {"Host": "reverse-https.example.test:18443", "Origin": https_url.rstrip("/")}

    try:
        assert json.loads(run("gateway", "listen")) == "127.0.0.1:8048"
        service = json.loads(run("start", "--listen", local))
        assert service["listen"] == local
        assert json.loads(run("gateway", "listen")) == local
        assert service["urls"] == [local_url]
        upstream = urlsplit(f"http://{service['upstream']}")
        assert upstream.hostname == "127.0.0.1" and upstream.port != base.port
        assert json.loads(run("gateway", "address")) is None
        assert get("/")[0] == 401

        device = json.loads(run("token", "create", "reverse-proxy-test", "--json"))
        saved = urlsplit(device["url"])
        assert saved.netloc == base.netloc
        path = f"/?{saved.query}"
        bearer = {"Authorization": f"Bearer {saved.query.split('=', 1)[1]}"}
        assert get("/", **bearer, **http)[0] == 403

        assert json.loads(run("gateway", "address", http_url.rstrip("/"))) == http_url
        assert json.loads(run("gateway", "address")) == http_url
        assert json.loads(run("status", "--json"))["urls"] == [local_url, http_url]
        status, headers, _ = get(path, **http)
        assert status == 303 and "; Secure" not in headers["Set-Cookie"]
        http_cookie = headers["Set-Cookie"].split(";", 1)[0]
        assert get("/", Cookie=http_cookie, **http)[0] == 200
        assert get("/", **bearer, Host="reverse-http.example.test", Origin=http["Origin"])[0] == 403

        active = json.loads(run("status", "--json"))
        assert json.loads(run("gateway", "listen", "all")) == listen
        assert json.loads(run("gateway", "listen")) == listen
        assert json.loads(run("status", "--json")) == active
        assert json.loads(run("start")) == active
        assert get("/", Cookie=http_cookie, **http)[0] == 200
        run("stop")
        restarted = json.loads(run("start"))
        assert restarted["listen"] == listen
        assert restarted["urls"][:2] == [local_url, http_url]
        assert json.loads(run("gateway", "address")) == http_url
        assert get("/", Cookie=http_cookie, **http)[0] == 200
        assert get("/", **bearer, **http)[0] == 200

        lan_urls = restarted["urls"][2:]
        check_lan_urls(run, local_url, lan_urls, bearer)
        assert json.loads(run("gateway", "address", https_url)) == https_url
        assert json.loads(run("status", "--json"))["urls"] == [local_url, https_url, *lan_urls]
        assert get("/", **bearer, **http)[0] == 403
        assert get("/", Cookie=http_cookie, **https)[0] == 401
        assert get("/", **bearer, Host=https["Host"], Origin="https://reverse-https.example.test")[0] == 403
        status, headers, _ = get(path, **https)
        assert status == 303 and "; Secure" in headers["Set-Cookie"]
        https_cookie = headers["Set-Cookie"].split(";", 1)[0]
        assert get("/", Cookie=https_cookie, **https)[0] == 200
        assert get("/", **bearer, **https)[0] == 200

        active = json.loads(run("status", "--json"))
        assert json.loads(run("gateway", "listen", "local")) == local
        assert json.loads(run("gateway", "listen")) == local
        assert json.loads(run("status", "--json")) == active
        assert get("/", Cookie=https_cookie, **https)[0] == 200
        run("stop")
        restarted = json.loads(run("start"))
        assert restarted["listen"] == local
        assert restarted["urls"] == [local_url, https_url]
        assert json.loads(run("gateway", "address")) == https_url
        assert get("/", Cookie=https_cookie, **https)[0] == 200
        assert get("/", **bearer, **https)[0] == 200
        for url in lan_urls:
            assert get("/", Host=urlsplit(url).netloc, **bearer)[0] == 403

        assert json.loads(run("gateway", "address", "--clear")) is None
        assert json.loads(run("status", "--json"))["urls"] == [local_url]
        assert get("/", **bearer, **https)[0] == 403
        assert get("/", **bearer)[0] == 200
        run("stop")
        restarted = json.loads(run("start"))
        assert restarted["urls"] == [local_url]
        assert restarted["listen"] == local
        assert json.loads(run("gateway", "address")) is None
        assert get("/", **bearer, **https)[0] == 403
        assert get("/", **bearer)[0] == 200
        print("Listener opt-in and opt-out took effect after restart and kept reverse-proxy login")
    finally:
        run("stop")
        assert json.loads(run("status", "--json")) is None


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="dshctl-test-", dir="/tmp") as temp:
        check(Path(temp))
    with tempfile.TemporaryDirectory(prefix="dshctl-reverse-proxy-", dir="/tmp") as temp:
        check_reverse_proxy(Path(temp))
