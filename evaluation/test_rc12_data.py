"""Offline tests for the locked holdout and bounded retrieval."""
from __future__ import annotations

from io import BytesIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest import mock
from zipfile import ZipFile, ZIP_DEFLATED

if __package__:
    from . import rc12_data as d
else:
    import rc12_data as d


class SourceTest(unittest.TestCase):
    def test_holdout(self):
        rows = d.manifest()
        self.assertEqual(len(rows), 24)
        self.assertEqual(sum(r["duration_ms"] for r in rows), 316039)
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "door"],
                         ["fs-756258", "fs-827464", "fs-808367", "fs-788346"])
        self.assertEqual([r["onsets_ms"] for r in rows if r["onsets_ms"]],
                         [[334, 894, 2306, 2560]])
        self.assertEqual(sum(bool(r["intervals_ms"]) for r in rows), 4)

    def test_no_known_shared_sources(self):
        prior = []
        for name in ("fs29-sources", "fs32-sources", "holdout2", "holdout21", "holdout22",
                     "holdout24", "recognition-015-extra", "recognition-corpus", "ring-training",
                     "room-training", "specialist-training", "spectrum-training",
                     "home29-realdesed", "time30-train", "time30-test", "time31-sources",
                     "home32-dev", "home32-holdout", "home33-sources", "family33-sources"):
            prior.append(d.MANIFEST.with_name(name + ".json").read_text(encoding="utf8"))
        old = "\n".join(prior)
        previous = re.findall(r"previews/\d+/(\d+)_(\d+)-", old)
        old_ids = set(re.findall(r"realdesed-\d{6}", old))
        for row in d.manifest():
            self.assertNotIn(row["sha256"], old)
            self.assertNotIn(row["id"], old_ids)
            if row["id"].startswith("fs-"):
                number, author = re.search(r"previews/\d+/(\d+)_(\d+)-", row["url"]).groups()
                self.assertNotIn(number, {x for x, _ in previous})
                self.assertNotIn(author, {y for _, y in previous})

    def test_reject_changes(self):
        for field, value in (("role", "train"), ("label", "control"), ("file", "../x"),
                             ("license", ""), ("url", "https://example.org/"),
                             ("activity_ms", [-10, 200]), ("intervals_ms", [[0, 1]])):
            with self.subTest(field=field):
                rows = d.manifest()
                rows[0][field] = value
                with self.assertRaises(ValueError):
                    d.validate(rows)
        rows = d.manifest()
        rows[2]["pcm_sha256"] = rows[1]["pcm_sha256"]
        with self.assertRaises(ValueError):
            d.validate(rows)

    def test_only_requested_zip_member(self):
        payload = b"RIFF" + b"0" * 900
        out = BytesIO()
        with ZipFile(out, "w", ZIP_DEFLATED) as archive:
            archive.writestr("audio/004845.wav", payload)
            info = archive.getinfo("audio/004845.wav")
        row = dict(id="realdesed-004845", compressed=info.compress_size,
                   size=info.file_size, crc32=info.CRC)
        data = out.getvalue()[:info.compress_size + 129]
        self.assertEqual(d.unzip_one(data, row), payload)
        for change in (dict(id="realdesed-004846"), dict(size=4), dict(crc32=info.CRC ^ 1)):
            with self.assertRaises(ValueError):
                d.unzip_one(data, {**row, **change})
        with self.assertRaises(ValueError):
            d.unzip_one(data[:-1], row)

    def test_range_failure_does_not_read_archive(self):
        for code in (200, 206):
            with mock.patch.object(d, "build_opener") as builder:
                response = builder.return_value.open.return_value.__enter__.return_value
                response.status, response.headers = code, {"Content-Range": "bytes 0-9/10"}
                with self.assertRaises(ValueError):
                    d.download(d.manifest()[-1])
                response.read.assert_not_called()

    def test_offline_default_and_existing_mismatch(self):
        with TemporaryDirectory() as folder, mock.patch.object(d, "download") as get:
            row = d.manifest()[0]
            with self.assertRaises(FileNotFoundError):
                d.prepare(Path(folder), row)
            raw = Path(folder) / "rc12" / "raw" / (row["id"] + ".ogg")
            raw.parent.mkdir(parents=True)
            raw.write_bytes(b"existing")
            with self.assertRaises(ValueError):
                d.prepare(Path(folder), row, fetch=True)
            self.assertEqual(raw.read_bytes(), b"existing")
            get.assert_not_called()

    def test_historical_audit_ignores_only_new_corpus(self):
        with TemporaryDirectory() as folder, mock.patch.object(d, "pcm16", side_effect=lambda b: b):
            root = Path(folder)
            (root / "fsd-subset").mkdir()
            (root / "rc12").mkdir()
            (root / "rc12" / "new.wav").write_bytes(b"unique")
            rows = [dict(pcm_sha256=d.sha(b"unique"))]
            for name in ("fsl-domestic.zip", "york-knocking.zip", "ESC-50-33c8ce9.zip"):
                with ZipFile(root / name, "w") as archive:
                    archive.writestr("clip.wav", b"same")
            self.assertEqual(d.audit_pcm(rows, root), dict(checked=3, distinct=1, exact_matches=0))
            (root / "fsd-subset" / "old.wav").write_bytes(b"unique")
            with self.assertRaisesRegex(ValueError, "exact PCM"):
                d.audit_pcm(rows, root)


if __name__ == "__main__":
    unittest.main()
