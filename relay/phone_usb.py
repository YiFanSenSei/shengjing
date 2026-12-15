"""Deliver one short-lived phone session to a single authorized USB device."""
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import shlex
import shutil
import subprocess
import time


_PACKAGE = "org.shengjing.phone"
_CAMPUS_VERSIONS = {b"2.0.0-rc8-assisted", b"2.0.0-rc9-assisted"}
_USB_VERSIONS = {b"2.0.0-beta13-assisted", b"2.0.0-rc1-assisted", b"2.0.0-rc7-assisted"} | _CAMPUS_VERSIONS
_LOCAL = Path(__file__).resolve().parents[1] / "tmp/device-tools/platform-tools/adb.exe"
_LAN = tuple(map(ipaddress.ip_network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))
_DEVICE = "请只连接一部实体手机，打开 USB 调试，解锁并允许此电脑调试。"
_APP = "请先安装声境 RC9 可选联网调试版。正式版不接受电脑配对。"
_PORT = "USB 转发未成功。请检查连接，关闭之前的测试服务后重试。"
_COPY = "配对未写入。请检查 USB 授权和可调试版本。如有旧配对，请先在声境点「忘记电脑配对」。"
_CLEANUP = "连接已断开或配对已更换，无法确认清理。请关闭服务，在手机上忘记旧配对。"
_UNCERTAIN_PORT = "无法确认 USB 转发状态。请关闭服务，拔下并重新连接手机。"


class PhoneError(RuntimeError):
    """Safe to display. Never include a command, device detail or response."""


def _endpoint(data, usb):
    if isinstance(data, bytes) and len(data) <= 4096 and isinstance(usb, bool):
        try:
            doc = json.loads(data.decode("utf-8"))
            if (isinstance(doc, dict) and set(doc) == {"version", "origin", "expires", "mode", "token", "cert"}
                    and type(doc["version"]) is int and doc["version"] == 1
                    and doc["mode"] in ("mock", "live", "whu") and type(doc["expires"]) is int
                    and time.time() < doc["expires"] <= time.time() + 3900
                    and re.fullmatch(r"sj_[a-zA-Z0-9_-]{32}", doc["token"])
                    and re.fullmatch(r"[A-Za-z0-9+/]+={0,2}", doc["cert"])):
                match = re.fullmatch(r"https://([0-9.]+):([1-9][0-9]{3,4})", doc["origin"])
                if match:
                    ip = ipaddress.IPv4Address(match[1])
                    valid = str(ip) == "127.0.0.1" if usb else any(ip in net for net in _LAN)
                    if valid and 1024 <= int(match[2]) <= 65535:
                        return "tcp:" + match[2]
        except (TypeError, ValueError, RecursionError):
            pass
    raise PhoneError("配对内容、连接方式或有效期异常。请重新启动测试服务。")


# run-as changes directory to the app's private data directory. Never use shared
# storage, public intents, credentials in argv, or a global adb reverse reset.
_BASE = """set -eu
umask 077
case "$(pwd -P)" in
  /data/user/0/org.shengjing.phone|/data/data/org.shengjing.phone) ;;
  *) exit 20 ;;
esac
[ ! -L files ] || exit 21
target=files/phone-session.json
"""
_EMPTY = """
[ ! -e "$target" ] && [ ! -L "$target" ] || exit 22
"""
_WRITE = _EMPTY + """
mkdir -p files
set -C
: > "$tmp"
trap 'rm -f "$tmp"' 0
cat >> "$tmp"
[ "$(sha256sum < "$tmp" | cut -d ' ' -f 1)" = "$expected" ] || exit 23
ln "$tmp" "$target"
sha256sum "$target"
"""
_ERASE = """
if [ -f "$tmp" ] && [ ! -L "$tmp" ]; then rm "$tmp"; fi
if [ ! -e "$target" ] && [ ! -L "$target" ]; then exit 0; fi
[ -f "$target" ] && [ ! -L "$target" ] || exit 24
[ "$(sha256sum < "$target" | cut -d ' ' -f 1)" = "$expected" ] || exit 25
rm "$target"
"""


class PhoneBridge:
    """Single-use. Cleanup never silently switches to another phone after a disconnect."""

    def __init__(self):
        self.cleanup_warning = ""
        self._transport = None
        self._forward = self._receipt = None
        self._closed = False

    def _run(self, *arguments, message=_DEVICE, data=b""):
        # Keep local provider credentials and trace flags out of adb and its daemon.
        env = {k: v for k, v in os.environ.items() if k.upper() not in {
            "DEEPSEEK_API_KEY", "WHU_API_KEY", "SHENGJING_RELAY_TOKEN", "ANDROID_SERIAL", "ADB_TRACE",
            "ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS", "ANDROID_ADB_SERVER_PORT",
        }}
        try:
            result = subprocess.run([self._adb, *arguments], input=data, capture_output=True,
                                    env=env, timeout=10, check=False)
            if result.returncode == 0:
                return result.stdout.strip()
        except (OSError, subprocess.SubprocessError):
            if "--no-rebind" in arguments:
                # The command may have reached the phone without an acknowledgement.
                # Without proof of ownership, never remove a possibly unrelated mapping.
                self.cleanup_warning = _UNCERTAIN_PORT
        raise PhoneError(message)

    def _device(self, *args, **kwargs):
        return self._run("-t", self._transport, *args, **kwargs)

    def __enter__(self):
        if self._closed or self._transport:
            raise PhoneError("请重新启动一次配对。")
        self._adb = str(_LOCAL) if os.name == "nt" and _LOCAL.is_file() else shutil.which("adb")
        if not self._adb:
            raise PhoneError("未找到 ADB。请先安装 Android 平台工具。")
        # Windows may omit the usb: column. -d selects only USB, -t pins this
        # connection for all subsequent actions including cleanup.
        serial = self._run("-d", "get-serialno")
        listing = self._run("devices", "-l").splitlines()
        devices = [line.split() for line in listing if line.strip() and not line.startswith(b"List of devices")]
        if (len(devices) != 1 or devices[0][:2] != [serial, b"device"] or
                not re.fullmatch(rb"[\w.-]+", serial) or serial.startswith(b"emulator-") or
                b"_adb-tls-" in serial or serial == b"unknown"):
            raise PhoneError(_DEVICE)
        ids = [v for v in devices[0] if re.fullmatch(rb"transport_id:[1-9]\d*", v)]
        if len(ids) != 1:
            raise PhoneError(_DEVICE)
        self._transport = ids[0].split(b":")[1].decode("ascii")
        self._fingerprint = hashlib.sha256(serial).digest()
        self._check_phone()
        self._version = self._check_app()
        return self

    def _check_app(self):
        package = self._device("shell", "-T", "dumpsys", "package", _PACKAGE, message=_APP)
        versions = re.findall(rb"(?m)^[ \t]*versionName=([^\r\n]*)\r?$", package)
        if (not re.search(rb"(?m)^\s*Package \[org\.shengjing\.phone\]", package)
                or len(versions) != 1 or versions[0] not in _USB_VERSIONS):
            raise PhoneError(_APP)
        return versions[0]

    def _check_phone(self):
        if hashlib.sha256(self._device("get-serialno")).digest() != self._fingerprint:
            raise PhoneError(_DEVICE)

    def _routes(self, port):
        rows = self._device("reverse", "--list", message=_PORT).splitlines()
        return [p[-1] for r in rows if len(p := r.split()) >= 2 and p[-2] == port.encode()]

    def _private(self, script, data=b""):
        expected, tag = self._receipt or ("", "")
        # Only locally generated hex and a SHA-256 checksum enter this script.
        source = _BASE + (f"tmp=files/.sj-{tag}.part\nexpected={expected}\n" if tag else "") + script
        cmd = f"run-as {_PACKAGE} /system/bin/sh -c " + shlex.quote(source)
        return self._device("shell", "-T", cmd, message=_COPY, data=data)

    def deliver(self, pairing, usb=True):
        if self._closed or not self._transport or self._receipt or self._forward:
            raise PhoneError("请重新启动一次配对。")
        port = _endpoint(pairing, usb)
        if json.loads(pairing)["mode"] == "whu" and self._version not in _CAMPUS_VERSIONS:
            raise PhoneError("校内模型配对需要 RC8 或 RC9 可选联网调试版，请先升级。")
        self._check_phone()
        # The app may have been reinstalled during local service setup.
        if self._check_app() != self._version:
            raise PhoneError(_APP)
        self._private(_EMPTY)
        if usb:
            if self._routes(port):
                raise PhoneError(_PORT)
            self._device("reverse", "--no-rebind", port, port, message=_PORT)
            self._forward = port
            if self._routes(port) != [port.encode()]:
                raise PhoneError(_PORT)
        # Link a fully received file into place without replacing another session.
        digest = hashlib.sha256(pairing).hexdigest()
        self._receipt = (digest, secrets.token_hex(12))
        proof = self._private(_WRITE, pairing).split()
        if proof != [digest.encode(), b"files/phone-session.json"]:
            raise PhoneError(_COPY)

    def __exit__(self, *exc):
        self._closed = True
        try:
            self._check_phone()
        except PhoneError:
            self.cleanup_warning = _CLEANUP
            return
        if self._receipt:
            try:
                self._private(_ERASE)
            except PhoneError:
                self.cleanup_warning = _CLEANUP
        if self._forward:
            try:
                if self._routes(self._forward) == [self._forward.encode()]:
                    self._device("reverse", "--remove", self._forward)
            except PhoneError:
                self.cleanup_warning = _CLEANUP
