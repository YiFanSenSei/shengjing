"""Exercise the narrow systemd ACL exception without touching system credentials."""

from io import BytesIO
import os
from pathlib import PurePosixPath
import stat
import struct
import unittest
from unittest.mock import Mock, patch

from . import server


DIRECTORY = PurePosixPath("/run/credentials/shengjing-relay.service")
UID = 63142
FD = 71
UNSET = 0xffffffff
ENTRIES = (
    (1, 4, UNSET), (2, 4, UID), (4, 0, UNSET), (16, 4, UNSET), (32, 0, UNSET),
)


def acl(entries=ENTRIES):
    return struct.pack("<I", 2) + b"".join(struct.pack("<HHI", *entry) for entry in entries)


def info(mode=0o440, owner=0, group=0, kind=stat.S_IFREG):
    return os.stat_result((kind | mode, 1, 1, 1, owner, group, 32, 0, 0, 0))


class ServiceCredentialAclTests(unittest.TestCase):
    def setUp(self):
        # Simulate Linux even on Windows. No provider client, filesystem or real fd.
        self.platform = self.enterContext(patch.object(server, "sys", platform="linux"))
        self.enterContext(patch.object(server, "Path", PurePosixPath))
        self.system = self.enterContext(patch.object(server, "os"))
        self.system.name = "posix"
        self.system.geteuid.return_value = UID
        self.system.getxattr.return_value = acl()

    def check(self, metadata=None, directory=DIRECTORY):
        return server._service_credential_acl(FD, metadata or info(), directory)

    def test_only_current_service_uid_has_a_read_grant_on_the_open_fd(self):
        self.assertIs(self.check(), True)
        self.system.getxattr.assert_called_once_with(FD, "system.posix_acl_access")
        self.system.geteuid.return_value = 0
        self.system.getxattr.return_value = acl((ENTRIES[0], (2, 4, 0), *ENTRIES[2:]))
        self.assertIs(self.check(), False)

    def test_wrong_file_owner_group_or_permissions(self):
        for metadata in (info(owner=UID), info(group=UID), info(0o444), info(0o640), info(0o450),
                         info(0o460), info(0o1440), info(0o400), info(0o600), info(kind=stat.S_IFDIR)):
            with self.subTest(metadata=metadata):
                self.assertIs(self.check(metadata), False)

    def test_only_linux_service_directories(self):
        for path in ("/tmp/credentials/example.service", "/run/credentials", "run/credentials/a.service",
                     "/run/credentials/nested/a.service", "/run/credentials/other.socket",
                     "/run/credentials/a.service.extra", "/run/credentials/.service"):
            with self.subTest(path=path):
                self.assertIs(self.check(directory=PurePosixPath(path)), False)
        self.platform.platform = "darwin"
        self.assertIs(self.check(), False)

    def test_extra_grant_or_any_changed_byte_is_rejected(self):
        valid = acl()
        extra = acl((*ENTRIES[:2], (2, 4, UID + 1), *ENTRIES[2:]))
        bad = [b"", valid[:-1], valid + b"\0", extra, acl((*ENTRIES[:2], (4, 4, UNSET), *ENTRIES[3:]))]
        bad.extend(valid[:i] + bytes([value ^ 1]) + valid[i + 1:] for i, value in enumerate(valid))
        for index, payload in enumerate(bad):
            with self.subTest(index=index):
                self.system.getxattr.return_value = payload
                self.assertIs(self.check(), False)

    def test_xattr_failure_is_closed(self):
        for error in (PermissionError(), OSError(), NotImplementedError(), AttributeError(), ValueError()):
            with self.subTest(error=type(error).__name__):
                self.system.getxattr.side_effect = error
                self.assertIs(self.check(), False)

    def test_provider_keeps_owner_only_modes_and_checks_group_access_before_reading(self):
        secret = b"fictional-local-test-only"
        self.system.environ = {"CREDENTIALS_DIRECTORY": str(DIRECTORY)}
        for mode, payload, accepted in ((0o400, None, True), (0o600, None, True), (0o440, acl(), True),
                                        (0o440, b"", False), (0o444, acl(), False), (0o640, acl(), False)):
            stream = BytesIO(secret)
            stream.fileno = lambda: FD
            stream.read = Mock(wraps=stream.read)
            self.system.getxattr.reset_mock()
            self.system.getxattr.return_value = payload
            self.system.fstat.return_value = info(mode)
            with self.subTest(mode=oct(mode)), \
                    patch.object(PurePosixPath, "is_file", return_value=True, create=True), \
                    patch.object(PurePosixPath, "is_symlink", return_value=False, create=True), \
                    patch.object(PurePosixPath, "open", return_value=stream, create=True):
                if accepted:
                    self.assertEqual(server._provider_key(True, "deepseek"), secret.decode())
                else:
                    with self.assertRaises(ValueError):
                        server._provider_key(True, "deepseek")
                    stream.read.assert_not_called()
                if mode in (0o400, 0o600):
                    self.system.getxattr.assert_not_called()
                if mode == 0o440:
                    self.system.getxattr.assert_called_once_with(FD, "system.posix_acl_access")


if __name__ == "__main__":
    unittest.main()
