"""Rebuild and verify the RC13 held-out panel for internal noncommercial testing only."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

if __package__:
    from . import rc12_data as codec
else:
    import rc12_data as codec


MANIFEST = Path(__file__).with_name("rc13_sources.json")
LOCK = "9ad26caa12dc09ec9358386ee3de838443a21cffa644b035e0dbff1eb32d4a6a"
BELL = {"door", "door_weak", "entry", "pull"}
COUNTS = dict(door=5, door_weak=3, pull=1, entry=2, oven=3, call=3,
              small_bell=5, transport=4, school=1, metal=2)
LICENSES = {"CC0-1.0", "CC-BY-3.0", "CC-BY-4.0", "CC-BY-NC-3.0", "CC-BY-NC-4.0"}


def manifest():
    content = MANIFEST.read_text(encoding="utf8")
    if codec.sha(content.encode()) != LOCK:
        raise ValueError("Changed RC13 panel")
    rows = json.loads(content)
    if Counter(r["subgroup"] for r in rows) != COUNTS:
        raise ValueError("Incomplete panel")
    previous = codec.manifest() + codec.extra_manifest()
    for name in ("id", "sha256", "pcm_sha256", "wav_sha256"):
        if len({r[name] for r in previous + rows}) != len(previous) + len(rows):
            raise ValueError("Repeated source in RC12/13")
    uploaders = {r["url"].split("_")[-1].split("-")[0] for r in previous if r["id"].startswith("fs-")}
    for row in rows:
        key = row["id"]
        if not re.fullmatch(r"fs-[1-9][0-9]{4,5}", key):
            raise ValueError("Invalid source ID")
        number = key[3:]
        prefix = f"https://cdn.freesound.org/previews/{int(number) // 1000}/{number}_"
        match = re.fullmatch(re.escape(prefix) + r"([0-9]+)-hq\.ogg", row["url"])
        if (not match or match[1] in uploaders or row["role"] != "holdout"
                or row["file"] != f"rc13/16k/{key}.wav"
                or row["source"] != f"https://freesound.org/s/{number}/"
                or row["label"] != ("doorbell" if row["subgroup"] in BELL else "control")
                or row["license"] not in LICENSES
                or row["license"] != "CC0-1.0" and not (row.get("author") and row.get("title"))
                or row["intervals_ms"] or row["onsets_ms"]
                or not 0 <= row["activity_ms"][0] < row["activity_ms"][1] <= row["duration_ms"] <= 40000):
            raise ValueError("Invalid or repeated source")
        uploaders.add(match[1])
    return rows


def prepare(root, row, fetch=False):
    path = root / "rc13" / "raw" / (row["id"] + ".ogg")
    raw = codec.materialize(path, row["sha256"], (lambda: codec.download(row)) if fetch else None)
    pcm = codec.pcm16(raw)
    if codec.sha(pcm) != row["pcm_sha256"] or round(len(pcm) / 32) != row["duration_ms"]:
        raise ValueError("Check decoder and resampler versions")
    codec.materialize(root / row["file"], row["wav_sha256"], lambda: codec.wav_bytes(pcm))


def challenge(downloads):
    """Use with evaluation on sys.path, exactly as for residence_noise.challenge."""
    import numpy as np
    from audio_baseline import read_audio
    from residence_noise import mix, rooms

    rows = manifest()
    backgrounds = rooms(downloads)
    for row in rows:
        wav = codec.materialize(downloads / row["file"], row["wav_sha256"], None)
        pcm = read_audio(wav)
        tag = row["subgroup"], row["id"], row["label"]
        yield (*tag, "clean", np.pad(pcm, (16000, 16000)))
        for condition, audio in mix(pcm, row["id"], [row["activity_ms"]], backgrounds):
            yield (*tag, condition, audio)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="Audio downloads root outside Git")
    parser.add_argument("--fetch", action="store_true",
                        help="Fetch missing originals including CC BY-NC, for noncommercial evaluation only")
    args = parser.parse_args()
    rows = manifest()
    for row in rows:
        prepare(args.root, row, args.fetch)
    print("RC13 verified", len(rows), "duration_ms", sum(row["duration_ms"] for row in rows))


if __name__ == "__main__":
    main()
