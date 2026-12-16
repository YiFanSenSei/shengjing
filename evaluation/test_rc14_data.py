"""RC14 holdout separation, attribution and fail-closed offline preparation."""
from pathlib import Path
import re
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

if __package__:
    from . import rc14_data as d
else:
    import rc14_data as d


class SourceTest(unittest.TestCase):
    def test_cohorts(self):
        rows = d.manifest()
        self.assertEqual(sum(r["duration_ms"] for r in rows), 555647)
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "door"], ["fs-342456"])
        self.assertEqual([r["id"] for r in rows if r["subgroup"] == "door_weak"], ["fs-85994"])
        self.assertGreater(rows[0]["duration_ms"], 40000)
        self.assertEqual([r["id"] for r in rows if r["intervals_ms"]], [
            "realdesed-" + key for key in (
                "000638", "001378", "001683", "001758", "003369", "004075",
                "004502", "004697", "004880", "004960", "005209"
            )
        ])
        for r in rows:
            self.assertEqual(r["role"], "holdout")
            self.assertEqual(r["subgroup"] == "same_creator", bool(r["intervals_ms"]))
            self.assertEqual(r["label"] == "doorbell", r["subgroup"] in d.BELL)

    def test_no_prior_recordings(self):
        old = "\n".join(d.MANIFEST.with_name(stem + ".json").read_text(encoding="utf8")
                        for stem in ("fs29-sources", "fs32-sources", "holdout2", "holdout21",
                                     "holdout22", "holdout24", "recognition-015-extra",
                                     "recognition-corpus", "ring-training", "room-training",
                                     "specialist-training", "spectrum-training", "home29-realdesed",
                                     "time30-train", "time30-test", "time31-sources", "home32-dev",
                                     "home32-holdout", "home33-sources", "family33-sources"))
        uploaders = set(re.findall(r"previews/\d+/\d+_(\d+)-", old))
        for r in d.manifest():
            self.assertNotIn(r["sha256"], old)
            self.assertNotIn('"' + r["id"] + '"', old)
            if r["id"].startswith("fs-"):
                self.assertNotIn(r["url"].split("_")[-1].split("-")[0], uploaders)

    def test_bad_fields(self):
        rows = d.manifest()
        for field, bad in (("label", "control"), ("role", "train"), ("url", "https://example.org/"),
                           ("file", "../other.wav"), ("license", "unknown"), ("title", ""),
                           ("duration_ms", 60001), ("activity_ms", [0, 0]),
                           ("intervals_ms", [[0, 200]]), ("sha256", rows[1]["sha256"])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                d.validate([{**rows[0], field: bad}, *rows[1:]])
        i = next(i for i, r in enumerate(rows) if r["subgroup"] == "same_creator")
        for field, bad in (("split", "validation"), ("offset", -1), ("intervals_ms", [])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                d.validate([*rows[:i], {**rows[i], field: bad}, *rows[i + 1:]])

    def test_changed_manifest(self):
        with patch.object(d, "LOCK", "0" * 64), self.assertRaises(ValueError):
            d.manifest()

    def test_offline_and_corrupt_original(self):
        with TemporaryDirectory() as folder, patch.object(d.codec, "download") as fetch:
            root = Path(folder)
            row = d.manifest()[0]
            with self.assertRaises(FileNotFoundError):
                d.prepare(root, row)
            source = root / "rc14" / "raw" / (row["id"] + ".ogg")
            source.parent.mkdir(parents=True)
            source.write_bytes(b"not the sample")
            with self.assertRaises(ValueError):
                d.prepare(root, row, fetch=True)
            self.assertEqual(source.read_bytes(), b"not the sample")
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
