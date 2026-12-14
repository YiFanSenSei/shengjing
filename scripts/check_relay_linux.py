"""Smoke-test all unit templates and the packaged mock HTTPS route. No installation."""

from contextlib import closing
from http.client import HTTPSConnection
import json
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from relay import access, preflight, server


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


def verify_units(folder, templates):
    unit = folder / "shengjing.service"
    unit.write_bytes((templates / "shengjing.service.ini").read_bytes())
    for override in (None, "10-live.conf.ini", "10-campus.conf.ini"):
        if override:
            directory = folder / "shengjing.service.d"
            directory.mkdir(exist_ok=True)
            (directory / "10-provider.conf").write_bytes((templates / override).read_bytes())
        subprocess.run(["systemd-analyze", "verify", "--man=no", "--generators=no", str(unit)],
                       check=True, timeout=15)
    print("systemd: mock and both provider overrides verified without starting units")


def tls_check(folder, templates, upstream, invite):
    crt, key = folder / "relay.pem", folder / "relay.key"
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                    "-subj", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1",
                    "-days", "1", "-keyout", str(key), "-out", str(crt)],
                   check=True, stderr=subprocess.PIPE, timeout=15)
    context = ssl.create_default_context(cafile=str(crt))
    with socket.socket() as slot:
        slot.bind(("127.0.0.1", 0))
        port = slot.getsockname()[1]
    text = (templates / "nginx.conf.ini").read_text(encoding="utf8")
    check([s.strip() for s in text.splitlines() if s.strip().startswith("listen ")] ==
          ["listen 127.0.0.1:9443 ssl;"], "expected a loopback listener")
    check(text.count("proxy_pass ") == 1 and "proxy_pass http://127.0.0.1:8787;" in text,
          "expected the local relay only")
    text = (text.replace("127.0.0.1:9443", f"127.0.0.1:{port}")
            .replace("127.0.0.1:8787", f"127.0.0.1:{upstream}")
            .replace("/etc/shengjing/tls/fullchain.pem", str(crt))
            .replace("/etc/shengjing/tls/privkey.pem", str(key)))
    config = folder / "nginx.conf"
    config.write_text("daemon off; master_process off; pid nginx.pid; error_log stderr; events {}\n"
                      "http { access_log off; client_body_temp_path client; proxy_temp_path proxy; "
                      "fastcgi_temp_path fast; uwsgi_temp_path uw; scgi_temp_path sc;\n" + text + "\n}\n")
    command = ["nginx", "-e", "stderr", "-p", str(folder) + "/", "-c", str(config)]
    subprocess.run(command + ["-t"], check=True, timeout=10)

    def post(route, body, authenticated=True):
        headers = {"Content-Type": "application/json"}
        if authenticated:
            headers["Authorization"] = "Bearer " + invite
        with closing(HTTPSConnection("127.0.0.1", port, context=context, timeout=4)) as conn:
            conn.request("POST", route, json.dumps(body).encode(), headers)
            with conn.getresponse() as response:
                check(response.getheader("Cache-Control") == "no-store", "cache policy")
                data = response.read(8192)
                return response.status, json.loads(data) if response.status == 200 else None

    proc = subprocess.Popen(command, cwd=folder)
    try:
        for _ in range(60):
            check(proc.poll() is None, "proxy exited")
            try:
                first = post("/v1/access", {})
                break
            except ConnectionRefusedError:
                time.sleep(.05)
        else:
            raise RuntimeError("local HTTPS proxy did not start")
        check(first[0] == 200 and first[1]["source"] == "mock" and first[1]["remaining"] == 1, "access")
        check(post("/v1/access", {}, False)[0] == 401, "authorization required")
        check(post("/v1/plan?unexpected=1", {})[0] == 404, "query rejected")
        check(post("/v1/plan", preflight.FOLLOW) == (200, {**preflight.CLOCK, "source": "mock"}), "plan")
        check(post("/v1/plan", preflight.FOLLOW)[0] == 429, "quota")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
    print("HTTPS: certificate, access, auth, route, follow-up, no-store and quota passed (mock only)")


def main():
    templates = ROOT / "relay" / "deploy"
    with tempfile.TemporaryDirectory(dir="/tmp", prefix="sj-relay-") as name:
        folder = Path(name)
        verify_units(folder, templates)
        invites = access.Invites(folder / "test.sqlite3")
        _, code = invites.issue(hours=1, daily_limit=1)
        with preflight._serve(server.Planner(), invites) as port:
            tls_check(folder, templates, port, code)


if __name__ == "__main__":
    main()
