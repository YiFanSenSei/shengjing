"""Prepare the frozen RC15 noncommercial replay set. Downloads are opt-in."""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

if __package__:
    from . import rc12_data as codec, rc13_data, rc14_data
else:
    import rc12_data as codec
    import rc13_data
    import rc14_data


MANIFEST = Path(__file__).with_name("rc15_sources.json")
LOCK = "cd05d7da9a877b07f623e2199d78f74517f9ab00ea41d634b3bd08a35104bf6a"
COUNTS = dict(door_weak=1, entry=1, same_creator=9, same_entry=1, home_phone=5,
              phone=9, appliance=8, bell=9, transport=8, lock=4)
BELL = {"door_weak", "same_creator", "entry", "same_entry"}
RD_GROUPS = {"same_creator", "same_entry", "home_phone"}


def validate(rows):
    if Counter(row["subgroup"] for row in rows) != COUNTS:
        raise ValueError("Incomplete RC15 panel")
    previous = codec.manifest() + codec.extra_manifest() + rc13_data.manifest() + rc14_data.manifest()
    for field in ("id", "sha256", "pcm_sha256", "wav_sha256"):
        if len({row[field] for row in previous + rows}) != len(previous) + len(rows):
            raise ValueError("Repeated recording or digest in RC12-15")
    uploaders = {r["url"].split("_")[-1].split("-")[0] for r in previous if r["id"].startswith("fs-")}
    for row in rows:
        key, group, duration = row["id"], row["subgroup"], row["duration_ms"]
        if (row["role"] != "holdout" or row["file"] != f"rc15/16k/{key}.wav"
                or row["label"] != ("doorbell" if group in BELL else "control")
                or not 0 < duration <= rc14_data.MAX_DURATION_MS or row["onsets_ms"]
                or any(not 0 <= start < end <= duration
                       for start, end in [row["activity_ms"], *row["intervals_ms"]])
                or any(not re.fullmatch("[0-9a-f]{64}", row[field])
                       for field in ("sha256", "pcm_sha256", "wav_sha256"))):
            raise ValueError("Invalid RC15 recording, timing or digest")
        if group in RD_GROUPS:
            split = "validation" if key == "realdesed-002639" else "train"
            if (not re.fullmatch("realdesed-[0-9]{6}", key) or not row["intervals_ms"]
                    or row["event"] != ("phone_ringing" if group == "home_phone" else "bell_ringing")
                    or row["license"] != "CC0-1.0" or row["source"] != codec.ZENODO
                    or row["split"] != split or row["url"] != f"{codec.ZENODO}/files/{split}.zip?download=1"
                    or not 0 < row["size"] <= codec.MAX_BYTES or not 0 <= row["crc32"] <= 0xFFFFFFFF
                    or not 0 < row["compressed"] < codec.MAX_BYTES - 128
                    or not 0 <= row["offset"] < codec.ZIP_SIZE[split] - row["compressed"] - 128):
                raise ValueError("Invalid RealDESED event or archive member")
        else:
            if not re.fullmatch(r"fs-[1-9][0-9]{4,5}", key):
                raise ValueError("Invalid Freesound ID")
            number = key[3:]
            prefix = f"https://cdn.freesound.org/previews/{int(number) // 1000}/{number}_"
            match = re.fullmatch(re.escape(prefix) + r"([0-9]+)-hq\.ogg", row["url"])
            if (not match or match[1] in uploaders or row["intervals_ms"]
                    or row["source"] != f"https://freesound.org/s/{number}/"
                    or row["license"] not in rc13_data.LICENSES
                    or (row["license"] != "CC0-1.0" and not (row.get("author") and row.get("title")))):
                raise ValueError("Invalid or repeated Freesound source")
            uploaders.add(match[1])


def manifest():
    text = MANIFEST.read_text(encoding="utf8")
    if codec.sha(text.encode()) != LOCK:
        raise ValueError("Changed RC15 panel")
    rows = json.loads(text)
    validate(rows)
    return rows


def prepare(root, row, fetch=False):
    extension = ".ogg" if row["id"].startswith("fs-") else ".wav"
    path = root / "rc15" / "raw" / (row["id"] + extension)
    raw = codec.materialize(path, row["sha256"], (lambda: codec.download(row)) if fetch else None)
    pcm = rc14_data.pcm16(raw)
    if codec.sha(pcm) != row["pcm_sha256"] or round(len(pcm) / 32) != row["duration_ms"]:
        raise ValueError("Check decoder and resampler versions")
    codec.materialize(root / row["file"], row["wav_sha256"], lambda: codec.wav_bytes(pcm))


def challenge(downloads):
    """Pass the audio-downloads root with evaluation on sys.path."""
    import numpy as np
    from audio_baseline import read_audio
    from residence_noise import mix, rooms

    rows = manifest()
    backgrounds = rooms(downloads)
    for row in rows:
        pcm = read_audio(codec.materialize(downloads / row["file"], row["wav_sha256"], None))
        tag = row["subgroup"], row["id"], row["label"]
        clean = np.pad(pcm, (16000, 16000))
        yield (*tag, "clean", clean)
        intervals = row["intervals_ms"] or [row["activity_ms"]]
        for condition, audio in mix(pcm, row["id"], intervals, backgrounds):
            if audio.shape != clean.shape:
                raise ValueError("Unpaired view")
            yield (*tag, condition, audio)


def audit_creators(rows, files, root):
    """Verify both new and known creators locally, without exporting identifiers."""
    if __package__:
        from . import split_audit
    else:
        import split_audit

    split_audit.audit(files)
    older = [row for pool in split_audit.pools().values() for row in pool]
    older.extend(split_audit.read("family33-sources"))
    older.extend(codec.manifest() + codec.extra_manifest() + rc14_data.manifest())
    previous = {r["id"] for r in older if r["id"].startswith("realdesed-")}
    previous.update("realdesed-" + f.stem for f in root.glob("realdesed-*/*.wav")
                    if re.fullmatch("[0-9]{6}", f.stem))
    known = {r["id"] for r in rows if r["subgroup"] in ("same_creator", "same_entry")}
    novel = {r["id"] for r in rows if r["subgroup"] == "home_phone"}
    fresh = known | novel
    codes = split_audit.creators(files, previous | fresh)
    prior = set().union(*(codes[k] for k in previous))
    old_bells = set().union(*(codes[r["id"]] for r in older if r["label"] == "doorbell"))
    if (fresh & previous or any(len(codes[k]) != 1 for k in fresh)
            or len(set().union(*(codes[k] for k in fresh))) != len(fresh)
            or any(codes[k] & prior for k in novel)
            or any(not codes[k] <= prior or codes[k] & old_bells for k in known)):
        raise ValueError("Repeated bell, missing or unexpected RealDESED creator")
    return dict(previous=len(previous), unknown=sum(len(codes[k]) != 1 for k in previous),
                known_creators=len(known), new_creators=len(novel), known_previous_bell=0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="Audio downloads directory outside Git")
    parser.add_argument("--fetch", action="store_true", help="Fetch missing originals for noncommercial evaluation")
    parser.add_argument("--audit-creators", nargs=3, type=Path, metavar=("TRAIN", "VAL", "TEST"),
                        help="Verify RealDESED creators locally using annotations_raw.csv")
    args = parser.parse_args()
    rows = manifest()
    if args.audit_creators:
        print("RealDESED", audit_creators(rows, args.audit_creators, args.root))
    for row in rows:
        prepare(args.root, row, args.fetch)
    print("RC15 verified", len(rows), "duration_ms", sum(row["duration_ms"] for row in rows))


if __name__ == "__main__":
    main()
