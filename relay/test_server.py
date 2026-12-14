"""Local sockets and fake HTTPS responses only. Never contact the provider."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stdout, redirect_stderr
import http.client
import io
import json
import os
from pathlib import Path
import secrets
import sqlite3
import tempfile
import threading
import unittest
from unittest.mock import patch

from . import server


REQUEST = {"text": "我去洗个澡，女儿快回来了，外卖也快到了，帮我留意一下", "active": [], "scene": "NONE"}
RAW = json.dumps(REQUEST, ensure_ascii=False).encode()
PLAN = {"status": "PLAN", "items": [
    {"goal": "FAMILY", "minutes": 0, "mode": "AUTO"},
    {"goal": "DELIVERY", "minutes": 0, "mode": "AUTO"}
]}


def completion(plan=PLAN, finish="stop"):
    return {"choices": [{"message": {"content": json.dumps(plan), "role": "assistant"},
                         "finish_reason": finish}],
            "usage": {"prompt_tokens": 100, "completion_tokens": 20}}


class RelayTests(unittest.TestCase):
    def setUp(self):
        self.token = "sj_" + secrets.token_urlsafe(18)
        self.key = secrets.token_hex(16)
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "test.sqlite3"
        self.budget = server.Usage(self.path, 10)
        # Forbid outbound network even if a test unexpectedly switches to live mode.
        fake = patch.object(server, "HTTPSConnection")
        self.https = fake.start()
        self.addCleanup(fake.stop)

    def start(self, live=False):
        planner = server.Planner(self.key, self.budget, provider="deepseek") if live else server.Planner()
        relay = server.Relay(0, self.token, planner)
        self.assertEqual(relay.server_address[0], "127.0.0.1")
        self.port = relay.server_address[1]
        worker = threading.Thread(target=relay.serve_forever, args=(0.01,), daemon=True)
        worker.start()
        self.addCleanup(relay.server_close)
        self.addCleanup(worker.join, 2)
        self.addCleanup(relay.shutdown)

    def post(self, data=RAW, path="/v1/plan", method="POST", extra=(), **changes):
        headers = {"Authorization": "Bearer " + self.token,
                   "Content-Type": "application/json; charset=UTF-8",
                   "Content-Length": str(len(data))}
        headers.update(changes)
        client = http.client.HTTPConnection(server.HOST, self.port, timeout=3)
        try:
            client.putrequest(method, path)
            for name, value in [*headers.items(), *extra]:
                if value is not None:
                    client.putheader(name, value)
            client.endheaders(data)
            response = client.getresponse()
            self.assertEqual(response.getheader("Cache-Control"), "no-store")
            self.assertIn("application/json", response.getheader("Content-Type"))
            raw = response.read().decode()
            for private in (REQUEST["text"], self.token, self.key):
                self.assertNotIn(private, raw)
            return response.status, json.loads(raw)
        finally:
            client.close()

    def test_loopback_mock_end_to_end(self):
        self.start()
        self.assertEqual(self.post(), (200, {**PLAN, "source": "mock"}))
        self.https.assert_not_called()

    def test_fail_closed_before_budget_or_network(self):
        self.start(live=True)
        with redirect_stderr(io.StringIO()) as log:
            self.assertEqual(self.post(Authorization=None)[0], 401)
            self.assertEqual(self.post(Authorization="Bearer " + self.key)[0], 401)
            self.assertEqual(self.post(extra=[("Authorization", "Bearer " + self.token)])[0], 401)
            self.assertEqual(self.post(extra=[("Content-Length", "4")])[0], 400)
            self.assertEqual(self.post(path="/v1/plan?" + self.token)[0], 404)
            self.assertEqual(self.post(method="GET")[0], 501)
            self.assertEqual(self.post(**{"Transfer-Encoding": "chunked"})[0], 400)
            self.assertEqual(self.post(**{"Content-Type": "text/plain"})[0], 415)
            self.assertEqual(self.post(b"x" * (server.REQUEST_BYTES + 1))[0], 413)
            for raw in (b"{", b"\xff", b'{"audio":"data"}', b"[" * 1000):
                self.assertEqual(self.post(raw)[0], 400)
            self.assertEqual(log.getvalue(), "")
        self.assertEqual(self.budget.stats(server.today())["attempts"], 0)
        self.assertFalse(any(self.budget.stats(server.today(), diagnostics=True)["failures"].values()))
        self.https.assert_not_called()

    def test_paid_contract_and_accounting_offline(self):
        self.start(live=True)
        conn = self.https.return_value
        response = conn.getresponse.return_value.__enter__.return_value
        response.status = 200
        response.read.return_value = json.dumps(completion()).encode()
        self.assertEqual(self.post(), (200, {**PLAN, "source": "deepseek"}))
        self.https.assert_called_once_with("api.deepseek.com", timeout=server.PROVIDER_TIMEOUT)
        method, path, body, headers = conn.request.call_args.args
        self.assertEqual((method, path), ("POST", "/chat/completions"))
        self.assertEqual(headers["Authorization"], "Bearer " + self.key)
        self.assertNotIn(self.token.encode(), body)
        request = json.loads(body)
        self.assertEqual(request["thinking"], {"type": "disabled"})
        self.assertEqual(request["model"], "deepseek-flash")
        self.assertEqual(request["response_format"], {"type": "json_object"})
        self.assertLessEqual(request["max_tokens"], 384)
        self.assertNotIn("tools", request)
        self.assertEqual(self.budget.stats(server.today()), dict(day=server.today(),
                         attempts=1, valid=1, metered=1, input_tokens=100, output_tokens=20))
        for private in (self.key, self.token, REQUEST["text"]):
            self.assertNotIn(private.encode(), self.path.read_bytes())

    def test_custom_credential_in_user_text_never_reaches_provider(self):
        # Custom codes need not match the generated session prefix or resemble API keys.
        self.token = "example-code-without-prefix"
        self.key = "example-placeholder-for-test"
        self.start(live=True)
        for private in (self.token, self.key):
            body = json.dumps({**REQUEST, "text": "等外卖 " + private}).encode()
            self.assertEqual(self.post(body)[0], 400)
        self.assertEqual(self.budget.stats(server.today())["attempts"], 0)
        self.https.assert_not_called()

    def test_provider_errors_do_not_leak_or_retry(self):
        self.start(live=True)
        conn = self.https.return_value
        response = conn.getresponse.return_value.__enter__.return_value
        response.status = 307
        self.assertEqual(self.post()[0], 502)
        response.read.assert_not_called()
        response.status = 200
        for payload in (b"x" * (server.PROVIDER_BYTES + 1), self.key.encode(),
                        json.dumps(completion(finish="length")).encode(),
                        json.dumps(completion({"arbitrary": self.key})).encode()):
            response.read.return_value = payload
            self.assertEqual(self.post()[0], 502)
        conn.request.side_effect = TimeoutError(self.key)
        self.assertEqual(self.post()[0], 504)
        self.assertEqual(conn.request.call_count, 6)
        stats = self.budget.stats(server.today())
        self.assertEqual((stats["attempts"], stats["valid"], stats["metered"]), (6, 0, 2))
        failures = self.budget.stats(server.today(), diagnostics=True)["failures"]
        self.assertEqual((failures["provider_http"], failures["format"], failures["timeout"]), (1, 4, 1))
        self.assertEqual(sum(failures.values()), 6)

    def test_diagnostics_for_valid_http_but_invalid_plans_are_aggregate_only(self):
        self.start(live=True)
        response = self.https.return_value.getresponse.return_value.__enter__.return_value
        response.status = 200
        follow = {"text": "帮我继续留意刚才的动静", "active": ["FAMILY"], "scene": "BOTH"}
        clock = {"goal": "CLOCK", "minutes": 0, "mode": "AUTO"}
        bad = (
            (follow, [{**clock, "goal": "VISIT"}, clock]),  # conflict
            (REQUEST, [PLAN["items"][0]]),  # missing goal
            (follow, [{**clock, "minutes": 30}]),  # invented duration
            (REQUEST, [{**PLAN["items"][0], "mode": "ONCE"}, PLAN["items"][1]]),
        )
        for request, items in bad:
            response.read.return_value = json.dumps(completion({"status": "PLAN", "items": items})).encode()
            self.assertEqual(self.post(json.dumps(request).encode()), (502, {"error": "unavailable"}))
        response.read.return_value = json.dumps(completion({"status": "PLAN", "items": [clock]})).encode()
        self.assertEqual(self.post(json.dumps(follow).encode())[0], 200)
        self.https.return_value.request.side_effect = OSError(self.token)
        self.assertEqual(self.post(), (502, {"error": "unavailable"}))
        self.assertEqual(self.https.return_value.request.call_count, 6)
        with redirect_stdout(io.StringIO()) as out:
            server.main(["--db", str(self.path), "--stats"])
        stats = json.loads(out.getvalue())
        self.assertEqual((stats["attempts"], stats["metered"], stats["valid"]), (6, 5, 1))
        expected = dict.fromkeys(server.FAILURES, 0)
        expected.update(conflict=1, evidence=1, duration=1, mode=1, provider_network=1)
        self.assertEqual(stats["failures"], expected)
        for private in (self.key, self.token, REQUEST["text"], follow["text"], "FAMILY", "BOTH"):
            self.assertNotIn(private.encode(), self.path.read_bytes())
            self.assertNotIn(private, out.getvalue())

    def test_legacy_totals_survive_and_failure_buckets_are_bounded(self):
        path = self.path.with_name("older.sqlite3")
        day = server.today()
        with closing(sqlite3.connect(path)) as db:
            db.execute("""CREATE TABLE usage (day TEXT PRIMARY KEY, attempts INTEGER,
                         valid INTEGER, metered INTEGER, input_tokens INTEGER, output_tokens INTEGER)""")
            db.execute("INSERT INTO usage VALUES(?, 2, 1, 2, 30, 6)", (day,))
            db.commit()
        budget = server.Usage(path, 3)
        totals = budget.stats(day)
        self.assertEqual(totals, dict(day=day, attempts=2, valid=1, metered=2,
                                      input_tokens=30, output_tokens=6))
        self.assertFalse(any(budget.stats(day, diagnostics=True)["failures"].values()))
        self.assertTrue(budget.reserve(day))
        self.assertFalse(budget.reserve(day))
        budget.record(day, False, {}, self.key)
        self.assertNotIn(self.key.encode(), path.read_bytes())
        with closing(budget.connect()) as db:
            db.execute("INSERT INTO usage_failures VALUES(?, 'unknown-reason', 9)", (day,))
        stats = server.Usage(path, 3).stats(day, diagnostics=True)
        self.assertNotIn("unknown-reason", stats["failures"])
        self.assertEqual(stats["failures"]["internal"], 1)
        self.assertEqual(sum(stats["failures"].values()), 1)
        self.assertEqual(stats["input_tokens"], 30)
        self.assertFalse(any(budget.stats("other-day", diagnostics=True)["failures"].values()))

    def test_team_invites_share_daily_totals_without_keeping_per_user_events(self):
        invites = server.access.Invites(self.path)
        planner = server.Planner(self.key, self.budget, provider="deepseek")
        day = server.today()
        tokens = []
        for _ in range(2):
            _, token = invites.issue(live=True, daily_limit=1, provider="deepseek")
            tokens.append(token)
            grant = invites.authenticate("Bearer " + token, self.budget, provider="deepseek")
            self.assertEqual(grant.info()["remaining"], 1)
            with patch.object(server, "deepseek", return_value=completion(finish="length")):
                self.assertEqual(planner.handle(RAW, grant=grant), (502, {"error": "unavailable"}))
            self.assertEqual(grant.info()["remaining"], 0)
        stats = self.budget.stats(day, diagnostics=True)
        self.assertEqual(stats["failures"]["format"], 2)
        self.assertEqual((stats["attempts"], stats["metered"], stats["valid"]), (2, 2, 0))
        self.assertTrue(all(token.encode() not in self.path.read_bytes() for token in tokens))

    def test_post_reservation_failures_count_once_even_without_an_outbound_call(self):
        planner = server.Planner(self.key, self.budget, provider="deepseek")
        expired = lambda: self.budget.stats(server.today())["attempts"] > 0
        self.assertEqual(planner.handle(RAW, expired=expired), (403, {"error": "expired"}))
        with patch.object(server.Thread, "start", side_effect=RuntimeError(self.key)):
            self.assertEqual(planner.handle(RAW), (503, {"error": "unavailable"}))
        self.https.assert_not_called()
        stats = self.budget.stats(server.today(), diagnostics=True)
        self.assertEqual((stats["attempts"], stats["metered"], stats["valid"]), (2, 0, 0))
        self.assertEqual(stats["failures"]["expired"], 1)
        self.assertEqual(stats["failures"]["internal"], 1)
        self.assertNotIn(self.key.encode(), self.path.read_bytes())

    def test_failed_diagnostic_write_rolls_back_metering_but_keeps_the_reservation(self):
        day = server.today()
        self.assertTrue(self.budget.reserve(day))
        with closing(self.budget.connect()) as db:
            db.execute("""CREATE TRIGGER stop_write BEFORE INSERT ON usage_failures
                          BEGIN SELECT RAISE(ABORT, 'simulated storage error'); END""")
        with self.assertRaises(sqlite3.Error):
            self.budget.record(day, False, completion()["usage"], "conflict")
        stats = self.budget.stats(day, diagnostics=True)
        self.assertEqual((stats["attempts"], stats["metered"], stats["input_tokens"]), (1, 0, 0))
        self.assertFalse(any(stats["failures"].values()))

    def test_two_instances_update_the_same_day_without_losing_counts(self):
        shared = server.Usage(self.path, 10)
        day = server.today()
        def fail(i):
            budget = shared if i % 2 else self.budget
            if budget.reserve(day):
                budget.record(day, False, completion()["usage"], "evidence")
        with ThreadPoolExecutor(4) as pool:
            list(pool.map(fail, range(15)))
        stats = shared.stats(day, diagnostics=True)
        self.assertEqual((stats["attempts"], stats["metered"], stats["input_tokens"]), (10, 10, 1000))
        self.assertEqual(stats["failures"]["evidence"], 10)

    def test_no_provider_actions_and_no_quota_bypass_on_storage_error(self):
        self.start(live=True)
        result = completion()
        result["choices"][0]["message"]["tool_calls"] = [{"id": "unexpected"}]
        with patch.object(server, "deepseek", return_value=result) as provider:
            with patch.object(self.budget, "reserve", side_effect=server.sqlite3.Error(self.key)):
                self.assertEqual(self.post()[0], 503)
                provider.assert_not_called()
            self.assertEqual(self.post()[0], 502)
            provider.assert_called_once()
        self.assertEqual(self.budget.stats(server.today())["valid"], 0)

    def test_daily_limit_survives_restarts_and_parallel_workers(self):
        day = server.today()
        with ThreadPoolExecutor(6) as pool:
            self.assertEqual(sum(pool.map(self.budget.reserve, [day] * 24)), 10)
        self.budget = server.Usage(self.path, 10)
        self.start(live=True)
        self.assertEqual(self.post()[0], 429)
        self.assertTrue(self.budget.reserve("other-day"))
        self.https.assert_not_called()

    def test_slow_provider_cannot_spawn_unbounded_calls(self):
        release = threading.Event()
        planner = server.Planner(self.key, self.budget, provider="deepseek")

        def slow(*args):
            release.wait(2)
            return completion()

        with patch.object(server, "deepseek", side_effect=slow), patch.object(server, "PROVIDER_TIMEOUT", .025):
            try:
                self.assertEqual(planner.handle(RAW)[0], 504)
                self.assertEqual(planner.handle(RAW)[0], 504)
                self.assertEqual(planner.handle(RAW)[0], 503)
                self.assertEqual(self.budget.stats(server.today(), diagnostics=True)["failures"]["timeout"], 2)
            finally:
                release.set()
            # Join both workers through the two permits before deleting the test database.
            self.assertTrue(planner.slots.acquire(timeout=3))
            self.assertTrue(planner.slots.acquire(timeout=3))
            stats = self.budget.stats(server.today(), diagnostics=True)
            self.assertEqual((stats["attempts"], stats["valid"], stats["metered"]), (2, 0, 2))
            self.assertEqual(stats["input_tokens"], 200)
            self.assertEqual(sum(stats["failures"].values()), 2)

    def test_cli_no_key_in_logs_and_mock_is_the_default(self):
        with patch.dict(os.environ, {"SHENGJING_RELAY_TOKEN": self.token,
                                     "DEEPSEEK_API_KEY": self.key}, clear=True), \
                patch.object(server, "Relay") as relay, \
                patch.object(server, "DB", self.path), redirect_stdout(io.StringIO()) as out:
            server.main([])
            self.assertIn("MOCK", out.getvalue())
            self.assertIsNone(relay.call_args.args[2].key)
            server.main(["--live", "--provider", "deepseek", "--daily-limit", "5"])
            self.assertIn("LIVE", out.getvalue())
            self.assertEqual(relay.call_args.args[2].budget.limit, 5)
            server.main(["--stats"])
            self.assertIn("attempts", out.getvalue())
            for private in (self.key, self.token):
                self.assertNotIn(private, out.getvalue())
        self.https.assert_not_called()

    def test_reject_provider_key_as_pairing_code_and_missing_config(self):
        for value in ("short", self.key, "SK-" + self.key):
            with self.assertRaises(ValueError):
                server.Relay(0, value, server.Planner(self.key, self.budget, provider="deepseek"))
        with patch.dict(os.environ, {}, clear=True), redirect_stderr(io.StringIO()), \
                redirect_stdout(io.StringIO()):
            for args in (["--live", "--provider", "deepseek"], [], ["--daily-limit", "0"]):
                with self.assertRaises(SystemExit):
                    server.main(args)


if __name__ == "__main__":
    unittest.main()
