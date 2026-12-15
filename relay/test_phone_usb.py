"""No device or adb is used. The fake accepts only the app-scoped bridge operations."""
import hashlib
import json
import os
from pathlib import Path
import shlex
import subprocess
import time
import unittest
from unittest.mock import patch

from relay import phone_usb as usb


def fixture(host="127.0.0.1", **changes):
    doc = {"version": 1, "origin": "https://" + host + ":33789",
           "expires": int(time.time()) + 1000, "mode": "mock",
           "token": "sj_" + "A" * 32, "cert": "YWJj"}
    return json.dumps({**doc, **changes}).encode()


class MockAdb:
    serial = b"SYNTHETIC_DEVICE"
    listing = b"List of devices attached\nSYNTHETIC_DEVICE device product:demo transport_id:4\n"
    package = b"  Package [org.shengjing.phone] (1):\n    versionName=2.0.0-rc1-assisted\n"
    route = None
    session = None
    fault = None

    def __init__(self):
        self.commands = []
        self.writes = []

    def __call__(self, command, *, input, env, timeout, capture_output, check):
        assert not {"WHU_API_KEY", "DEEPSEEK_API_KEY", "SHENGJING_RELAY_TOKEN"}.intersection(env)
        assert "ADB_TRACE" not in env and "ADB_SERVER_SOCKET" not in env
        assert timeout > 0 and capture_output and not check
        args = command[1:]
        self.commands.append(args)
        assert "sj_" + "A" * 32 not in repr(command)
        assert "SYNTHETIC_DEVICE" not in repr(command)
        assert "--remove-all" not in args

        def result(body=b"", status=0):
            return subprocess.CompletedProcess(command, status, body, b"Private stderr")

        if args == ["-d", "get-serialno"]:
            return result(self.serial)
        if args == ["devices", "-l"]:
            return result(self.listing)
        assert args[:2] == ["-t", "4"]
        args = args[2:]
        if args == ["get-serialno"]:
            if self.fault == "unplugged":
                raise OSError("Private connection details")
            return result(self.serial)
        if args == ["shell", "-T", "dumpsys", "package", "org.shengjing.phone"]:
            return result(self.package)
        if args == ["reverse", "--list"]:
            return result(b"UsbFfs tcp:33789 " + self.route + b"\n" if self.route else b"")
        if args == ["reverse", "--no-rebind", "tcp:33789", "tcp:33789"]:
            if self.fault == "reverse timeout":
                raise subprocess.TimeoutExpired("private", timeout)
            if self.fault == "in use":
                self.route = b"tcp:33789"
                return result(status=1)
            assert self.route is None
            self.route = b"tcp:33789"
            return result()
        if args == ["reverse", "--remove", "tcp:33789"]:
            assert self.route == b"tcp:33789"
            self.route = None
            return result()
        assert args[:2] == ["shell", "-T"] and len(args) == 3
        argv = shlex.split(args[2])
        assert argv[:-1] == ["run-as", "org.shengjing.phone", "/system/bin/sh", "-c"]
        script = argv[-1]
        assert script.startswith(usb._BASE)
        assert "/sdcard" not in script and "/data/local/tmp" not in script
        assert "target=files/phone-session.json" in script and "[ ! -L files ]" in script
        if self.fault == "selinux":
            return result(b"private message", 1)
        if script.endswith(usb._WRITE):
            assert self.session is None
            assert input and hashlib.sha256(input).hexdigest() in script
            assert 'ln "$tmp" "$target"' in script and 'cat >> "$tmp"' in script
            assert 'trap ' in script and 'umask 077' in script
            self.writes.append(input)
            if self.fault == "truncated":
                return result(status=23)
            self.session = input
            if self.fault == "timeout":
                raise subprocess.TimeoutExpired("sensitive", timeout, output=input)
            if self.fault == "bad digest":
                return result(b"unexpected")
            return result(hashlib.sha256(input).hexdigest().encode() + b"  files/phone-session.json\n")
        assert not input
        if script.endswith(usb._ERASE):
            assert 'sha256sum < "$target"' in script and 'rm "$target"' in script
            if self.session and hashlib.sha256(self.session).hexdigest() not in script:
                return result(status=25)
            self.session = None
            return result()
        assert script.endswith(usb._EMPTY)
        return result(status=22 if self.session else 0)


class BridgeTests(unittest.TestCase):
    def setUp(self):
        self.adb = MockAdb()
        self.enterContext(patch.dict(os.environ, WHU_API_KEY="fake", DEEPSEEK_API_KEY="fake",
                                     SHENGJING_RELAY_TOKEN="fake",
                                     ADB_TRACE="all", ADB_SERVER_SOCKET="tcp:server"))
        self.enterContext(patch.object(usb.shutil, "which", return_value="ADB"))
        self.enterContext(patch.object(usb.subprocess, "run", side_effect=self.adb))

    def test_usb_session_no_rebind_and_private_delivery(self):
        pairing = fixture()
        with usb.PhoneBridge() as bridge:
            bridge.deliver(pairing)
            self.assertEqual(self.adb.writes, [pairing])
            self.assertEqual(self.adb.route, b"tcp:33789")
            self.assertEqual(self.adb.session, pairing)
            with self.assertRaises(usb.PhoneError):
                bridge.deliver(pairing)
        self.assertIsNone(self.adb.route)
        self.assertIsNone(self.adb.session)
        self.assertEqual("", bridge.cleanup_warning)

    def test_lan_still_pairs_over_usb_without_reverse(self):
        for host in ("192.168.1.2", "10.0.0.7", "172.31.0.8"):
            with usb.PhoneBridge() as bridge:
                bridge.deliver(fixture(host), usb=False)
                self.assertTrue(self.adb.session)
            self.assertIsNone(self.adb.session)
        self.assertFalse(any("reverse" in c for c in self.adb.commands))

    def test_campus_pairing_requires_a_known_campus_build_before_forward_or_write(self):
        for version in (b"beta13", b"rc1", b"rc7"):
            self.adb.package = MockAdb.package.replace(b"rc1", version)
            with self.subTest(version=version), usb.PhoneBridge() as bridge:
                with self.assertRaisesRegex(usb.PhoneError, "RC8"):
                    bridge.deliver(fixture(mode="whu"))
                with self.assertRaisesRegex(usb.PhoneError, "RC8"):
                    bridge.deliver(fixture("192.168.1.2", mode="whu"), usb=False)
        self.assertFalse(self.adb.writes)
        self.assertFalse(any("reverse" in c for c in self.adb.commands))
        for version in (b"rc8", b"rc9"):
            self.adb.package = MockAdb.package.replace(b"rc1", version)
            self.adb.writes.clear()
            with self.subTest(version=version), usb.PhoneBridge() as bridge:
                with self.assertRaises(usb.PhoneError):
                    bridge.deliver(fixture(mode="other"))
                pairing = fixture(mode="whu")
                bridge.deliver(pairing)
                self.assertEqual(self.adb.writes, [pairing])
                self.assertEqual(self.adb.route, b"tcp:33789")
            self.assertIsNone(self.adb.session)
            self.assertIsNone(self.adb.route)

    def test_recent_assisted_builds_keep_mock_and_direct_modes(self):
        for version in (b"rc7", b"rc8", b"rc9"):
            self.adb.package = MockAdb.package.replace(b"rc1", version)
            for mode in ("mock", "live"):
                with self.subTest(version=version, mode=mode), usb.PhoneBridge() as bridge:
                    pairing = fixture(mode=mode)
                    bridge.deliver(pairing)
                    self.assertEqual(self.adb.session, pairing)
                self.assertIsNone(self.adb.session)
                self.assertIsNone(self.adb.route)

    def test_no_adb(self):
        with patch.object(usb.shutil, "which", return_value=None), patch.object(Path, "is_file", return_value=False):
            with self.assertRaises(usb.PhoneError):
                with usb.PhoneBridge():
                    self.fail("unexpected bridge")

    def test_require_single_physical_authorized_usb(self):
        for serial, listing in (
            (b"emulator-5554", b"emulator-5554 device transport_id:4"),
            (b"wifi:51232", b"wifi:51232 device transport_id:4"),
            (b"abc", b"abc unauthorized transport_id:4"),
            (b"abc", b"abc device transport_id:4\nxyz device transport_id:8"),
            (b"abc", b"xyz device transport_id:4"),
            (b"abc", b"abc device"),
        ):
            self.adb.serial, self.adb.listing = serial, listing
            with self.assertRaises(usb.PhoneError):
                with usb.PhoneBridge():
                    self.fail("unexpected device")
        self.assertFalse(any("shell" in c for c in self.adb.commands))

    def test_beta13_still_works_but_never_switch_build_during_setup(self):
        self.adb.package = MockAdb.package.replace(b"rc1", b"beta13")
        with usb.PhoneBridge() as bridge:
            bridge.deliver(fixture())
        self.assertEqual(len(self.adb.writes), 1)
        with usb.PhoneBridge() as bridge:
            self.adb.package = MockAdb.package
            with self.assertRaises(usb.PhoneError):
                bridge.deliver(fixture())
        self.assertEqual(len(self.adb.writes), 1)
        self.assertIsNone(self.adb.route)

    def test_reject_non_assisted_variants_and_other_packages(self):
        for package in (b"", MockAdb.package.replace(b"-assisted", b""),
                        MockAdb.package.replace(b"phone", b"other"),
                        MockAdb.package.replace(b"rc1", b"beta12"),
                        MockAdb.package.replace(b"rc1", b"rc2"),
                        MockAdb.package.replace(b"rc1", b"rc10"),
                        MockAdb.package.replace(b"rc1", b"rc9a"),
                        MockAdb.package.replace(b"assisted", b"connected"),
                        MockAdb.package.replace(b"assisted", b"assisted-debug"),
                        MockAdb.package.replace(b"assisted", b"assisted extra"),
                        MockAdb.package + b"    versionName=2.0.0-beta13-assisted\n"):
            self.adb.package = package
            with self.assertRaises(usb.PhoneError):
                with usb.PhoneBridge():
                    self.fail("wrong package")
        self.assertFalse(self.adb.writes)

    def test_refuse_bad_pairing_before_any_change(self):
        with usb.PhoneBridge() as bridge:
            for payload, cable in [(b"{", True), (fixture("0.0.0.0"), False),
                                   (fixture("192.168.0.2"), True), (fixture(), False),
                                   (fixture("172.32.1.2"), False), (fixture("8.8.8.8"), False),
                                   (fixture(expires=1), True), (fixture(token="invalid"), True),
                                   (fixture(origin="http://127.0.0.1:8787"), True)]:
                with self.assertRaises(usb.PhoneError):
                    bridge.deliver(payload, cable)
        self.assertFalse(self.adb.writes)
        self.assertFalse(any("reverse" in c for c in self.adb.commands))

    def test_existing_pairing_or_mapping_is_preserved(self):
        self.adb.session = fixture()
        with self.assertRaises(usb.PhoneError):
            with usb.PhoneBridge() as bridge:
                bridge.deliver(self.adb.session)
        self.assertTrue(self.adb.session)
        self.adb.session = None
        self.adb.route = b"tcp:49123"
        with self.assertRaises(usb.PhoneError):
            with usb.PhoneBridge() as bridge:
                bridge.deliver(fixture())
        self.assertEqual(self.adb.route, b"tcp:49123")
        self.adb.route = None
        self.adb.fault = "in use"
        with self.assertRaises(usb.PhoneError):
            with usb.PhoneBridge() as bridge:
                bridge.deliver(fixture())
        self.assertEqual(self.adb.route, b"tcp:33789")
        self.assertFalse(self.adb.writes)

    def test_sanitized_transfer_errors_roll_back(self):
        for self.adb.fault in ("selinux", "truncated", "bad digest", "timeout"):
            with self.assertRaises(usb.PhoneError) as error:
                with usb.PhoneBridge() as bridge:
                    bridge.deliver(fixture())
            self.assertIsNone(self.adb.route)
            self.assertIsNone(self.adb.session)
            self.assertNotRegex(str(error.exception), "SYNTHETIC|[Pp]rivate|sensitive|sj_")
            self.assertIsNone(error.exception.__context__)

    def test_unconfirmed_port_or_changed_app_stops_before_writing(self):
        self.adb.fault = "reverse timeout"
        with self.assertRaises(usb.PhoneError):
            with usb.PhoneBridge() as bridge:
                bridge.deliver(fixture())
        self.assertTrue(bridge.cleanup_warning)
        self.assertFalse(any("--remove" in args for args in self.adb.commands))
        self.adb.fault = None
        with self.assertRaises(usb.PhoneError):
            with usb.PhoneBridge() as bridge:
                self.adb.package = MockAdb.package.replace(b"-assisted", b"")
                bridge.deliver(fixture())
        self.assertFalse(self.adb.writes)

    def test_disconnect_and_replacement_never_target_another_session(self):
        with usb.PhoneBridge() as bridge:
            bridge.deliver(fixture())
            self.adb.route = b"tcp:9999"
            self.adb.session = b"replacement"
        self.assertEqual(self.adb.session, b"replacement")
        self.assertEqual(self.adb.route, b"tcp:9999")
        self.assertTrue(bridge.cleanup_warning)
        self.adb.session = self.adb.route = None
        with usb.PhoneBridge() as bridge:
            bridge.deliver(fixture())
            self.adb.fault = "unplugged"
        self.assertTrue(bridge.cleanup_warning)
        self.assertNotIn("Private", bridge.cleanup_warning)
        self.assertNotIn("SYNTHETIC", bridge.cleanup_warning)
        self.assertNotIn("sj_", bridge.cleanup_warning)
        self.assertTrue(self.adb.session)
