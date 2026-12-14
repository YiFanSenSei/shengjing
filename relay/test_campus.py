"""Verify the default campus route without a real credential or any outbound requests."""
from contextlib import redirect_stderr, redirect_stdout
import io
import json
import os
from pathlib import Path
import secrets
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from . import campus, phone, phone_tls, server
from .test_phone_tls import post
from .test_server import PLAN, RAW, completion


class CampusTests(unittest.TestCase):
    def setUp(self):
        self.secret = secrets.token_urlsafe(24)
        self.db = Path(self.enterContext(tempfile.TemporaryDirectory())) / "private.db"
        self.enterContext(patch.dict(os.environ, {}, clear=False))
        for name in (campus.ENV, "DEEPSEEK_API_KEY", "SHENGJING_RELAY_TOKEN"):
            os.environ.pop(name, None)
        self.store = self.enterContext(patch.object(campus, "_windows", return_value=self.secret))
        self.api = self.enterContext(patch.object(server, "HTTPSConnection"))
        self.catalog = self.enterContext(patch.object(campus, "HTTPSConnection"))
        self.paid = self.enterContext(patch.object(server, "deepseek"))
        self.output = self.enterContext(redirect_stdout(io.StringIO()))
        self.enterContext(redirect_stderr(self.output))

    def tearDown(self):
        self.paid.assert_not_called()
        self.assertNotIn(self.secret, self.output.getvalue())

    def test_saved_status_no_output_of_key_or_network(self):
        with patch.object(campus, "os", SimpleNamespace(name="nt", environ={})):
            campus.main(["status"])
        self.assertIn("Windows Credential Manager", self.output.getvalue())
        self.store.assert_called_once_with("get")
        self.api.assert_not_called()
        self.catalog.assert_not_called()

    def test_hidden_entry_is_read_back_and_removable(self):
        with patch.object(campus.sys.stdin, "isatty", return_value=True), \
                patch.object(campus.sys.stderr, "isatty", return_value=True), \
                patch.object(campus.getpass, "getpass", return_value=self.secret):
            campus.main(["set"])
        self.store.assert_any_call("set", self.secret)
        self.store.assert_called_with("get")
        campus.main(["forget"])
        self.store.assert_called_with("forget")

    def test_ambient_override_is_strict_no_silent_fallback(self):
        os.environ[campus.ENV] = self.secret
        self.assertEqual(campus.key(), self.secret)
        for invalid in ("", "short", self.secret + "\n", "sj_w_" + self.secret):
            os.environ[campus.ENV] = invalid
            with self.assertRaises(ValueError):
                campus.key()
        self.store.assert_not_called()
        with patch.object(campus, "os", SimpleNamespace(name="posix", environ={})):
            with self.assertRaises(ValueError):
                campus.key()

    def test_catalog_destination_filters_and_rejects_redirect(self):
        response = self.catalog.return_value.getresponse.return_value.__enter__.return_value
        response.status = 200
        response.read.return_value = json.dumps({"data": [
            {"id": campus.MODEL}, {"id": self.secret}, {"id": "oops\nbad"}, None]}).encode()
        self.assertEqual(campus.models(self.secret), [campus.MODEL])
        self.catalog.assert_called_once_with("maas.whu.edu.cn", timeout=10)
        self.catalog.return_value.request.assert_called_once_with(
            "GET", "/v1/models", headers={"Authorization": "Bearer " + self.secret})
        response.read.reset_mock()
        response.status = 302
        with self.assertRaises(ValueError):
            campus.models(self.secret)
        response.read.assert_not_called()
        self.assertEqual(self.catalog.call_count, 2)

    def test_cli_uses_campus_even_if_paid_key_exists_mock_never_reads_key(self):
        os.environ.update(DEEPSEEK_API_KEY=secrets.token_hex(18),
                          SHENGJING_RELAY_TOKEN=secrets.token_hex(16))
        with patch.object(server, "Relay") as relay, patch.object(
                campus, "key", return_value=self.secret) as key:
            server.main(["--mock", "--db", str(self.db)])
            self.assertEqual(relay.call_args.args[2].source, "mock")
            with self.assertRaises(SystemExit):
                server.main(["--mock", "--provider", "whu"])
            key.assert_not_called()
            server.main(["--live", "--db", str(self.db)])
            planner = relay.call_args.args[2]
            self.assertEqual((planner.source, planner.key), ("whu", self.secret))
            key.assert_called_once_with()
            key.side_effect = ValueError()
            with self.assertRaises(SystemExit):
                server.main(["--live", "--db", str(self.db)])
            self.assertEqual(relay.call_count, 2)
        with self.assertRaises(ValueError):
            server.Planner(self.secret, planner.budget)

    def test_usb_default_probe_and_completion(self):
        os.environ[campus.ENV] = self.secret
        with patch.object(server, "DB", self.db), patch("builtins.input") as ask, \
                patch.object(phone.getpass, "getpass") as password:
            planner = phone.provider()
        ask.assert_not_called()
        password.assert_not_called()
        self.store.assert_not_called()
        response = self.api.return_value.getresponse.return_value.__enter__.return_value
        response.status = 200
        response.read.return_value = json.dumps(completion()).encode()
        with phone_tls.PhoneService(planner) as session:
            self.assertNotIn(self.secret.encode(), session.pairing)
            pair = json.loads(session.pairing)
            self.assertEqual(pair["mode"], "whu")
            phone.probe(session, mock=False)
            self.api.assert_not_called()
            self.assertEqual(post(pair), (200, {**PLAN, "source": "whu"}))
        self.api.assert_called_once_with("maas.whu.edu.cn", timeout=server.PROVIDER_TIMEOUT)
        method, path, raw, headers = self.api.return_value.request.call_args.args
        self.assertEqual((method, path), ("POST", "/v1/chat/completions"))
        self.assertEqual(headers["Authorization"], "Bearer " + self.secret)
        self.assertNotIn(self.secret.encode(), raw)
        body = json.loads(raw)
        self.assertEqual(body["model"], "deepseek-v4-flash")
        self.assertEqual(body["response_format"], {"type": "json_object"})
        self.assertEqual(body["thinking"], {"type": "disabled"})
        self.assertFalse(body["stream"])

    def test_limit_and_redirect_do_not_read_body_switch_or_retry(self):
        budget = server.Usage(self.db, 10)
        planner = server.Planner(self.secret, budget, provider="whu")
        response = self.api.return_value.getresponse.return_value.__enter__.return_value
        response.status = 429
        self.assertEqual(planner.handle(RAW), (429, {"error": "limit"}))
        response.status = 307
        self.assertEqual(planner.handle(RAW), (502, {"error": "unavailable"}))
        self.assertEqual(self.api.call_count, 2)
        response.read.assert_not_called()
        stats = budget.stats(server.today(), diagnostics=True)
        self.assertEqual(stats["attempts"], 2)
        self.assertEqual(stats["failures"]["provider_limit"], 1)
        self.assertEqual(stats["failures"]["provider_http"], 1)
