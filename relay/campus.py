"""Campus planner credential. No network or credential access at import time."""
import argparse
from contextlib import closing
import getpass
from http.client import HTTPException, HTTPSConnection
import json
import os
import re
import sys
import warnings


HOST = "maas.whu.edu.cn"
MODEL = "deepseek-v4-flash"
TARGET = "Shengjing/relay/" + HOST + "/v1"
ENV = "WHU_API_KEY"


def validate(value):
    if (not isinstance(value, str) or not re.fullmatch(r"[!-~]{16,512}", value)
            or value.lower().startswith("sj_")):
        raise ValueError("invalid campus credential")
    return value


def _windows(action, value=None):
    """Read/write one non-roaming generic credential for the signed-in Windows user."""
    if os.name != "nt":
        raise OSError("Windows Credential Manager required")
    import ctypes as ct
    from ctypes import wintypes as wt

    class Credential(ct.Structure):
        _fields_ = [
            ("Flags", wt.DWORD), ("Type", wt.DWORD), ("TargetName", wt.LPWSTR),
            ("Comment", wt.LPWSTR), ("LastWritten", wt.FILETIME),
            ("CredentialBlobSize", wt.DWORD), ("CredentialBlob", ct.c_void_p),
            ("Persist", wt.DWORD), ("AttributeCount", wt.DWORD),
            ("Attributes", ct.c_void_p), ("TargetAlias", wt.LPWSTR), ("UserName", wt.LPWSTR),
        ]

    generic, local_only, missing = 1, 2, 1168
    ptr = ct.POINTER(Credential)
    api = ct.WinDLL("advapi32", use_last_error=True)
    api.CredReadW.argtypes = (wt.LPCWSTR, wt.DWORD, wt.DWORD, ct.POINTER(ptr))
    api.CredWriteW.argtypes = (ptr, wt.DWORD)
    api.CredDeleteW.argtypes = (wt.LPCWSTR, wt.DWORD, wt.DWORD)
    api.CredFree.argtypes = (ct.c_void_p,)
    api.CredFree.restype = None
    if action == "set":
        buf = ct.create_string_buffer(validate(value).encode("utf-16le"))
        try:
            item = Credential(Type=generic, TargetName=TARGET, UserName="Shengjing",
                              CredentialBlobSize=ct.sizeof(buf)-1,
                              CredentialBlob=ct.addressof(buf), Persist=local_only)
            if not api.CredWriteW(ct.byref(item), 0):
                raise OSError("cannot save campus credential")
        finally:
            ct.memset(ct.addressof(buf), 0, ct.sizeof(buf))
    elif action == "forget":
        if not api.CredDeleteW(TARGET, generic, 0) and ct.get_last_error() != missing:
            raise OSError("cannot remove campus credential")
    elif action == "get":
        result = ptr()
        if not api.CredReadW(TARGET, generic, 0, ct.byref(result)):
            if ct.get_last_error() == missing:
                return None
            raise OSError("cannot read campus credential")
        try:
            entry = result.contents
            if not entry.CredentialBlob or not 32 <= entry.CredentialBlobSize <= 1024:
                raise ValueError("invalid campus credential")
            return validate(ct.string_at(entry.CredentialBlob, entry.CredentialBlobSize).decode("utf-16le"))
        finally:
            api.CredFree(result)
    else:
        raise ValueError("unknown operation")


def key():
    if ENV in os.environ:
        return validate(os.environ[ENV])
    if os.name == "nt":
        return validate(_windows("get"))
    raise ValueError("campus key not configured")


def models(secret):
    """Only display valid model identifiers. Ignore redirects and provider error bodies."""
    with closing(HTTPSConnection(HOST, timeout=10)) as connection:
        connection.request("GET", "/v1/models", headers={"Authorization": "Bearer " + validate(secret)})
        with connection.getresponse() as response:
            if response.status != 200:
                raise ValueError("model catalog unavailable")
            raw = response.read(262145)
    if len(raw) > 262144:
        raise ValueError("catalog too large")
    data = json.loads(raw.decode())
    if not isinstance(data, dict) or not isinstance(data.get("data"), list):
        raise ValueError("invalid catalog")
    return sorted({row["id"] for row in data["data"]
                   if isinstance(row, dict) and isinstance(row.get("id"), str)
                   and re.fullmatch(r"[\w.:/-]{1,128}", row["id"])
                   and secret not in row["id"] and "sk-" not in row["id"].lower()})


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("action", choices=("set", "status", "forget", "models"))
    args = parser.parse_args(argv)
    try:
        if args.action == "set":
            if not sys.stdin.isatty() or not sys.stderr.isatty():
                parser.error("use a private Windows terminal")
            with warnings.catch_warnings():
                warnings.simplefilter("error", getpass.GetPassWarning)
                secret = validate(getpass.getpass("Campus API key (hidden): ").strip())
            _windows("set", secret)
            if _windows("get") != secret:
                raise OSError("credential did not persist")
            print("Saved in Windows Credential Manager.")
        elif args.action == "forget":
            _windows("forget")
            print("Removed the saved Windows credential. Environment unchanged.")
        elif args.action == "status":
            key()
            print("Campus key configured via " +
                  (ENV if ENV in os.environ else "Windows Credential Manager") + ". No network request.")
        else:
            print(json.dumps(models(key()), ensure_ascii=False))
    except (OSError, HTTPException, ValueError, RecursionError, EOFError, getpass.GetPassWarning):
        raise SystemExit("Campus operation failed. Check the local credential or campus service.") from None


if __name__ == "__main__":
    main()
