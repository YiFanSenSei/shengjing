"""Real loopback sockets, private temporary databases and a stubbed provider."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, redirect_stderr, redirect_stdout
from datetime import datetime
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

from . import access, server
from .test_server import PLAN, RAW, REQUEST, completion


class TeamTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name, "private", "usage.sqlite3")
        self.invites = access.Invites(self.path)
        self.key = secrets.token_hex(24)
        self.budget = server.Usage(self.path, 3)
        self.clock = self.enterContext(patch.object(access, "time"))
        self.clock.return_value = datetime(2026, 1, 1, 23, 0, tzinfo=access.BEIJING).timestamp()
        self.day = access.day_at(self.clock.return_value)
        self.enterContext(patch.object(server, "HTTPSConnection", side_effect=AssertionError("network")))
        self.provider = self.enterContext(patch.object(server, "deepseek", return_value=completion()))
        self.campus = self.enterContext(patch.object(server, "whu", return_value=completion()))

    def start(self, *, live=False, legacy=None, provider="deepseek"):
        planner = server.Planner(self.key, self.budget, provider=provider) if live else server.Planner()
        relay = server.Relay(0, legacy, planner, invites=None if legacy else self.invites)
        self.assertEqual(relay.server_address[0], "127.0.0.1")
        self.port = relay.server_port
        thread = threading.Thread(target=relay.serve_forever, args=(0.01,), daemon=True)
        thread.start()
        self.addCleanup(relay.server_close)
        self.addCleanup(thread.join, 2)
        self.addCleanup(relay.shutdown)
        return planner

    def post(self, token, raw=RAW, path="/v1/plan", extra=()):
        with closing(http.client.HTTPConnection(server.HOST, self.port, timeout=3)) as client:
            client.putrequest("POST", path)
            if token:
                client.putheader("Authorization", "Bearer " + token)
            client.putheader("Content-Type", "application/json; charset=utf-8")
            client.putheader("Content-Length", str(len(raw)))
            for field, value in extra:
                client.putheader(field, value)
            client.endheaders(raw)
            with client.getresponse() as response:
                self.assertEqual(response.getheader("Cache-Control"), "no-store")
                payload = response.read().decode()
                for value in (token, self.key, REQUEST["text"]):
                    if value:
                        self.assertTrue(value not in payload)
                return response.status, json.loads(payload)

    def info(self, token):
        return self.post(token, b"{}", "/v1/access")

    def test_mock_daily_limit_and_revocation_are_per_invite(self):
        self.start()
        handle, first = self.invites.issue(daily_limit=1)
        _, second = self.invites.issue()
        self.assertEqual(self.info(first), (200, {"source": "mock", "remaining": 1, "expiresIn": 86400}))
        self.assertEqual(self.post(first), (200, {**PLAN, "source": "mock"}))
        self.assertEqual(self.info(first)[1]["remaining"], 0)
        self.assertEqual(self.post(first)[0], 429)
        self.assertEqual(self.info(second)[1]["remaining"], 10)
        self.assertTrue(access.Invites(self.path).revoke(handle))
        self.assertEqual(self.post(first)[0], 403)
        self.assertEqual(self.info(first)[0], 403)
        self.assertEqual(self.post(second)[0], 200)
        self.assertEqual(self.budget.stats(self.day)["attempts"], 0)
        self.provider.assert_not_called()
        for value in (first, second, REQUEST["text"], self.key, server.HOST):
            self.assertTrue(value.encode() not in self.path.read_bytes())

    def test_unauthorized_and_malformed_calls_never_reach_budget_or_provider(self):
        self.start(live=True)
        _, mock = self.invites.issue()
        _, live = self.invites.issue(live=True, daily_limit=20, provider="deepseek")
        with redirect_stderr(io.StringIO()) as log:
            for token in (None, mock, mock.replace("sj_m_", "sj_l_"), self.key, live + "_"):
                self.assertEqual(self.info(token)[0], 401)
                self.assertEqual(self.post(token)[0], 401)
            self.assertEqual(self.post(live, extra=[("Authorization", "Bearer " + live)])[0], 401)
            for path in ("/v1/access?code=" + live, "/v1/issue", "/v1/revoke"):
                self.assertEqual(self.post(live, b"{}", path)[0], 404)
            for raw in (b"[]", b"{ }", RAW, b"", b"{}\n"):
                self.assertEqual(self.post(live, raw, "/v1/access")[0], 400)
            for raw in (b"{}", b"{", json.dumps({**REQUEST, "text": mock}).encode()):
                self.assertEqual(self.post(live, raw)[0], 400)
            self.assertEqual(log.getvalue(), "")
        for _ in range(8):
            self.assertEqual(self.info(live), (200, {"source": "deepseek", "remaining": 3, "expiresIn": 86400}))
        self.assertEqual(self.budget.stats(self.day)["attempts"], 0)
        self.assertTrue(all(not row["used"] for row in self.invites.entries()))
        self.provider.assert_not_called()

    def test_mock_service_rejects_live_and_legacy_cannot_serve_invites(self):
        _, live = self.invites.issue(live=True, provider="deepseek")
        self.start()
        self.assertEqual(self.post(live)[0], 401)
        self.assertEqual(self.info(live)[0], 401)
        legacy = secrets.token_hex(12)
        self.start(legacy=legacy)
        self.assertEqual(self.info(legacy)[0], 404)
        self.assertEqual(self.post(live)[0], 401)
        self.assertEqual(self.post(legacy)[0], 200)
        with self.assertRaises(ValueError):
            server.Relay(0, live, server.Planner())
        with self.assertRaises(ValueError):
            server.Relay(0, legacy, server.Planner(), invites=self.invites)
        with self.assertRaises(ValueError):
            other = server.Usage(self.path.with_name("other.sqlite3"), 10)
            server.Relay(0, None, server.Planner(self.key, other, provider="deepseek"), invites=self.invites)

    def test_old_direct_and_campus_invitations_remain_bound_across_provider_changes(self):
        old_id, direct = self.invites.issue(live=True, provider="deepseek")
        new_id, campus = self.invites.issue(live=True)
        _, mock = self.invites.issue()
        self.invites = access.Invites(self.path)
        modes = {row["id"]: row["live"] for row in self.invites.entries()}
        self.assertEqual((modes[old_id], modes[new_id]), (1, 2))
        planner = self.start(live=True, provider="whu")
        for wrong in (mock, direct, direct.replace("sj_l_", "sj_w_", 1)):
            self.assertEqual(self.info(wrong)[0], 401)
            self.assertEqual(self.post(wrong)[0], 401)
        # A grant checked before a provider switch cannot be reused with the same ledger.
        grant = self.invites.authenticate("Bearer " + direct, self.budget, provider="deepseek")
        self.assertEqual(planner.handle(RAW, grant=grant), (403, {"error": "auth"}))
        self.provider.assert_not_called()
        self.campus.assert_not_called()
        self.assertEqual(self.budget.stats(self.day)["attempts"], 0)
        self.assertEqual(self.info(campus), (200, {"source": "whu", "remaining": 3, "expiresIn": 86400}))
        self.assertEqual(self.post(campus), (200, {**PLAN, "source": "whu"}))
        self.start(live=True, provider="deepseek")
        self.assertEqual(self.info(campus)[0], 401)
        self.assertEqual(self.post(campus)[0], 401)
        self.assertEqual(self.info(direct)[1]["remaining"], 2)
        self.assertEqual(self.post(direct), (200, {**PLAN, "source": "deepseek"}))
        self.campus.assert_called_once()
        self.provider.assert_called_once()
        self.assertEqual(self.budget.stats(self.day)["attempts"], 2)
        with self.assertRaises(ValueError):
            server.Relay(0, campus, server.Planner())

    def test_minimum_quota_is_atomic_and_timeouts_count(self):
        self.start(live=True)
        _, first = self.invites.issue(live=True, daily_limit=1, provider="deepseek")
        _, second = self.invites.issue(live=True, provider="deepseek")
        self.assertEqual(self.info(first)[1]["remaining"], 1)
        self.assertEqual(self.post(first), (200, {**PLAN, "source": "deepseek"}))
        for _ in range(3):
            self.assertEqual(self.post(first)[0], 429)
        self.assertEqual(self.info(second)[1]["remaining"], 2)
        self.provider.side_effect = TimeoutError(self.key)
        self.assertEqual(self.post(second)[0], 504)
        self.provider.side_effect = None
        self.assertEqual(self.post(second)[0], 200)
        self.assertEqual(self.post(second)[0], 429)
        self.assertEqual(self.info(second)[1]["remaining"], 0)
        self.assertEqual(self.provider.call_count, 3)
        self.assertEqual(sum(row["used"] for row in self.invites.entries()), 3)
        self.assertEqual(self.budget.stats(self.day)["valid"], 2)
        self.clock.return_value += 3600  # Beijing midnight
        self.assertEqual(self.info(first)[1]["remaining"], 1)
        self.assertEqual(self.info(second)[1]["remaining"], 3)
        self.assertEqual(self.post(second)[0], 200)

    def test_rate_limit_survives_restart_and_expiry_blocks_use(self):
        _, token = self.invites.issue(hours=1)
        self.start()
        for _ in range(5):
            self.assertEqual(self.post(token)[0], 200)
        self.invites = access.Invites(self.path)
        self.start()
        self.clock.return_value += 59
        self.assertEqual(self.post(token)[0], 429)
        self.assertEqual(self.info(token)[1]["remaining"], 5)
        self.clock.return_value += 1
        self.assertEqual(self.post(token)[0], 200)
        self.clock.return_value += 3540
        self.assertEqual(self.info(token)[0], 403)
        self.assertEqual(self.post(token)[0], 403)

    def test_concurrent_connections_never_overspend_either_quota(self):
        tokens = [self.invites.issue(live=True, daily_limit=2)[1] for _ in range(3)]
        other = access.Invites(self.path)

        def attempt(i):
            store = other if i % 2 else self.invites
            grant = store.authenticate("Bearer " + tokens[i % 3], self.budget)
            try:
                grant.reserve()
                return True
            except access.Denied as error:
                self.assertEqual(error.status, 429)
                return False

        with ThreadPoolExecutor(6) as pool:
            self.assertEqual(sum(pool.map(attempt, range(24))), 3)
        counts = [row["used"] for row in other.entries()]
        self.assertEqual(sum(counts), 3)
        self.assertLessEqual(max(counts), 2)
        self.assertEqual(self.budget.stats(self.day)["attempts"], 3)

    def test_revoke_after_reservation_and_database_error_fail_closed(self):
        self.start(live=True)
        handle, live = self.invites.issue(live=True, provider="deepseek")
        reserve = access.Grant.reserve

        def revoke(grant):
            day = reserve(grant)
            self.invites.revoke(handle)
            return day

        with patch.object(access.Grant, "reserve", revoke):
            self.assertEqual(self.post(live)[0], 403)
        self.assertEqual(self.budget.stats(self.day)["attempts"], 1)
        _, live = self.invites.issue(live=True, provider="deepseek")
        with patch.object(self.invites, "connect", side_effect=sqlite3.Error(self.key)):
            self.assertEqual(self.post(live)[0], 503)
            self.assertEqual(self.info(live)[0], 503)
        self.provider.assert_not_called()

    def test_reject_annotated_refusal_or_server_tool_call(self):
        self.start(live=True)
        _, live = self.invites.issue(live=True, provider="deepseek")
        for key in ("server_tool_calls", "annotations", "refusal"):
            value = completion()
            value["choices"][0]["message"][key] = self.key
            self.provider.return_value = value
            self.assertEqual(self.post(live)[0], 502)
        self.assertEqual(self.budget.stats(self.day)["valid"], 0)

    def test_expiry_in_flight_discards_draft_but_counts_usage(self):
        self.start(live=True)
        _, live = self.invites.issue(hours=1, live=True, provider="deepseek")

        def expire(*args):
            self.clock.return_value += 3600
            return completion()

        self.provider.side_effect = expire
        self.assertEqual(self.post(live), (403, {"error": "expired"}))
        self.assertEqual(self.info(live)[0], 403)
        stats = self.budget.stats(self.day)
        self.assertEqual((stats["attempts"], stats["metered"], stats["valid"]), (1, 1, 0))
        self.provider.assert_called_once()

    def test_cli_only_displays_code_on_terminal_once(self):
        args = ["--db", str(self.path)]
        with redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit):
                access.main(args + ["issue"])
            self.assertFalse(self.invites.entries())
            with patch.object(out, "isatty", return_value=True):
                access.main(args + ["issue", "--hours", "2", "--daily-limit", "4"])
            handle, *_, code = out.getvalue().split()
            self.assertRegex(code, r"^sj_m_[a-zA-Z0-9_-]{32}$")
            self.assertEqual(self.invites.authenticate("Bearer " + code, None).info()["remaining"], 4)
        with redirect_stdout(io.StringIO()) as out:
            access.main(args + ["list"])
            access.main(args + ["revoke", handle])
            access.main(args + ["list"])
            self.assertIn(handle, out.getvalue())
            self.assertNotIn(code, out.getvalue())
            self.assertIn("revoked", out.getvalue())
        for invalid in (dict(hours=0), dict(hours=169), dict(daily_limit=0), dict(daily_limit=10001)):
            with self.assertRaises(ValueError):
                self.invites.issue(**invalid)

    def test_invitation_cli_live_defaults_to_campus_and_never_lists_codes(self):
        args = ["--db", str(self.path)]
        with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            access.main(args + ["issue", "--provider", "whu"])
        self.assertFalse(self.invites.entries())
        codes = []
        for extra, name, prefix in (([], "WHU", "sj_w_"), (["--provider", "deepseek"], "DEEPSEEK", "sj_l_")):
            with redirect_stdout(io.StringIO()) as out, patch.object(out, "isatty", return_value=True):
                access.main(args + ["issue", "--live", *extra])
            _, provider, *_, code = out.getvalue().split()
            self.assertEqual(provider, name)
            self.assertTrue(code.startswith(prefix))
            codes.append(code)
        with redirect_stdout(io.StringIO()) as out:
            access.main(args + ["list"])
        self.assertIn("WHU", out.getvalue())
        self.assertIn("DEEPSEEK", out.getvalue())
        for code in codes:
            self.assertNotIn(code, out.getvalue())

    def test_team_cli_live_uses_campus_by_default_without_paid_fallback(self):
        args = ["--team", "--db", str(self.path)]
        campus_key = secrets.token_hex(24)
        with patch.dict(os.environ, {"DEEPSEEK_API_KEY": self.key}, clear=True), \
                patch.object(server.campus, "key", return_value=campus_key) as read, \
                patch.object(server, "Relay") as relay, redirect_stdout(io.StringIO()) as out, \
                redirect_stderr(io.StringIO()) as err:
            with self.assertRaises(SystemExit):
                server.main(args + ["--provider", "whu"])
            read.assert_not_called()
            server.main(args + ["--live"])
            planner = relay.call_args.args[2]
            self.assertEqual((planner.source, planner.key), ("whu", campus_key))
            read.assert_called_once()
            read.side_effect = ValueError("missing campus credential")
            relay.reset_mock()
            with self.assertRaises(SystemExit):
                server.main(args + ["--live"])
            relay.assert_not_called()
            server.main(args + ["--live", "--provider", "deepseek"])
            planner = relay.call_args.args[2]
            self.assertEqual((planner.source, planner.key), ("deepseek", self.key))
            for value in (campus_key, self.key):
                self.assertNotIn(value, out.getvalue() + err.getvalue())

    def test_team_cli_defaults_offline_without_shared_secret(self):
        args = ["--team", "--db", str(self.path)]
        with patch.dict(os.environ, {"DEEPSEEK_API_KEY": self.key}, clear=True), \
                patch.object(server, "Relay") as relay, redirect_stdout(io.StringIO()) as out:
            server.main(args)
            self.assertIsNone(relay.call_args.args[1])
            self.assertIsNone(relay.call_args.args[2].key)
            self.assertEqual(relay.call_args.kwargs["invites"].path, self.path)
            self.assertIn("MOCK", out.getvalue())
            self.assertNotIn(self.key, out.getvalue())
            os.environ["SHENGJING_RELAY_TOKEN"] = secrets.token_hex(18)
            with redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                server.main(args)


if __name__ == "__main__":
    unittest.main()
