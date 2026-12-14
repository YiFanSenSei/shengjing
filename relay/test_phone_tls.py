"""Real loopback TLS, synthetic payloads, no external service or live key."""

from base64 import b64decode
from contextlib import closing, redirect_stderr
from http.client import HTTPSConnection
import io
import json
import os
import secrets
import socket
import ssl
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.parse import urlsplit

from . import phone_tls, server
from .test_server import PLAN, RAW, completion


def trust(pair):
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    cert = b64decode(pair["cert"], validate=True)
    context.load_verify_locations(cadata=ssl.DER_cert_to_PEM_cert(cert))
    return context


def client(pair):
    addr = urlsplit(pair["origin"])
    return HTTPSConnection(addr.hostname, addr.port, context=trust(pair), timeout=4)


def post(pair, code=None, answer=RAW):
    with closing(client(pair)) as c:
        c.request("POST", "/v1/plan", answer, {
            "Authorization": "Bearer " + (pair["token"] if code is None else code),
            "Content-Type": "application/json",
        })
        with c.getresponse() as r:
            return r.status, json.loads(r.read())


class PhoneTLSTests(unittest.TestCase):
    def setUp(self):
        outbound = patch.object(server, "HTTPSConnection", side_effect=AssertionError("external HTTPS"))
        self.https = outbound.start()
        self.addCleanup(outbound.stop)

    def test_invalid_listener_config_rejected_without_binding(self):
        for host in ("0.0.0.0", "::", "", "127.1", "127.0.0.2", "localhost", "10.1.2.345", "8.8.8.8",
                     "192.168.1.2:80", "192.169.0.1", "169.254.1.2", "172.15.1.1", 1, None, "172.32.0.0"):
            with self.assertRaises(ValueError):
                phone_tls.PhoneService(server.Planner(), host=host)
        for host in ("10.1.2.3", "192.168.1.25", "172.16.0.1", "172.31.1.25", server.HOST):
            # Validate the address only, never open a LAN port in tests.
            phone_tls.PhoneService(server.Planner(), host, 9443)
        for config in ({"port": -1}, {"port": 443}, {"port": 65536}, {"minutes": 0}, {"minutes": 61},
                       {"minutes": True}, {"minutes": 1.01}, {"port": False}):
            with self.assertRaises(ValueError):
                phone_tls.PhoneService(server.Planner(), **config)

    def test_keytool_failure_cleans_temporary_files_and_filters_environment(self):
        folders = []

        def fail(*cmd, **opts):
            folder = Path(opts["cwd"])
            folders.append(folder)
            self.assertNotIn("DEEPSEEK_API_KEY", opts["env"])
            self.assertNotIn("SHENGJING_RELAY_TOKEN", opts["env"])
            self.assertNotIn("JAVA_TOOL_OPTIONS", opts["env"])
            self.assertTrue(opts["env"]["SJ_TEMP_STORE"] not in cmd[0])
            (folder / "session.p12").touch()
            raise subprocess.SubprocessError()

        with patch.dict(os.environ, dict(DEEPSEEK_API_KEY="unused", SHENGJING_RELAY_TOKEN="unused",
                                         JAVA_TOOL_OPTIONS="unused")), \
                patch.object(subprocess, "run", side_effect=fail), self.assertRaises(RuntimeError):
            with phone_tls.PhoneService(server.Planner()):
                self.fail("unexpected start")
        self.assertEqual(len(folders), 1)
        self.assertFalse(folders[0].exists())

    def test_expiry_during_budget_reservation_aborts_outbound_call(self):
        with tempfile.TemporaryDirectory() as folder:
            usage = server.Usage(Path(folder, "sim.sqlite3"), 5)
            planner = server.Planner(secrets.token_urlsafe(24), usage, provider="deepseek")
            self.assertEqual(planner.handle(RAW, expired=lambda: True)[0], 403)
            self.assertEqual(usage.stats(server.today())["attempts"], 0)
            expired = lambda: usage.stats(server.today())["attempts"] != 0
            self.assertEqual(planner.handle(RAW, expired=expired)[0], 403)
            self.assertEqual(usage.stats(server.today())["attempts"], 1)
            self.https.assert_not_called()

    def test_ephemeral_credentials_exact_tls_and_clean_shutdown(self):
        service = phone_tls.PhoneService(server.Planner(), minutes=2)
        with service:
            pair = json.loads(service.pairing)
            self.assertEqual(set(pair), {"version", "origin", "token", "cert", "expires", "mode"})
            self.assertEqual((pair["version"], pair["origin"], pair["mode"]), (1, service.origin, "mock"))
            self.assertRegex(service.origin, r"^https://127\.0\.0\.1:[0-9]+$")
            self.assertRegex(pair["token"], r"^sj_[A-Za-z0-9_-]{32}$")
            self.assertLessEqual(abs(pair["expires"] - time.time() - 120), 4)
            self.assertFalse(service.expired())
            with closing(client(pair)) as c:
                c.connect()
                self.assertIn(c.sock.version(), ("TLSv1.2", "TLSv1.3"))
                self.assertEqual(c.sock.getpeercert(True), b64decode(pair["cert"]))
                peer = c.sock.getpeercert()
                self.assertEqual(peer["subjectAltName"], (("IP Address", server.HOST),))
                start, end = map(ssl.cert_time_to_seconds, (peer["notBefore"], peer["notAfter"]))
                self.assertEqual(end - start, 86400)
                self.assertLessEqual(start, time.time())
                self.assertGreater(end, pair["expires"])
            with redirect_stderr(io.StringIO()) as log:
                self.assertEqual(post(pair, code="wrong")[0], 401)
                self.assertEqual(post(pair, answer=b"malformed")[0], 400)
                self.assertEqual(post(pair), (200, {**PLAN, "source": "mock"}))
            self.assertEqual(log.getvalue(), "")
            # Hold one connection before TLS and another after the handshake.
            port = urlsplit(service.origin).port
            raw = socket.create_connection((server.HOST, port), timeout=2)
            self.addCleanup(raw.close)
            ready = client(pair)
            self.addCleanup(ready.close)
            ready.connect()
            self.assertEqual(post(pair)[0], 200)
        self.assertTrue(service.expired())
        self.assertEqual(service.pairing, b"")
        self.assert_closed(raw)
        self.assert_closed(ready.sock)
        with self.assertRaises(RuntimeError):
            with service:
                self.fail("reused session")
        self.https.assert_not_called()

    def assert_closed(self, sock):
        sock.settimeout(1)
        try:
            self.assertEqual(sock.recv(1), b"")
        except TimeoutError:
            self.fail("connection not closed on session termination")
        except (ConnectionError, ssl.SSLError):
            pass  # Platforms may reset or close the socket with a TLS alert.

    def test_rotation_rejects_previous_token_and_certificate(self):
        with phone_tls.PhoneService(server.Planner()) as first:
            old = json.loads(first.pairing)
        with phone_tls.PhoneService(server.Planner()) as second:
            pair = json.loads(second.pairing)
            self.assertNotEqual(old["cert"], pair["cert"])
            self.assertNotEqual(old["token"], pair["token"])
            with self.assertRaises(ssl.SSLCertVerificationError):
                post({**pair, "cert": old["cert"]})
            self.assertEqual(post(pair, code=old["token"])[0], 401)
            self.assertEqual(post(pair)[0], 200)

    def test_expiry_after_authenticated_headers_cannot_spend(self):
        with tempfile.TemporaryDirectory() as folder:
            budget = server.Usage(Path(folder, "sim.sqlite3"), 3)
            planner = server.Planner(secrets.token_urlsafe(24), budget, provider="deepseek")
            with patch.object(server, "deepseek", return_value=completion()) as provider, \
                    phone_tls.PhoneService(planner) as service:
                pair = json.loads(service.pairing)
                self.assertEqual(pair["mode"], "live")
                self.assertNotIn(planner.key, service.pairing.decode())
                self.assertEqual(post(pair, code="stale")[0], 401)
                self.assertEqual(provider.call_count, 0)
                self.assertEqual(post(pair)[0], 200)
                with closing(client(pair)) as c:
                    c.putrequest("POST", "/v1/plan")
                    c.putheader("Authorization", "Bearer " + pair["token"])
                    c.putheader("Content-Type", "application/json")
                    c.putheader("Content-Length", str(len(RAW)))
                    c.endheaders()
                    # No time.sleep for the full lifetime. Move only the session clock.
                    with patch.object(phone_tls, "monotonic", return_value=time.monotonic() + 4000):
                        try:
                            c.send(RAW)
                            self.assertEqual(c.getresponse().status, 403)
                        except (ConnectionError, ssl.SSLError):
                            pass
                        self.assertTrue(service.expired())
                        self.assertTrue(service._stop.wait(2))
                self.assertEqual(provider.call_count, 1)
                self.assertEqual(budget.stats(server.today())["attempts"], 1)
            self.https.assert_not_called()


if __name__ == "__main__":
    unittest.main()
