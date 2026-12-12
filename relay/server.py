"""A loopback-only planning gateway. Start with python -m relay.server (offline)."""

import argparse
from contextlib import closing
from datetime import datetime, timedelta, timezone
import hmac
from http.client import HTTPSConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
from queue import Empty, Queue
import re
import secrets
import sqlite3
import sys
from threading import BoundedSemaphore, Thread

from . import protocol

HOST = "127.0.0.1"
DB = Path(__file__).resolve().parents[1] / "private" / "relay" / "usage.sqlite3"
REQUEST_BYTES = 4096
PROVIDER_BYTES = 32 * 1024
PROVIDER_TIMEOUT = 8
BEIJING = timezone(timedelta(hours=8))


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

    def connect(self):
        return sqlite3.connect(self.path, isolation_level=None, timeout=1)

    def reserve(self, day):
        # One autocommit statement enforces the cap across worker threads and processes.
        with closing(self.connect()) as db:
            cur = db.execute("""INSERT INTO usage(day, attempts) VALUES(?, 1)
                ON CONFLICT(day) DO UPDATE SET attempts = attempts + 1 WHERE attempts < ?""",
                             (day, self.limit))
            return cur.rowcount == 1

    def record(self, day, valid, usage):
        tokens = usage.get("prompt_tokens"), usage.get("completion_tokens")
        metered = all(type(n) is int and 0 <= n <= 2_000_000 for n in tokens)
        if not metered:
            tokens = 0, 0
        with closing(self.connect()) as db:
            db.execute("""UPDATE usage SET valid=valid+?, metered=metered+?,
                input_tokens=input_tokens+?, output_tokens=output_tokens+? WHERE day=?""",
                       (int(valid), int(metered), *tokens, day))

    def stats(self, day):
        with closing(self.connect()) as db:
            db.row_factory = sqlite3.Row
            row = db.execute("SELECT * FROM usage WHERE day=?", (day,)).fetchone()
        return dict(row) if row else dict(day=day, attempts=0, valid=0, metered=0,
                                          input_tokens=0, output_tokens=0)


def deepseek(req, key):
    # Fixed HTTPS destination. No redirects, provider-selected tools, retries or streaming.
    body = json.dumps({
        "model": "deepseek-flash", "messages": protocol.messages(req),
        "response_format": {"type": "json_object"}, "max_tokens": 384,
        "thinking": {"type": "disabled"}, "stream": False,
    }, ensure_ascii=False).encode()
    with closing(HTTPSConnection("api.deepseek.com", timeout=PROVIDER_TIMEOUT)) as conn:
        conn.request("POST", "/chat/completions", body, {
            "Content-Type": "application/json", "Authorization": "Bearer " + key,
        })
        with conn.getresponse() as response:
            if response.status != 200:
                raise ValueError("provider unavailable")
            raw = response.read(PROVIDER_BYTES + 1)
            if len(raw) > PROVIDER_BYTES:
                raise ValueError("provider response too large")
    return json.loads(raw.decode())


def reply(result, req):
    choices = result["choices"]
    if not isinstance(choices, list) or len(choices) != 1:
        raise ValueError("ambiguous reply")
    choice = choices[0]
    message = choice["message"]
    if (choice["finish_reason"] != "stop" or message.get("role") != "assistant"
            or message.get("tool_calls") or message.get("function_call")):
        raise ValueError("incomplete reply")
    return protocol.parse_reply(message["content"], req)


class Planner:
    def __init__(self, key=None, budget=None):
        if (key is None) != (budget is None):
            raise ValueError("live mode needs a budget and key")
        self.key, self.budget = key, budget
        self.slots = BoundedSemaphore(2)

    def handle(self, raw, session=None, expired=None):
        if expired is not None and expired():
            return 403, {"error": "expired"}
        try:
            req = protocol.parse_request(raw)
        except (ValueError, RecursionError):
            return 400, {"error": "request"}
        if any(value and value in req["text"] for value in (session, self.key)):
            return 400, {"error": "request"}
        if self.key is None:
            return 200, {**protocol.mock_reply(req), "source": "mock"}
        if not self.slots.acquire(blocking=False):
            return 503, {"error": "busy"}
        queue = Queue(maxsize=1)
        try:
            day = today()
            if not self.budget.reserve(day):
                self.slots.release()
                return 429, {"error": "limit"}
            Thread(target=self._call, args=(req, day, queue, expired), daemon=True).start()
        except (sqlite3.Error, RuntimeError):
            self.slots.release()
            return 503, {"error": "unavailable"}
        try:
            return queue.get(timeout=PROVIDER_TIMEOUT)
        except Empty:
            # A slow DNS lookup or response cannot make the caller wait indefinitely.
            # Hold the slot until the real worker exits, even after a timeout.
            return 504, {"error": "timeout"}

    def _call(self, req, day, queue, expired):
        status, body = 502, {"error": "unavailable"}
        usage = {}
        try:
            # Storage contention can consume the last second of a session.
            # Keep the reservation but do not submit a stale provider call.
            if expired is not None and expired():
                status, body = 403, {"error": "expired"}
                return
            result = deepseek(req, self.key)
            if isinstance(result.get("usage"), dict):
                usage = result["usage"]
            body = {**reply(result, req), "source": "deepseek"}
            status = 200
        except TimeoutError:
            status, body = 504, {"error": "timeout"}
        except Exception:
            # Do not return exception strings, request data or provider responses.
            pass
        finally:
            try:
                self.budget.record(day, status == 200, usage)
            except sqlite3.Error:
                status, body = 503, {"error": "unavailable"}
            self.slots.release()
            queue.put((status, body))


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
        if self.path != "/v1/plan":
            return self.respond(404, {"error": "route"})
        auth = self.headers.get_all("Authorization", [])
        if len(auth) != 1 or not hmac.compare_digest(auth[0].encode(), self.server.auth):
            return self.respond(401, {"error": "auth"})
        types = self.headers.get_all("Content-Type", [])
        if len(types) != 1 or not re.fullmatch(
                r'application/json(?:\s*;\s*charset\s*=\s*"?utf-8"?)?', types[0], re.I):
            return self.respond(415, {"error": "type"})
        sizes = self.headers.get_all("Content-Length", [])
        if ("Transfer-Encoding" in self.headers or "Content-Encoding" in self.headers or
                len(sizes) != 1 or not re.fullmatch("[0-9]{1,9}", sizes[0])):
            return self.respond(400, {"error": "framing"})
        size = int(sizes[0])
        if size > REQUEST_BYTES:
            return self.respond(413, {"error": "size"})
        raw = self.rfile.read(size)
        if len(raw) != size:
            return self.respond(400, {"error": "size"})
        self.respond(*self.server.planner.handle(raw, self.server.session, self.server.expired))


class Relay(ThreadingHTTPServer):
    def __init__(self, port, token, planner):
        if (not re.fullmatch("[A-Za-z0-9_-]{16,64}", token)
                or token.lower().startswith("sk-") or token == planner.key):
            raise ValueError("invalid session code")
        self.auth = ("Bearer " + token).encode()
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


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--live", action="store_true", help="enable paid DeepSeek calls")
    mode.add_argument("--mock", action="store_true", help="use offline examples (default)")
    mode.add_argument("--stats", action="store_true", help="show today's live totals and exit")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--daily-limit", type=int, default=100)
    args = parser.parse_args(argv)
    if not 1 <= args.daily_limit <= 10_000 or not 1 <= args.port <= 65535:
        parser.error("port must be 1..65535, daily limit must be 1..10000")
    try:
        if args.stats:
            print(json.dumps(Usage(DB, args.daily_limit).stats(today())))
            return
        key = None
        if args.live:
            key = os.environ.get("DEEPSEEK_API_KEY", "")
            if not re.fullmatch(r"[!-~]{16,512}", key):
                parser.error("set DEEPSEEK_API_KEY in this process")
        token = os.environ.get("SHENGJING_RELAY_TOKEN")
        generate = token is None
        if generate:
            if not sys.stdout.isatty():
                parser.error("set SHENGJING_RELAY_TOKEN for non-interactive use")
            token = "sj_" + secrets.token_urlsafe(18)
        planner = Planner(key, Usage(DB, args.daily_limit) if args.live else None)
        with Relay(args.port, token, planner) as server:
            label = f"LIVE (paid, daily cap {args.daily_limit})" if args.live else "MOCK (offline)"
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
