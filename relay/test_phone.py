"""Desktop launcher checks. Hardware is faked; TLS and the in-memory relay are real."""
from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from . import phone, phone_usb, server
from .test_phone_tls import post


class LauncherTests(unittest.TestCase):
    def test_self_test_has_no_phone_or_provider_side_effects(self):
        output = io.StringIO()
        with patch.dict(os.environ, DEEPSEEK_API_KEY="EXAMPLE_UNUSED"), \
                patch.object(phone_usb, "PhoneBridge") as usb, \
                patch.object(server, "deepseek") as provider, redirect_stdout(output):
            phone.self_test()
        usb.assert_not_called()
        provider.assert_not_called()
        self.assertIn("自检通过", output.getvalue())
        self.assertNotIn("EXAMPLE_UNUSED", output.getvalue())
        self.assertNotIn("sj_", output.getvalue())

    def test_mock_usb_auto_teardown(self):
        output = io.StringIO()
        pair = {}

        def inspect(payload, usb):
            self.assertTrue(usb)
            pair.update(json.loads(payload))
            self.assertEqual(pair["mode"], "mock")
            self.assertTrue(pair["origin"].startswith("https://127.0.0.1:"))
            status, reply = post(pair, answer=json.dumps(
                dict(text=phone.EXAMPLE, active=[], scene="NONE")).encode())
            self.assertEqual(status, 200)
            self.assertEqual(reply["source"], "mock")

        with patch.object(phone_usb, "PhoneBridge") as bridge, patch.object(
                phone, "stop_requested", return_value=True), patch.object(
                server, "deepseek") as provider, redirect_stdout(output):
            bridge.return_value.cleanup_warning = ""
            bridge.return_value.__enter__.return_value = bridge.return_value
            bridge.return_value.deliver.side_effect = inspect
            phone.pair_phone(False, False)
            bridge.return_value.__exit__.assert_called_once()
        provider.assert_not_called()
        self.assertNotIn(pair["token"], output.getvalue())
        self.assertNotIn(pair["cert"], output.getvalue())
        with self.assertRaises(OSError):
            post(pair)

    def test_live_preflight_never_charges(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(server, "deepseek") as provider:
            budget = server.Usage(Path(folder) / "usage.sqlite3", 10)
            planner = phone.Sessions("EXAMPLE_PROVIDER", budget, provider="deepseek")
            with phone.phone_tls.PhoneService(planner) as session:
                phone.probe(session, mock=False)
                self.assertEqual(planner.totals(), (0, 0))
            self.assertEqual(budget.stats(server.today())["attempts"], 0)
            provider.assert_not_called()

    def test_decline_payment_or_lan(self):
        with redirect_stdout(io.StringIO()), patch("builtins.input", return_value=""), \
                patch.object(phone.getpass, "getpass") as key:
            with self.assertRaises(SystemExit):
                phone.provider("deepseek")
            with self.assertRaises(SystemExit):
                phone.choose_address(["192.168.1.8"])
            key.assert_not_called()

    def test_wifi_only_offers_lan_choices(self):
        rows = [(None, None, None, None, (ip, 0)) for ip in
                ["127.0.0.1", "192.168.1.8", "192.168.1.8", "169.254.0.1", "203.0.113.3"]]
        with patch.object(phone.socket, "getaddrinfo", return_value=rows):
            self.assertEqual(phone.local_addresses(), ["192.168.1.8"])
        with redirect_stdout(io.StringIO()), patch("builtins.input", return_value="1"):
            self.assertEqual(phone.choose_address(["192.168.1.8"]), "192.168.1.8")
