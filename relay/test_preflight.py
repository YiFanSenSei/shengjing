"""No provider, server account, service credentials or external sockets needed."""

from contextlib import redirect_stderr, redirect_stdout
from hashlib import sha256
import io
import json
import os
from pathlib import Path
import secrets
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from . import access, preflight, server
from .test_server import RAW, completion


class CloudTests(unittest.TestCase):
    def setUp(self):
        folder = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(folder).resolve()
        self.db = self.root / "ledger.sqlite3"
        self.zip = self.root / "out" / "relay.zip"
        self.value = secrets.token_hex(24)
        self.file = self.root / "deepseek"
        self.file.write_text(self.value + "\n", encoding="ascii")
        self.file.chmod(0o600)
        self.enterContext(patch.dict(os.environ, {"CREDENTIALS_DIRECTORY": str(self.root)}, clear=True))
        self.https = self.enterContext(patch.object(server, "HTTPSConnection", side_effect=AssertionError()))

    def tearDown(self):
        self.https.assert_not_called()

    def test_isolated_loopback_and_allowlisted_archive(self):
        os.environ["DEEPSEEK_API_KEY"] = self.value
        os.environ["WHU_API_KEY"] = self.value
        os.environ["SHENGJING_RELAY_TOKEN"] = self.value
        with patch.object(server, "_provider_key", side_effect=AssertionError()) as read_key, \
                patch.object(server, "DB", self.db), patch.object(access, "DB", self.db), \
                redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()) as err:
            self.assertEqual(preflight.main(["--bundle", str(self.zip)]), 0)
            read_key.assert_not_called()
        self.assertFalse(self.db.exists())
        self.assertEqual(err.getvalue(), "")
        report = json.loads(out.getvalue())
        self.assertEqual((report["ok"], report["mode"], report["provider_calls"]), (True, "offline", 0))
        self.assertEqual(len(set(report["checks"])), 9)
        self.assertEqual(report["sha256"], sha256(self.zip.read_bytes()).hexdigest())
        self.assertEqual(preflight._publish(self.zip), report["sha256"])
        self.assertNotIn(self.value, out.getvalue())
        with ZipFile(self.zip) as archive:
            names = archive.namelist()
            self.assertEqual(names, [*preflight.FILES, "SHA256SUMS"])
            self.assertEqual(len(names), 12)
            self.assertIn("relay/campus.py", names)
            self.assertIn("relay/deploy/10-campus.conf.ini", names)
            for line in archive.read("SHA256SUMS").decode().splitlines():
                digest, name = line.split("  ")
                data = archive.read(name)
                self.assertEqual(sha256(data).hexdigest(), digest)
                self.assertNotIn(self.value.encode(), data)
                self.assertNotIn(b"\r", data)
                self.assertEqual(archive.getinfo(name).external_attr >> 16, 0o100644)

    def test_blocked_or_failed_check_never_publishes_or_echoes(self):
        with patch.object(preflight, "_post", side_effect=OSError(self.value)), \
                redirect_stdout(io.StringIO()) as out, redirect_stderr(io.StringIO()) as err:
            self.assertEqual(preflight.main(["--bundle", str(self.zip)]), 1)
        self.assertFalse(self.zip.exists())
        self.assertNotIn(self.value, out.getvalue() + err.getvalue())
        self.assertFalse(json.loads(out.getvalue())["ok"])
        with patch.object(server, "HOST", "0.0.0.0"), patch.object(server, "Relay") as relay:
            with self.assertRaises(ValueError):
                preflight._exercise(self.db, [])
            relay.assert_not_called()

    def test_untouched_existing_files_and_reproducible_bundle(self):
        self.zip.parent.mkdir()
        self.zip.write_bytes(b"keep")
        with self.assertRaises(ValueError):
            preflight._publish(self.zip)
        self.assertEqual(self.zip.read_bytes(), b"keep")
        with self.assertRaises(ValueError):
            preflight._publish(self.root / "out" / "app.py")
        # Deployment content is identical between Windows and Linux checkouts.
        for name in preflight.FILES:
            source = self.root / name
            source.parent.mkdir(exist_ok=True, parents=True)
            source.write_text((preflight.ROOT / name).read_text(encoding="utf8"), encoding="utf8", newline="\r\n")
        self.assertEqual(preflight._archive(self.root), preflight._archive(preflight.ROOT))

    def test_deployment_defaults_and_rollback_share_only_the_ledger(self):
        folder = preflight.ROOT / "relay" / "deploy"
        unit = (folder / "shengjing.service.ini").read_text(encoding="utf8")
        live = (folder / "10-live.conf.ini").read_text(encoding="utf8")
        campus = (folder / "10-campus.conf.ini").read_text(encoding="utf8")
        nginx = (folder / "nginx.conf.ini").read_text(encoding="utf8")
        self.assertIn("--team --mock", unit)
        self.assertNotIn("--live", unit)
        self.assertNotIn("LoadCredential", unit)
        for provider, override in (("deepseek", live), ("whu", campus)):
            credentials = [line for line in override.splitlines() if line.startswith("LoadCredential=")]
            self.assertEqual(credentials, [f"LoadCredential={provider}:/etc/shengjing/{provider}"])
            for flag in ("--team --live", "--systemd-key", "--daily-limit 5", f"--provider {provider}"):
                self.assertIn(flag, override)
        for service in (unit, live, campus):
            self.assertIn("--db /var/lib/shengjing/usage.sqlite3", service)
            self.assertIn("--port 8787", service)
        self.assertEqual(server.HOST, "127.0.0.1")
        for line in ("listen 127.0.0.1:9443 ssl;", "proxy_pass http://127.0.0.1:8787;",
                     "location ~ ^/v1/(access|plan)$", "access_log off;", "proxy_next_upstream off;",
                     "proxy_set_header Authorization $http_authorization;", "proxy_cache off;",
                     "client_max_body_size 4096;"):
            self.assertIn(line, nginx)

    def test_team_credential_requires_explicit_live_and_does_not_log(self):
        args = ["--team", "--systemd-key", "--db", str(self.db)]
        with patch.object(server, "Relay") as relay, redirect_stderr(io.StringIO()) as err, \
                redirect_stdout(io.StringIO()) as out:
            for extra in ([], ["--stats"], ["--mock"]):
                with self.assertRaises(SystemExit):
                    server.main(args + extra)
            with self.assertRaises(SystemExit):
                server.main(["--live", "--systemd-key"])
            relay.assert_not_called()
            server.main([*args, "--live", "--provider", "deepseek", "--daily-limit", "5"])
            planner = relay.call_args.args[2]
            self.assertEqual(planner.key, self.value)
            self.assertEqual(planner.budget.limit, 5)
            self.assertIsNone(relay.call_args.args[1])
            self.assertNotIn(self.value, out.getvalue() + err.getvalue())

    def test_systemd_uses_only_the_selected_file_and_never_a_personal_key(self):
        args = ["--team", "--live", "--systemd-key", "--db", str(self.db)]
        campus = self.root / "whu"
        value = secrets.token_hex(24)
        with patch.object(server.campus, "key", side_effect=AssertionError("personal key")), \
                patch.object(server, "Relay") as relay, redirect_stderr(io.StringIO()) as err, \
                redirect_stdout(io.StringIO()) as out:
            # A pre-existing direct-service credential cannot authorize the new default.
            with self.assertRaises(SystemExit):
                server.main(args)
            relay.assert_not_called()
            campus.write_bytes((value + "\r\n").encode("ascii"))
            campus.chmod(0o600)
            server.main(args)
            planner = relay.call_args.args[2]
            self.assertEqual((planner.source, planner.key), ("whu", value))
            self.assertEqual(server._provider_key(True, provider="deepseek"), self.value)
            for key in ("WHU_API_KEY", "DEEPSEEK_API_KEY"):
                with patch.dict(os.environ, {key: self.value}):
                    for provider in ("whu", "deepseek"):
                        with self.subTest(key=key, provider=provider), self.assertRaises(ValueError):
                            server._provider_key(True, provider=provider)
            self.file.unlink()
            with self.assertRaises(ValueError):
                server._provider_key(True, provider="deepseek")
            self.assertEqual(server._provider_key(True, provider="whu"), value)
            for secret in (value, self.value):
                self.assertNotIn(secret, out.getvalue() + err.getvalue())

    def test_reject_ambiguous_missing_or_malformed_service_credential(self):
        os.environ["DEEPSEEK_API_KEY"] = self.value
        with self.assertRaises(ValueError):
            server._provider_key(True, provider="deepseek")
        del os.environ["DEEPSEEK_API_KEY"]
        for raw in (b"", b"short", b"\xff" * 20, b"x" * 513, b"x" * 16 + b"\n\n", b"x" * 16 + b" y",
                    b"sj_m_" + b"x" * 32, b"sj_l_" + b"x" * 32, b"sj_w_" + b"x" * 32):
            self.file.write_bytes(raw)
            with self.assertRaises(ValueError):
                server._provider_key(True, provider="deepseek")
        self.file.write_bytes(self.value.encode() + b"\r\n")
        self.assertEqual(server._provider_key(True, provider="deepseek"), self.value)
        if os.name == "posix":
            self.file.chmod(0o644)
            with self.assertRaises(ValueError):
                server._provider_key(True, provider="deepseek")
        self.file.unlink()
        with self.assertRaises(ValueError):
            server._provider_key(True, provider="deepseek")
        del os.environ["CREDENTIALS_DIRECTORY"]
        with self.assertRaises(ValueError):
            server._provider_key(True, provider="deepseek")

    def test_in_flight_pair_expiry_discards_reply_but_retains_usage(self):
        budget = server.Usage(self.db, 1)
        planner = server.Planner(self.value, budget, provider="deepseek")
        with patch.object(planner, "_provider", return_value=completion()) as provider:
            self.assertEqual(planner.handle(RAW, expired=lambda: provider.called), (403, {"error": "expired"}))
        provider.assert_called_once()
        stats = budget.stats(server.today(), diagnostics=True)
        self.assertEqual((stats["attempts"], stats["valid"], stats["metered"]), (1, 0, 1))
        self.assertEqual(stats["failures"]["expired"], 1)


if __name__ == "__main__":
    unittest.main()
