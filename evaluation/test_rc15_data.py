"""Offline checks for isolation, annotation boundaries and immutable media."""
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

if __package__:
    from . import rc15_data as d
else:
    import rc15_data as d


class SourceTest(unittest.TestCase):
    def test_cohorts(self):
        rows = d.manifest()
        self.assertEqual(sum(r["duration_ms"] for r in rows), 836801)
        self.assertFalse(any(r["subgroup"] == "door" for r in rows))
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "door_weak"], ["fs-726858"])
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "entry"], ["fs-582031"])
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "same_entry"], ["realdesed-003076"])
        for row in rows:
            group = row["subgroup"]
            self.assertEqual(row["role"], "holdout")
            self.assertEqual(group in d.RD_GROUPS, bool(row["intervals_ms"]))
            self.assertEqual(group in d.BELL, row["label"] == "doorbell")
            if row["intervals_ms"]:
                expected = "phone_ringing" if group == "home_phone" else "bell_ringing"
                self.assertEqual(row["event"], expected)

    def test_history(self):
        stems = ("fs29-sources", "fs32-sources", "holdout2", "holdout21", "holdout22",
                 "holdout24", "holdout25", "holdout26", "holdout27", "holdout28",
                 "recognition-015-extra", "recognition-corpus", "ring-training",
                 "room-training", "specialist-training", "spectrum-training", "home29-realdesed",
                 "time30-train", "time30-test", "time31-sources", "home32-dev",
                 "home32-holdout", "home33-sources", "family33-sources")
        old = "\n".join(d.MANIFEST.with_name(name + ".json").read_text(encoding="utf8") for name in stems)
        uploaders = set(re.findall(r"previews/\d+/\d+_(\d+)-", old))
        for row in d.manifest():
            self.assertNotIn('"' + row["id"] + '"', old)
            for field in ("sha256", "pcm_sha256", "wav_sha256"):
                self.assertNotIn(row[field], old)
            if row["id"].startswith("fs-"):
                self.assertNotIn('"' + row["id"][3:] + '"', old)
                self.assertNotIn(row["url"].split("_")[-1].split("-")[0], uploaders)

    def test_invalid_fields(self):
        rows = d.manifest()
        for field, bad in (("label", "control"), ("role", "train"), ("url", "https://example.org/"),
                           ("file", "../other.wav"), ("license", "unknown"), ("title", ""),
                           ("duration_ms", 60001), ("activity_ms", [0, 0]),
                           ("intervals_ms", [[0, 200]]), ("sha256", rows[1]["sha256"])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                d.validate([{**rows[0], field: bad}, *rows[1:]])
        i = next(i for i, r in enumerate(rows) if r["subgroup"] == "home_phone")
        for field, bad in (("event", "bell_ringing"), ("split", "validation"), ("offset", -1),
                           ("crc32", -1), ("intervals_ms", [])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                d.validate([*rows[:i], {**rows[i], field: bad}, *rows[i + 1:]])

    def test_manifest_lock(self):
        with patch.object(d, "LOCK", "0" * 64), self.assertRaises(ValueError):
            d.manifest()

    def test_missing_and_corrupt_original(self):
        with TemporaryDirectory() as folder, patch.object(d.codec, "download") as fetch:
            root = Path(folder)
            row = d.manifest()[0]
            with self.assertRaises(FileNotFoundError):
                d.prepare(root, row)
            source = root / "rc15" / "raw" / (row["id"] + ".ogg")
            source.parent.mkdir(parents=True)
            source.write_bytes(b"wrong bytes")
            with self.assertRaises(ValueError):
                d.prepare(root, row, fetch=True)
            self.assertEqual(source.read_bytes(), b"wrong bytes")
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
