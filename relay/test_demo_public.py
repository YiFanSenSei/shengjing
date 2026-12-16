"""Offline public-demo checks. Uses private temporary files and a loopback listener."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stderr, redirect_stdout
from datetime import datetime
from hashlib import sha256
from http.client import HTTPConnection
import io
import json
import os
from pathlib import Path
import secrets
import sqlite3
import tempfile
from threading import Thread
import unittest
from unittest.mock import patch

from . import access, protocol, server


DEMO = ["--demo-public", "--team", "--live", "--provider", "deepseek", "--systemd-key",
        "--daily-limit", "500"]
TEXT = "等家人半小时，快递来了只提醒一次"
REQUEST = {"text": TEXT, "active": [], "scene": "NONE"}
RAW = json.dumps(REQUEST, ensure_ascii=False).encode()
PLAN = {"status": "PLAN", "items": [
    {"goal": "FAMILY", "minutes": 30, "mode": "AUTO"},
    {"goal": "DELIVERY", "minutes": 0, "mode": "ONCE"},
]}


def reply(plan=PLAN):
    return {"choices": [{"message": {"content": json.dumps(plan), "role": "assistant"},
                         "finish_reason": "stop"}],
            "usage": {"prompt_tokens": 23, "completion_tokens": 17}}


class DemoTests(unittest.TestCase):
    def setUp(self):
        # Disable every network provider before setting up any server or CLI.
        self.https = self.enterContext(patch.object(server, "HTTPSConnection", side_effect=AssertionError()))
        self.whu = self.enterContext(patch.object(server, "whu", side_effect=AssertionError()))
        self.provider = self.enterContext(patch.object(server, "deepseek", return_value=reply()))
        self.folder = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.path = self.folder / "usage.sqlite3"
        self.key = secrets.token_hex(24)
        f = self.folder / "deepseek"
        f.write_text(self.key + "\n", encoding="ascii")
        f.chmod(0o600)
        self.enterContext(patch.dict(os.environ, {"CREDENTIALS_DIRECTORY": str(self.folder)}, clear=True))
        self.ticks = self.enterContext(patch.object(access, "monotonic", return_value=42.0))
        seconds = datetime(2026, 1, 1, 23, tzinfo=access.BEIJING).timestamp()
        self.clock = self.enterContext(patch.object(access, "time", return_value=seconds))
        self.day = access.day_at(seconds)

    def tearDown(self):
        self.https.assert_not_called()
        self.whu.assert_not_called()

    def serve(self, relay):
        self.assertEqual(relay.server_address[0], "127.0.0.1")
        self.port = relay.server_port
        self.budget = relay.planner.budget
        self.pool = relay.demo
        thread = Thread(target=relay.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        self.addCleanup(relay.server_close)
        self.addCleanup(thread.join, 2)
        self.addCleanup(relay.shutdown)

    def start(self):
        budget = server.Usage(self.path, 500)
        planner = server.Planner(self.key, budget, provider="deepseek")
        self.serve(server.Relay(0, None, planner, demo_public=True))

    def post(self, route, data, auth=(), extra=()):
        with closing(HTTPConnection("127.0.0.1", self.port, timeout=5)) as client:
            client.putrequest("POST", route)
            client.putheader("Content-Type", "application/json")
            client.putheader("Content-Length", str(len(data)))
            for value in auth:
                client.putheader("Authorization", value)
            for name, value in extra:
                client.putheader(name, value)
            client.endheaders(data)
            with client.getresponse() as response:
                self.assertEqual(response.getheader("Cache-Control"), "no-store")
                body = response.read(4097)
                self.assertTrue(self.key.encode() not in body and TEXT.encode() not in body)
                return response.status, json.loads(body)

    def issue(self, auth=()):
        status, result = self.post("/v1/access", b"{}", auth)
        self.assertEqual(status, 200)
        self.assertEqual(set(result), {"source", "token", "remaining", "expiresIn"})
        self.assertEqual((result["source"], result["remaining"], result["expiresIn"]), ("deepseek", 1, 120))
        self.assertRegex(result["token"], r"^sj_d_[A-Za-z0-9_-]{32}$")
        return result["token"]

    def plan(self, token, raw=RAW):
        return self.post("/v1/plan", raw, ["Bearer " + token])

    def test_cli_requires_explicit_live_deepseek_and_exact_budget(self):
        disabled = [
            [flag for flag in DEMO if flag != omit]
            for omit in ("--team", "--live", "--systemd-key")
        ]
        disabled += [DEMO[:3] + DEMO[5:], DEMO[:-2], DEMO[:-1] + ["499"], DEMO[:-1] + ["501"],
                     [arg if arg != "deepseek" else "whu" for arg in DEMO],
                     ["--demo-public", "--mock"], ["--demo-public", "--stats"]]
        with patch.object(server, "_provider_key") as key, patch.object(server, "Relay") as relay, \
                redirect_stderr(io.StringIO()), redirect_stdout(io.StringIO()):
            for args in disabled:
                with self.subTest(args=args), self.assertRaises(SystemExit):
                    server.main([*args, "--db", str(self.path)])
            key.assert_not_called()
            relay.assert_not_called()
        self.assertFalse(self.path.exists())

    def test_real_cli_with_synthetic_service_credential_and_fake_provider(self):
        # Exercise CLI startup and the real HTTP handler while keeping an ephemeral
        # local listener. Never let this test serve forever or contact a model.
        real_serve = server.Relay.serve_forever

        def smoke(relay):
            self.assertEqual(relay.server_address[0], "127.0.0.1")
            self.assertEqual(relay.planner.source, "deepseek")
            self.assertIsNone(relay.invites)
            self.port = relay.server_port
            runner = Thread(target=real_serve, args=(relay, 0.02), daemon=True)
            runner.start()
            try:
                token = self.issue()
                self.assertEqual(self.plan(token), (200, {**PLAN, "source": "deepseek"}))
                self.assertIn(self.plan(token)[0], (401, 403))
                self.assertEqual(relay.planner.budget.stats(self.day)["attempts"], 1)
            finally:
                relay.shutdown()
                runner.join(2)
                self.assertFalse(runner.is_alive())

        args = [*DEMO, "--db", str(self.path), "--port", "18787"]
        with patch.object(server.Relay, "serve_forever", smoke), \
                patch.object(server.Relay, "_address", return_value=("127.0.0.1", 0)), \
                redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()) as err:
            for name in ("SHENGJING_RELAY_TOKEN", "WHU_API_KEY", "DEEPSEEK_API_KEY"):
                with patch.dict(os.environ, {name: self.key}), self.assertRaises(SystemExit):
                    server.main(args)
            server.main(args)
        self.provider.assert_called_once_with(REQUEST, self.key)
        self.assertIn("public demo", out.getvalue())
        for value in (self.key, TEXT, "sj_d_"):
            self.assertTrue(value not in out.getvalue() + err.getvalue())

    def test_mode_isolation(self):
        budget = server.Usage(self.path, 500)
        live = server.Planner(self.key, budget, provider="deepseek")
        invites = access.Invites(self.path)
        with self.assertRaises(ValueError):
            server.Relay(0, None, live, invites=invites, demo_public=True)
        for bad in (server.Planner(), server.Planner(self.key, budget, provider="whu"),
                    server.Planner(self.key, server.Usage(self.path, 501), provider="deepseek")):
            with self.assertRaises(ValueError):
                server.Relay(0, None, bad, demo_public=True)
        token = access.PublicDemo(budget).issue()["token"]
        for public, code in ((False, token), (True, secrets.token_hex(16))):
            with self.assertRaises(ValueError):
                server.Relay(0, code, live, demo_public=public)
        self.serve(server.Relay(0, None, live, invites=invites))
        self.assertEqual(self.post("/v1/access", b"{}")[0], 401)
        self.assertEqual(self.plan(token)[0], 401)
        self.provider.assert_not_called()

    def test_access_rejects_headers_and_payload_before_issuance(self):
        self.start()
        for auth in (["Bearer old"], ["", ""], ["", "Bearer old"], ["Bearer " + self.key]):
            self.assertEqual(self.post("/v1/access", b"{}", auth)[0], 401)
        for body in (b"{}", b"[]", b"{ }", b"{}\n", b"", RAW):
            if body == b"{}":
                self.assertEqual(self.post("/v1/access", body, extra=[("Content-Length", "2")])[0], 400)
            else:
                self.assertEqual(self.post("/v1/access", body)[0], 400)
        self.assertEqual(self.post("/v1/access?test", b"{}")[0], 404)
        self.assertFalse(self.pool._pending)
        first = self.issue([""])
        self.assertNotEqual(first, self.issue())
        self.assertIn(sha256(first.encode()).digest(), self.pool._pending)
        self.assertNotIn(first, repr(vars(self.pool)))
        self.assertEqual(self.budget.stats(self.day)["attempts"], 0)
        self.provider.assert_not_called()

    def test_strict_request_then_one_valid_plan_no_raw_storage_or_logs(self):
        self.start()
        with redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()) as err:
            token = self.issue()
            for old in ("sj_w_", "sj_l_", "sj_m_"):
                self.assertEqual(self.plan(old + token[5:])[0], 401)
            self.assertEqual(self.post("/v1/plan", RAW)[0], 401)
            self.assertEqual(self.post("/v1/plan", RAW, ["Bearer " + token] * 2)[0], 401)
            self.assertEqual(self.plan(token, b"X" * 4097)[0], 413)
            for obj in ({**REQUEST, "recording": "NO"}, {**REQUEST, "text": token},
                        {**REQUEST, "active": ["UNKNOWN"]}, {**REQUEST, "text": "再等她十分钟"}):
                self.assertEqual(self.plan(token, json.dumps(obj).encode())[0], 400)
            self.assertEqual(self.budget.stats(self.day)["attempts"], 0)
            self.provider.assert_not_called()
            self.assertEqual(self.plan(token), (200, {**PLAN, "source": "deepseek"}))
            self.assertIn(self.plan(token)[0], (401, 403))
        self.provider.assert_called_once()
        with closing(sqlite3.connect(self.path)) as db:
            self.assertEqual({row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")},
                             {"usage", "usage_failures"})
        for raw in (token.encode(), sha256(token.encode()).digest(), self.key.encode(), TEXT.encode()):
            self.assertTrue(raw not in self.path.read_bytes() and raw not in (out.getvalue() + err.getvalue()).encode())

    def test_expiry_covers_reading_and_delayed_answers(self):
        self.start()
        token = self.issue()
        grant = self.pool.authenticate("Bearer " + token)
        self.ticks.return_value += 120
        with self.assertRaises(access.Denied):
            grant.reserve()
        self.assertEqual(self.plan(token)[0], 403)
        self.provider.assert_not_called()

        def delayed(*args):
            self.ticks.return_value += 120
            return reply()

        self.provider.side_effect = delayed
        self.assertEqual(self.plan(self.issue()), (403, {"error": "expired"}))
        self.provider.assert_called_once()
        self.assertEqual(self.budget.stats(self.day)["attempts"], 1)

    def test_concurrent_consumption_reserves_exactly_once(self):
        self.start()
        token = self.issue()
        grants = [self.pool.authenticate("Bearer " + token) for _ in range(8)]
        def reserve(g):
            try:
                return g.reserve()
            except access.Denied as err:
                return err.status
        with ThreadPoolExecutor(max_workers=8) as workers:
            results = list(workers.map(reserve, grants))
        self.assertEqual(results.count(self.day), 1)
        self.assertEqual(results.count(403), 7)
        second = self.issue()
        with ThreadPoolExecutor(max_workers=4) as workers:
            outcomes = list(workers.map(lambda _: self.plan(second)[0], range(4)))
        self.assertEqual(outcomes.count(200), 1)
        self.assertTrue(set(outcomes) <= {200, 401, 403, 503})
        self.provider.assert_called_once()
        self.assertEqual(self.budget.stats(self.day)["attempts"], 2)

    def test_server_restart_and_multiple_connections_cannot_overspend(self):
        self.start()
        old = self.issue()
        with closing(self.budget.connect()) as db:
            db.execute("INSERT INTO usage(day, attempts) VALUES(?, 499)", (self.day,))
        other = access.PublicDemo(server.Usage(self.path, 500))
        candidates = [(pool, pool.issue()["token"]) for pool in (self.pool, other)]
        def run(item):
            pool, token = item
            try:
                return pool.authenticate("Bearer " + token).reserve()
            except access.Denied as err:
                return err.status
        with ThreadPoolExecutor(max_workers=2) as workers:
            results = list(workers.map(run, candidates))
        self.assertEqual(sorted(map(str, results)), sorted([self.day, "429"]))
        self.assertEqual(self.plan(old)[0], 429)
        self.start()
        self.assertEqual(self.plan(old)[0], 401)
        self.assertEqual(self.post("/v1/access", b"{}")[0], 429)
        self.assertEqual(self.budget.stats(self.day)["attempts"], 500)
        self.provider.assert_not_called()
        self.clock.return_value += 3600
        self.assertEqual(self.plan(self.issue())[0], 200)
        self.assertEqual(self.budget.stats(access.day_at(self.clock.return_value))["attempts"], 1)

    def test_public_issue_and_use_limits_are_independent(self):
        self.start()
        for _ in range(30):
            self.issue()
        self.assertEqual(self.post("/v1/access", b"{}")[0], 429)
        self.assertFalse(self.provider.called)
        self.ticks.return_value += 60
        for _ in range(12):
            self.assertEqual(self.plan(self.issue())[0], 200)
        token = self.issue()
        self.assertEqual(self.plan(token)[0], 429)
        self.assertEqual(self.provider.call_count, 12)
        self.ticks.return_value += 60
        self.assertEqual(self.plan(token)[0], 200)
        self.issue()  # Issuance prunes expired digests. Checks always enforce the expiry.
        self.assertTrue(all(end > self.ticks.return_value for end in self.pool._pending.values()))

    def test_upstream_error_or_invalid_output_still_consumes_only_one_attempt(self):
        self.start()
        cases = [(server.ProviderLimit(), 429), (server.ProviderRejected(), 502), (TimeoutError(), 504),
                 (OSError(), 502), (reply({"status": "PLAN", "items": []}), 502),
                 (reply(dict(PLAN, items=[dict(PLAN["items"][0], minutes=10), PLAN["items"][1]])), 502)]
        self.provider.side_effect = [case for case, _ in cases]
        for idx, (_, status) in enumerate(cases, start=1):
            token = self.issue()
            self.assertEqual(self.plan(token)[0], status)
            self.assertIn(self.plan(token)[0], (401, 403))
            self.assertEqual(self.provider.call_count, idx)
        totals = self.budget.stats(self.day, diagnostics=True)
        self.assertEqual((totals["attempts"], totals["valid"]), (len(cases), 0))
        self.assertEqual([totals["failures"][k] for k in ("provider_limit", "provider_http", "timeout",
                                                          "provider_network", "format", "duration")], [1] * 6)

    def test_constraints_are_derived_from_validated_goal_enums(self):
        for active, hint in [(["FAMILY"], "允许新增的类别仅有 CLOCK、DELIVERY、GUEST"),
                             (["VISIT"], "允许新增的类别仅有 CLOCK"),
                             (["CLOCK", "VISIT"], "没有可新增的类别")]:
            sentence = "等快递。只把这一条交给用户消息"
            req = protocol.parse_request(json.dumps(dict(REQUEST, active=active, text=sentence)).encode())
            system, user = protocol.messages(req)
            self.assertIn(hint, system["content"])
            self.assertNotIn(sentence, system["content"])
            self.assertEqual(json.loads(user["content"]), req)


if __name__ == "__main__":
    unittest.main()
