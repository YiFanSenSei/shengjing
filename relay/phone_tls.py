"""Short-lived local HTTPS endpoint for one paired phone. No persistent TLS key."""

from base64 import b64encode
from contextlib import suppress
from ipaddress import IPv4Address, IPv4Network
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import ssl
import subprocess
import tempfile
from threading import Event, Lock, Thread, Timer
from time import monotonic, time

from . import server


_PRIVATE = tuple(map(IPv4Network, ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")))


def _check_host(host):
    if not isinstance(host, str):
        raise ValueError("Expected a literal IPv4 address")
    ip = IPv4Address(host)
    if str(ip) != host or (host != server.HOST and not any(ip in network for network in _PRIVATE)):
        raise ValueError("Only loopback or an explicit private IPv4 address is supported")


def _certificate(host):
    """Use the installed JDK, transient files and a fresh SSLContext per pairing."""
    tool = shutil.which("keytool")
    if not tool:
        raise RuntimeError("Add a trusted JDK 17 or newer to PATH")
    tool = Path(tool).resolve()
    java = tool.with_name("java" + tool.suffix)
    export = Path(__file__).resolve().with_name("ExportKey.java")
    # Neither the provider key nor java startup flags should reach the children.
    env = {k: v for k, v in os.environ.items()
           if k.upper() in ("SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL")}
    env["SJ_TEMP_STORE"] = secrets.token_urlsafe(32)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.options |= ssl.OP_NO_TICKET
    if ssl.HAS_TLSv1_3:
        context.num_tickets = 0
    with tempfile.TemporaryDirectory(prefix="sj-pair-") as folder:
        def run(*cmd):
            try:
                subprocess.run(cmd, cwd=folder, env=env, timeout=25, check=True,
                               stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            except (OSError, subprocess.SubprocessError):
                raise RuntimeError("Could not create the temporary TLS certificate with this JDK") from None

        run(tool, "-genkeypair", "-alias", "phone", "-storetype", "PKCS12", "-keystore", "session.p12",
            "-storepass:env", "SJ_TEMP_STORE", "-keyalg", "EC", "-groupname", "secp256r1",
            "-sigalg", "SHA256withECDSA", "-dname", "CN=Shengjing local pairing",
            "-startdate", "-2M", "-validity", "1", "-ext", "SAN=IP:" + host,
            "-ext", "BC:c=ca:false", "-ext", "KU:c=digitalSignature", "-ext", "EKU=serverAuth")
        pem = Path(folder, "session.pem")
        pem.touch(mode=0o600, exist_ok=False)
        run(java, "-Dfile.encoding=UTF-8", export)
        cert = Path(folder, "leaf.pem")
        context.load_cert_chain(cert, pem)
        pem.unlink()
        der = ssl.PEM_cert_to_DER_cert(cert.read_text(encoding="ascii"))
    return context, der


def _interrupt(conn):
    with suppress(OSError):
        conn.shutdown(socket.SHUT_RDWR)
    conn.close()


class _PairedRelay(server.Relay):
    # Disallow accidental sharing of a listening address on Windows.
    allow_reuse_address = False
    timeout = 0.15

    def __init__(self, host, port, token, planner, context, expired):
        self.host = host
        self.context = context
        self.expired = expired
        self._lock = Lock()
        self._connections = set()
        super().__init__(port, token, planner)

    def _address(self, port):
        return self.host, port

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        # Avoid HTTPServer's reverse lookup of LAN addresses.
        self.socket.bind(self.server_address)
        self.server_address = self.socket.getsockname()
        self.server_name, self.server_port = self.server_address

    def finish_request(self, request, client_address):
        # This runs inside one of Relay's eight bounded workers. A slow handshake
        # must never stall accept(), the expiry clock or the rest of the phone.
        if self.expired():
            return
        with self.context.wrap_socket(request, server_side=True, do_handshake_on_connect=False) as conn:
            with self._lock:
                if self.expired():
                    return
                self._connections.add(conn)
            deadline = Timer(18, _interrupt, (conn,))
            deadline.daemon = True
            try:
                deadline.start()
                conn.settimeout(3)
                conn.do_handshake()
                if not self.expired():
                    super().finish_request(conn, client_address)
                    # A rejected token can leave an unread request body. Send TLS
                    # close_notify so an immediate close does not truncate the reply.
                    with suppress(OSError):
                        conn.settimeout(0.25)
                        conn.unwrap().close()
            finally:
                deadline.cancel()
                with self._lock:
                    self._connections.discard(conn)

    def interrupt(self):
        with self._lock:
            for conn in list(self._connections):
                _interrupt(conn)


class PhoneService:
    """A single-use context manager. Pairing bytes are a secret, not log output."""

    def __init__(self, planner, host=server.HOST, port=0, minutes=30):
        _check_host(host)
        if type(port) is not int or (port != 0 and not 1024 <= port <= 65535):
            raise ValueError("Expected port 0 or 1024..65535")
        if type(minutes) is not int or not 1 <= minutes <= 60:
            raise ValueError("Expected 1..60 minutes")
        self._planner = planner
        self._host, self._port, self._seconds = host, port, minutes * 60
        self._stop = Event()
        self._thread = None
        self.pairing = b""
        self.origin = ""
        self._end = self._expires = 0

    @property
    def mode(self):
        # Version 1 used "live" exclusively for the direct DeepSeek service.
        return "live" if self._planner.source == "deepseek" else self._planner.source

    def expired(self):
        # A wall-clock change may shorten but cannot extend a session.
        return self._stop.is_set() or monotonic() >= self._end or time() >= self._expires

    def _serve(self, relay):
        try:
            while not self.expired():
                relay.handle_request()
        finally:
            self._stop.set()
            self.pairing = b""
            relay.interrupt()
            relay.server_close()

    def __enter__(self):
        if self._thread is not None or self._stop.is_set():
            raise RuntimeError("Use a new PhoneService for each session")
        context, cert = _certificate(self._host)
        token = "sj_" + secrets.token_urlsafe(24)
        relay = _PairedRelay(self._host, self._port, token, self._planner, context, self.expired)
        try:
            self._end = monotonic() + self._seconds
            self._expires = int(time()) + self._seconds
            self.origin = "https://" + self._host + ":" + str(relay.server_port)
            self.pairing = json.dumps({
                "version": 1, "origin": self.origin, "token": token,
                "cert": b64encode(cert).decode("ascii"), "expires": self._expires,
                "mode": self.mode,
            }, separators=(",", ":")).encode("utf-8")
            self._thread = Thread(target=self._serve, args=(relay,), daemon=True)
            self._thread.start()
        except BaseException:
            self._stop.set()
            self.pairing = b""
            relay.server_close()
            raise
        return self

    def __exit__(self, *exc):
        self._stop.set()
        self._thread.join()
