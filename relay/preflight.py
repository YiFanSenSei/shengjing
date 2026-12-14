"""Offline team relay rehearsal. No provider credentials, production DB or public listener."""

import argparse
from contextlib import closing, contextmanager
from hashlib import sha256
from http.client import HTTPConnection
from io import BytesIO
import json
from pathlib import Path
import secrets
import tempfile
from threading import Thread
from zipfile import ZipFile, ZipInfo

from . import access, server


ROOT = Path(__file__).resolve().parents[1]
FILES = (
    "relay/__init__.py", "relay/access.py", "relay/campus.py", "relay/protocol.py", "relay/server.py",
    "relay/deploy/10-campus.conf.ini",
    "relay/preflight.py", "relay/deploy/shengjing.service.ini", "relay/deploy/10-live.conf.ini",
    "relay/deploy/nginx.conf.ini", "docs/rc5-cloud.md",
)
FOLLOW = {"text": "帮我继续留意刚才的动静", "active": ["FAMILY"], "scene": "BOTH"}
CLOCK = {"status": "PLAN", "items": [{"goal": "CLOCK", "minutes": 0, "mode": "AUTO"}]}


class RehearsalPlanner(server.Planner):
    """Use the real accounting, invitation, reply validation and error paths with a fixed stub."""

    def __init__(self, budget):
        super().__init__(secrets.token_hex(24), budget, provider="whu")
        self.calls = 0

    def _provider(self, req):
        self.calls += 1
        if self.calls == 3:
            raise TimeoutError()
        # A draft that tries to add a generic visitor over an existing family task is unsafe.
        draft = CLOCK if self.calls == 1 else {
            "status": "PLAN", "items": [{"goal": "VISIT", "minutes": 0, "mode": "AUTO"}]}
        return {"choices": [{"message": {"role": "assistant", "content": json.dumps(draft)},
                             "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 42, "completion_tokens": 7}}


def _require(ok):
    # Keep checks active under python -O. Never include raw data in a failure.
    if not ok:
        raise ValueError("unexpected rehearsal result")


@contextmanager
def _serve(planner, invites):
    _require(server.HOST == "127.0.0.1")
    with server.Relay(0, None, planner, invites=invites) as relay:
        _require(relay.server_address[0] == "127.0.0.1")
        worker = Thread(target=relay.serve_forever, args=(0.02,), daemon=True)
        worker.start()
        try:
            yield relay.server_port
        finally:
            relay.shutdown()
            worker.join(2)
            _require(not worker.is_alive())


def _post(port, code, request=None):
    route = "/v1/access" if request is None else "/v1/plan"
    data = json.dumps(request if request is not None else {}, ensure_ascii=False).encode()
    headers = {"Authorization": "Bearer " + code, "Content-Type": "application/json"}
    with closing(HTTPConnection("127.0.0.1", port, timeout=5)) as conn:
        conn.request("POST", route, data, headers)
        with conn.getresponse() as response:
            _require(response.getheader("Cache-Control") == "no-store")
            _require(response.headers.get_content_type() == "application/json")
            return response.status, json.loads(response.read(4097))


def _remaining(port, code, mode, count):
    status, result = _post(port, code)
    _require(status == 200 and result.keys() == {"source", "remaining", "expiresIn"})
    _require(result["source"] == mode and result["remaining"] == count and 0 < result["expiresIn"] <= 3600)


def _exercise(path, checks):
    invites = access.Invites(path)
    handle, mock = invites.issue(hours=1, daily_limit=1)
    _, live = invites.issue(hours=1, live=True, daily_limit=4)
    _, spare = invites.issue(hours=1, live=True, daily_limit=1)
    with _serve(server.Planner(), invites) as port:
        _remaining(port, mock, "mock", 1)
        _require(_post(port, live) == (401, {"error": "auth"}))
        _require(_post(port, mock, FOLLOW) == (200, {**CLOCK, "source": "mock"}))
        _remaining(port, mock, "mock", 0)
        _require(_post(port, mock, FOLLOW) == (429, {"error": "limit"}))
        checks.append("mock_quota")
        _require(invites.revoke(handle))
        _require(_post(port, mock) == (403, {"error": "expired"}))
        checks.append("revocation")

    planner = RehearsalPlanner(server.Usage(path, 3))
    day = server.today()
    with _serve(planner, invites) as port:
        _require(_post(port, mock, FOLLOW) == (401, {"error": "auth"}))
        _remaining(port, live, "whu", 3)
        _require(_post(port, live, {**FOLLOW, "recording": "DISALLOWED"}) == (400, {"error": "request"}))
        _remaining(port, live, "whu", 3)
        _require(planner.calls == 0)
        checks.append("mode_and_input")
        _require(_post(port, live, FOLLOW) == (200, {**CLOCK, "source": "whu"}))
        checks.append("follow_up")
        _require(_post(port, live, FOLLOW) == (502, {"error": "unavailable"}))
        checks.append("conflict_blocked")
        _require(_post(port, live, FOLLOW) == (504, {"error": "timeout"}))
        _require(planner.calls == 3)
        checks.append("timeout_no_retry")

    # Reopen all objects against the same isolated ledger as after a restart.
    restarted = RehearsalPlanner(server.Usage(path, 3))
    with _serve(restarted, access.Invites(path)) as port:
        _remaining(port, spare, "whu", 0)
        _require(_post(port, spare, FOLLOW) == (429, {"error": "limit"}))
        _require(restarted.calls == 0)
        checks.append("restart_global_cap")
    totals = restarted.budget.stats(day, diagnostics=True)
    failed = totals["failures"]
    _require((totals["attempts"], totals["valid"], totals["metered"]) == (3, 1, 2))
    _require(failed["conflict"] == failed["timeout"] == 1 and sum(failed.values()) == 2)
    checks.append("diagnostics")
    raw = path.read_bytes()
    for value in (mock, live, spare, planner.key, FOLLOW["text"], "DISALLOWED", "FAMILY", "BOTH"):
        _require(value.encode() not in raw)
    checks.append("ledger_privacy")


def _entry(name):
    entry = ZipInfo(name)
    entry.create_system = 3
    entry.external_attr = 0o100644 << 16
    return entry


def _archive(root):
    # Explicit paths and LF normalization. Never copy a source tree, local DB, runtime
    # settings or generated key. Fixed ZIP metadata makes identical inputs reproducible.
    output = BytesIO()
    with ZipFile(output, "w") as archive:
        hashes = []
        for name in FILES:
            path = root / name
            _require(path.resolve() == path and path.is_file() and path.stat().st_size <= 256 * 1024)
            data = path.read_text(encoding="utf-8").encode()
            hashes.append(sha256(data).hexdigest() + "  " + name + "\n")
            archive.writestr(_entry(name), data)
        archive.writestr(_entry("SHA256SUMS"), "".join(hashes).encode())
    return output.getvalue()


def _publish(path):
    _require(path.suffix.lower() == ".zip" and not path.is_symlink())
    blob = _archive(ROOT)
    path.parent.mkdir(parents=True, exist_ok=True)
    try:
        with path.open("xb") as dest:
            dest.write(blob)
    except FileExistsError:
        _require(path.is_file() and path.stat().st_size == len(blob))
    _require(path.read_bytes() == blob)
    return sha256(blob).hexdigest()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--bundle", type=Path, help="write a new, minimal deployment ZIP after all checks")
    args = parser.parse_args(argv)
    checks = []
    report = dict(mode="offline", checks=checks, provider_calls=0)
    step = "loopback"
    try:
        with tempfile.TemporaryDirectory(prefix="sj-check-") as folder:
            _exercise(Path(folder) / "usage.sqlite3", checks)
        if args.bundle:
            step = "bundle"
            report["sha256"] = _publish(args.bundle)
    except Exception:
        # No credentials, local paths or exception messages in shared terminal output.
        print(json.dumps({**report, "ok": False, "failed_stage": step}))
        return 1
    print(json.dumps({**report, "ok": True}))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
