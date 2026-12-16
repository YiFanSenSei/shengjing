"""A loopback-only planning gateway. Start with python -m relay.server (offline)."""

import argparse
from concurrent.futures import Future
from contextlib import closing
from datetime import datetime
import hmac
from http.client import HTTPException, HTTPSConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import stat
import sys
from threading import BoundedSemaphore, Thread

from . import access, campus, protocol

HOST = "127.0.0.1"
DB = access.DB
REQUEST_BYTES = 4096
PROVIDER_BYTES = 32 * 1024
PROVIDER_TIMEOUT = 8
BEIJING = access.BEIJING
PLAN_FAILURES = ("format", "conflict", "evidence", "duration", "mode")
FAILURES = ("provider_http", "provider_limit", "provider_network", "timeout", *PLAN_FAILURES, "expired", "internal")


class ProviderRejected(ValueError):
    """Non-200 status. Do not read or retain a provider error body."""


class ProviderLimit(ProviderRejected):
    """The upstream cannot accept more requests for this account right now."""


def today():
    return datetime.now(BEIJING).date().isoformat()


class Usage:
    """Charge an attempt *before* sending. An interrupted request never refunds quota."""

    def __init__(self, path, limit):
        self.path, self.limit = path, limit
        path.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        with closing(self.connect()) as db:
            db.execute("""CREATE TABLE IF NOT EXISTS usage (
                day TEXT PRIMARY KEY, attempts INTEGER NOT NULL DEFAULT 0,
                valid INTEGER NOT NULL DEFAULT 0, metered INTEGER NOT NULL DEFAULT 0,
                input_tokens INTEGER NOT NULL DEFAULT 0, output_tokens INTEGER NOT NULL DEFAULT 0
            )""")
            # Keep existing counters intact on upgrade. No per-request rows or text.
            db.execute("""CREATE TABLE IF NOT EXISTS usage_failures (
                day TEXT NOT NULL, reason TEXT NOT NULL, total INTEGER NOT NULL,
                PRIMARY KEY(day, reason)
            )""")

    def connect(self):
        return sqlite3.connect(self.path, isolation_level=None, timeout=1)

    def reserve(self, day):
        # One autocommit statement enforces the cap across worker threads and processes.
        with closing(self.connect()) as db:
            return self.reserve_in(db, day)

    def reserve_in(self, db, day):
        cur = db.execute("""INSERT INTO usage(day, attempts) VALUES(?, 1)
            ON CONFLICT(day) DO UPDATE SET attempts = attempts + 1 WHERE attempts < ?""",
                         (day, self.limit))
        return cur.rowcount == 1

    def remaining(self, db, day):
        row = db.execute("SELECT attempts FROM usage WHERE day=?", (day,)).fetchone()
        return max(0, self.limit - (row[0] if row else 0))

    def record(self, day, valid, usage, failure=None):
        tokens = usage.get("prompt_tokens"), usage.get("completion_tokens")
        metered = all(type(n) is int and 0 <= n <= 2_000_000 for n in tokens)
        if not metered:
            tokens = 0, 0
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            db.execute("""UPDATE usage SET valid=valid+?, metered=metered+?,
                input_tokens=input_tokens+?, output_tokens=output_tokens+? WHERE day=?""",
                       (int(valid), int(metered), *tokens, day))
            if failure is not None:
                reason = failure if failure in FAILURES else "internal"
                db.execute("""INSERT INTO usage_failures(day, reason, total) VALUES(?, ?, 1)
                    ON CONFLICT(day, reason) DO UPDATE SET total=total+1""", (day, reason))

    def stats(self, day, *, diagnostics=False):
        with closing(self.connect()) as db:
            db.row_factory = sqlite3.Row
            db.execute("BEGIN")
            row = db.execute("""SELECT day, attempts, valid, metered, input_tokens, output_tokens
                                FROM usage WHERE day=?""", (day,)).fetchone()
            totals = dict(row) if row else dict(day=day, attempts=0, valid=0, metered=0,
                                                input_tokens=0, output_tokens=0)
            if diagnostics:
                failures = dict.fromkeys(FAILURES, 0)
                for reason, count in db.execute("SELECT reason, total FROM usage_failures WHERE day=?", (day,)):
                    if reason in failures and type(count) is int and count > 0:
                        failures[reason] = count
                totals["failures"] = failures
            return totals


def _completion(req, key, *, host, path, model):
    # Fixed HTTPS destination. No redirects, provider-selected tools, retries or streaming.
    body = json.dumps({
        "model": model, "messages": protocol.messages(req),
        "response_format": {"type": "json_object"}, "max_tokens": 384,
        "thinking": {"type": "disabled"}, "stream": False,
    }, ensure_ascii=False).encode()
    with closing(HTTPSConnection(host, timeout=PROVIDER_TIMEOUT)) as conn:
        conn.request("POST", path, body, {
            "Content-Type": "application/json", "Authorization": "Bearer " + key,
        })
        with conn.getresponse() as response:
            if response.status == 429:
                raise ProviderLimit("provider limit")
            if response.status != 200:
                raise ProviderRejected("provider unavailable")
            raw = response.read(PROVIDER_BYTES + 1)
            if len(raw) > PROVIDER_BYTES:
                raise ValueError("provider response too large")
    return json.loads(raw.decode())


def deepseek(req, key):
    return _completion(req, key, host="api.deepseek.com", path="/chat/completions",
                       model="deepseek-flash")


def whu(req, key):
    return _completion(req, key, host=campus.HOST, path="/v1/chat/completions",
                       model=campus.MODEL)


def reply(result, req):
    choices = result["choices"]
    if not isinstance(choices, list) or len(choices) != 1:
        raise ValueError("ambiguous reply")
    choice = choices[0]
    message = choice["message"]
    if (choice["finish_reason"] != "stop" or message.get("role") != "assistant"
            or message.get("tool_calls") or message.get("function_call")
            or message.get("server_tool_calls") or message.get("annotations")
            or message.get("refusal")):
        raise ValueError("incomplete reply")
    return protocol.parse_reply(message["content"], req)


class Planner:
    def __init__(self, key=None, budget=None, *, provider=None):
        # Raw credentials are not interchangeable. Require a destination for live callers.
        if provider not in ("whu", "deepseek") and (provider is not None or key is not None):
            raise ValueError("unknown model provider")
        if (key is None) != (budget is None):
            raise ValueError("live mode needs a budget and key")
        self.key, self.budget = key, budget
        self.source = provider if key is not None else "mock"
        self.slots = BoundedSemaphore(2)

    def _provider(self, req):
        if self.source == "whu":
            return whu(req, self.key)
        return deepseek(req, self.key)

    def handle(self, raw, session=None, expired=None, *, grant=None):
        if expired is not None and expired():
            return 403, {"error": "expired"}
        try:
            req = protocol.parse_request(raw)
        except (ValueError, RecursionError):
            return 400, {"error": "request"}
        if any(value and value in req["text"] for value in (session, self.key)):
            return 400, {"error": "request"}
        if grant is not None and (grant.budget is not self.budget or grant.source != self.source):
            return 403, {"error": "auth"}
        if self.key is None:
            if grant is not None:
                grant.reserve()
            return 200, {**protocol.mock_reply(req), "source": "mock"}
        if not self.slots.acquire(blocking=False):
            return 503, {"error": "busy"}
        future = Future()
        try:
            day = grant.reserve() if grant is not None else today()
            if grant is None and not self.budget.reserve(day):
                self.slots.release()
                return 429, {"error": "limit"}
        except access.Denied:
            self.slots.release()
            raise
        except (sqlite3.Error, RuntimeError):
            self.slots.release()
            return 503, {"error": "unavailable"}
        try:
            Thread(target=self._call, args=(req, future, expired, grant), daemon=True).start()
        except RuntimeError:
            self.slots.release()
            future.set_result((503, {"error": "unavailable"}, {}, "internal"))
        try:
            status, body, usage, failure = future.result(timeout=PROVIDER_TIMEOUT)
        except TimeoutError:
            # The client sees only one failure. A late reply can still carry billable
            # usage. It must never count as a second outcome or a successful draft.
            future.add_done_callback(lambda done: self._late_usage(day, done))
            status, body, usage, failure = 504, {"error": "timeout"}, {}, "timeout"
        try:
            self.budget.record(day, status == 200, usage, failure)
        except sqlite3.Error:
            return 503, {"error": "unavailable"}
        return status, body

    def _late_usage(self, day, done):
        usage = done.result()[2]
        if usage:
            try:
                self.budget.record(day, False, usage)
            except sqlite3.Error:
                pass  # The caller has timed out. Never log late payloads.

    def _call(self, req, future, expired, grant):
        status, body = 502, {"error": "unavailable"}
        usage = {}
        failure = "internal"
        try:
            # Storage contention can consume the last second of a session.
            # Keep the reservation but do not submit a stale provider call.
            if expired is not None and expired():
                status, body = 403, {"error": "expired"}
                failure = "expired"
                return
            if grant is not None:
                grant.check()
            result = self._provider(req)
            if isinstance(result.get("usage"), dict):
                usage = result["usage"]
            # A request already in flight cannot be unsent. Count any reported
            # usage, but never return its draft to an expired or revoked invite.
            if expired is not None and expired():
                status, body = 403, {"error": "expired"}
                failure = "expired"
                return
            if grant is not None:
                grant.check()
            body = {**reply(result, req), "source": self.source}
            status, failure = 200, None
        except access.Denied as error:
            status, body = error.status, {"error": error.reason}
            failure = "expired"
        except sqlite3.Error:
            status, body = 503, {"error": "unavailable"}
        except TimeoutError:
            status, body = 504, {"error": "timeout"}
            failure = "timeout"
        except ProviderLimit:
            status, body, failure = 429, {"error": "limit"}, "provider_limit"
        except ProviderRejected:
            failure = "provider_http"
        except (OSError, HTTPException):
            failure = "provider_network"
        except protocol.PlanViolation as error:
            failure = error.reason if error.reason in PLAN_FAILURES else "format"
        except (ValueError, KeyError, AttributeError, TypeError, RecursionError):
            failure = "format"
        except Exception:
            # Do not return exception strings, request data or provider responses.
            pass
        finally:
            future.set_result((status, body, usage, failure))
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    timeout = 4
    server_version = "Shengjing"
    sys_version = ""

    def log_message(self, *args):
        pass  # Even the URL or a malformed request line may contain private data.

    def send_error(self, code, message=None, explain=None):
        self.respond(code, {"error": "request"})

    def respond(self, status, value):
        self.close_connection = True
        data = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Connection", "close")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def do_POST(self):
        try:
            status, body = self._post()
        except access.Denied as error:
            status, body = error.status, {"error": error.reason}
        except sqlite3.Error:
            status, body = 503, {"error": "unavailable"}
        self.respond(status, body)

    def _post(self):
        invites = self.server.invites
        demo = self.server.demo
        info = (invites is not None or demo is not None) and self.path == "/v1/access"
        if self.path != "/v1/plan" and not info:
            return 404, {"error": "route"}
        auth = self.headers.get_all("Authorization", [])
        if demo is not None and info:
            # The gateway may rebuild an absent Authorization header as one empty header.
            if auth not in ([], [""]):
                return 401, {"error": "auth"}
        elif len(auth) != 1:
            return 401, {"error": "auth"}
        elif demo is not None:
            grant = demo.authenticate(auth[0])
        elif invites is not None:
            planner = self.server.planner
            grant = invites.authenticate(auth[0], planner.budget, provider=planner.source)
        elif not hmac.compare_digest(auth[0].encode(), self.server.auth):
            return 401, {"error": "auth"}
        types = self.headers.get_all("Content-Type", [])
        if len(types) != 1 or not re.fullmatch(
                r'application/json(?:\s*;\s*charset\s*=\s*"?utf-8"?)?', types[0], re.I):
            return 415, {"error": "type"}
        sizes = self.headers.get_all("Content-Length", [])
        if ("Transfer-Encoding" in self.headers or "Content-Encoding" in self.headers or
                len(sizes) != 1 or not re.fullmatch("[0-9]{1,9}", sizes[0])):
            return 400, {"error": "framing"}
        size = int(sizes[0])
        if size > REQUEST_BYTES:
            return 413, {"error": "size"}
        if info and size != 2:
            return 400, {"error": "request"}
        raw = self.rfile.read(size)
        if len(raw) != size:
            return 400, {"error": "size"}
        if info:
            if raw != b"{}":
                return 400, {"error": "request"}
            return 200, demo.issue() if demo is not None else grant.info()
        if invites is not None or demo is not None:
            return self.server.planner.handle(raw, grant=grant)
        return self.server.planner.handle(raw, self.server.session, self.server.expired)


class Relay(ThreadingHTTPServer):
    def __init__(self, port, token, planner, *, invites=None, demo_public=False):
        self.demo = None
        if demo_public:
            if (token is not None or invites is not None or planner.source != "deepseek"
                    or not planner.key or planner.budget is None):
                raise ValueError("the public demo only accepts direct planning and one-use tokens")
            self.demo = access.PublicDemo(planner.budget)
            self.auth = None
        elif invites is not None:
            if token is not None or (planner.budget is not None
                                     and invites.path.resolve() != planner.budget.path.resolve()):
                raise ValueError("team mode requires one private database and no shared token")
            self.auth = None
        else:
            if (not isinstance(token, str) or not re.fullmatch("[A-Za-z0-9_-]{16,64}", token)
                    or re.fullmatch(r"sj_[mlwd]_[A-Za-z0-9_-]{32}", token)
                    or token.lower().startswith("sk-") or token == planner.key):
                raise ValueError("invalid session code")
            self.auth = ("Bearer " + token).encode()
        self.invites = invites
        self.session = token
        self.planner = planner
        self.clients = BoundedSemaphore(8)
        super().__init__(self._address(port), Handler)

    def _address(self, port):
        return HOST, port

    def expired(self):
        return False

    def process_request(self, request, client_address):
        if not self.clients.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except Exception:
            self.clients.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.clients.release()

    def handle_error(self, request, client_address):
        pass  # Fail closed on malformed transport or interrupted clients.


def _service_credential_acl(fd, info, directory):
    """systemd can grant the service UID read access using the POSIX ACL mask."""
    if (sys.platform != "linux" or info.st_uid != 0 or info.st_gid != 0 or
            not stat.S_ISREG(info.st_mode) or stat.S_IMODE(info.st_mode) != 0o440 or
            directory.parent != Path("/run/credentials") or
            not re.fullmatch(r"[a-zA-Z0-9_.@-]+\.service", directory.name)):
        return False
    import struct
    try:
        uid = os.geteuid()
        if not 0 < uid < 0xffffffff:
            return False
        acl = os.getxattr(fd, "system.posix_acl_access")
    except (AttributeError, OSError, ValueError, NotImplementedError):
        return False
    # Linux v2 ACL. Owner and the single named service UID may read. The
    # owning group and other users have no rights. Reject extra entries.
    empty = 0xffffffff
    entries = [(1, 4, empty), (2, 4, uid), (4, 0, empty), (16, 4, empty), (32, 0, empty)]
    return acl == struct.pack("<I", 2) + b"".join(struct.pack("<HHI", *e) for e in entries)


def _provider_key(systemd_key, provider):
    """Only called in live mode. Never fall back from a service credential to an ambient key."""
    if provider not in ("whu", "deepseek"):
        raise ValueError("unknown model provider")
    if not systemd_key:
        key = campus.key() if provider == "whu" else os.environ.get("DEEPSEEK_API_KEY", "")
    else:
        directory = Path(os.environ.get("CREDENTIALS_DIRECTORY", ""))
        if not directory.is_absolute() or {"DEEPSEEK_API_KEY", campus.ENV}.intersection(os.environ):
            raise ValueError("ambiguous or missing service credentials")
        # LoadCredential= assigns this name to one private file. No user-selected
        # path or secret appears on the command line. Allow one trailing newline.
        path = directory / provider
        if path.is_symlink() or not path.is_file():
            raise ValueError("invalid credential")
        with path.open("rb") as source:
            info = os.fstat(source.fileno())
            if not stat.S_ISREG(info.st_mode) or (os.name == "posix" and info.st_mode & 0o077
                    and not _service_credential_acl(source.fileno(), info, directory)):
                raise ValueError("invalid credential permissions")
            key = source.read(515).decode("ascii")
        key = re.sub(r"\r?\n\Z", "", key)
    if not re.fullmatch(r"[!-~]{16,512}", key) or key.lower().startswith("sj_"):
        raise ValueError("invalid provider credential")
    return key


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--live", action="store_true", help="enable live planning (default: campus)")
    mode.add_argument("--mock", action="store_true", help="use offline examples (default)")
    mode.add_argument("--stats", action="store_true", help="show today's live totals and failure counts and exit")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--daily-limit", type=int, default=100)
    parser.add_argument("--team", action="store_true", help="use team mode (private invitations by default)")
    parser.add_argument("--demo-public", action="store_true",
                        help="allow anonymous one-use DeepSeek plans at the fixed daily cap")
    parser.add_argument("--provider", choices=("whu", "deepseek"),
                        help="whu (campus) or deepseek (paid direct service), requires --live")
    parser.add_argument("--systemd-key", action="store_true",
                        help="use only the named systemd credential (requires --team --live)")
    parser.add_argument("--db", type=Path, default=DB, help="private usage and invitation database")
    args = parser.parse_args(argv)
    if not 1 <= args.daily_limit <= 10_000 or not 1 <= args.port <= 65535:
        parser.error("port must be 1..65535, daily limit must be 1..10000")
    if args.demo_public and not (args.team and args.live and args.provider == "deepseek"
                                 and args.systemd_key and args.daily_limit == access.PublicDemo.DAILY_LIMIT):
        parser.error("--demo-public requires --team --live --provider deepseek --systemd-key --daily-limit 500")
    if args.systemd_key and not (args.team and args.live):
        parser.error("--systemd-key requires --team --live")
    if args.provider and not args.live:
        parser.error("--provider requires --live")
    provider = args.provider or "whu"
    try:
        if args.stats:
            print(json.dumps(Usage(args.db, args.daily_limit).stats(today(), diagnostics=True)))
            return
        key = None
        if args.live:
            try:
                key = _provider_key(args.systemd_key, provider)
            except (OSError, ValueError):
                if args.systemd_key:
                    parser.error(f"check the private {provider} credential and unset ambient provider keys")
                parser.error("configure campus with python -m relay.campus set or WHU_API_KEY"
                             if provider == "whu" else "set DEEPSEEK_API_KEY in this process")
        token = os.environ.get("SHENGJING_RELAY_TOKEN")
        if args.team and token is not None:
            parser.error("unset SHENGJING_RELAY_TOKEN for --team")
        generate = token is None and not args.team
        if generate:
            if not sys.stdout.isatty():
                parser.error("set SHENGJING_RELAY_TOKEN for non-interactive use")
            token = "sj_" + secrets.token_urlsafe(18)
        planner = Planner(key, Usage(args.db, args.daily_limit) if args.live else None, provider=provider)
        invites = access.Invites(args.db) if args.team and not args.demo_public else None
        with Relay(args.port, token, planner, invites=invites, demo_public=args.demo_public) as server:
            name = f"campus / {campus.MODEL}" if provider == "whu" else "direct DeepSeek, paid"
            label = f"LIVE ({name}, daily cap {args.daily_limit})" if args.live else "MOCK (offline)"
            if args.demo_public:
                label += " [public demo, one-use plans]"
            elif invites is not None:
                label += " [team]"
            print(f"{label} http://{HOST}:{args.port}/v1/plan", flush=True)
            if generate:
                print("Temporary session code:", token, flush=True)
            server.serve_forever()
    except KeyboardInterrupt:
        pass
    except ValueError:
        parser.error("invalid relay session code; never use a provider key")
    except (sqlite3.Error, OSError):
        parser.error("check local port or private usage directory")


if __name__ == "__main__":
    main()
