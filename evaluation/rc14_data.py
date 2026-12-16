"""Prepare the fixed RC14 research panel. No training, scoring or default downloads."""
import argparse
from collections import Counter
import io
import json
import math
from pathlib import Path
import re

if __package__:
    from . import rc12_data as codec, rc13_data
else:
    import rc12_data as codec
    import rc13_data


MANIFEST = Path(__file__).with_name("rc14_sources.json")
LOCK = "56622f4b903ef10df8e634b324a73f6f95976d1139103424d95c91ed9a6bac08"
COUNTS = dict(door=1, door_weak=1, same_creator=11, entry=3,
              phone=3, appliance=2, transport=6, bell=9, lock=2)
BELL = {"door", "door_weak", "same_creator", "entry"}
MAX_DURATION_MS = 60000


def validate(rows):
    if Counter(row["subgroup"] for row in rows) != COUNTS:
        raise ValueError("Incomplete RC14 panel")
    previous = codec.manifest() + codec.extra_manifest() + rc13_data.manifest()
    all_rows = previous + rows
    for field in ("id", "sha256", "pcm_sha256", "wav_sha256"):
        if len({r[field] for r in all_rows}) != len(all_rows):
            raise ValueError("Repeated source in RC12-14")

    uploaders = {r["url"].split("_")[-1].split("-")[0] for r in previous if r["id"].startswith("fs-")}
    for row in rows:
        key, group, duration = row["id"], row["subgroup"], row["duration_ms"]
        if (row["role"] != "holdout" or row["file"] != f"rc14/16k/{key}.wav"
                or row["label"] != ("doorbell" if group in BELL else "control")
                or not 0 < duration <= MAX_DURATION_MS
                or any(not 0 <= a < b <= duration for a, b in [row["activity_ms"], *row["intervals_ms"]])
                or row["onsets_ms"]
                or any(not re.fullmatch("[0-9a-f]{64}", row[k])
                       for k in ("sha256", "pcm_sha256", "wav_sha256"))):
            raise ValueError("Invalid RC14 source, timing or digest")
        if group == "same_creator":
            if (not re.fullmatch("realdesed-[0-9]{6}", key) or not row["intervals_ms"]
                    or row["source"] != codec.ZENODO or row["license"] != "CC0-1.0"
                    or row["split"] != "train" or row["url"] != codec.ZENODO + "/files/train.zip?download=1"
                    or not 0 < row["size"] <= codec.MAX_BYTES or not 0 < row["compressed"] < codec.MAX_BYTES - 128
                    or not 0 <= row["offset"] < codec.ZIP_SIZE["train"] - row["compressed"] - 128):
                raise ValueError("Invalid RealDESED recording or ZIP member")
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
                raise ValueError("Repeated uploader or invalid Freesound attribution")
            uploaders.add(match[1])


def manifest():
    content = MANIFEST.read_text(encoding="utf8")
    if codec.sha(content.encode()) != LOCK:
        raise ValueError("Changed RC14 panel")
    rows = json.loads(content)
    validate(rows)
    return rows


def pcm16(data):
    """As in RC12, allowing the complete 51.76 s interior recording."""
    import numpy as np
    import soundfile as sf
    from scipy.signal import resample_poly

    with sf.SoundFile(io.BytesIO(data)) as src:
        rate = src.samplerate
        if (src.channels not in (1, 2) or not 8000 <= rate <= 192000
                or not 0 < len(src) * 1000 <= MAX_DURATION_MS * rate):
            raise ValueError("Unexpected dimensions")
        x = src.read(dtype="float64", always_2d=True).mean(axis=1)
    if not np.isfinite(x).all() or not np.any(x):
        raise ValueError("Invalid audio")
    gcd = math.gcd(rate, 16000)
    y = resample_poly(x, 16000 // gcd, rate // gcd)
    pcm = np.clip(np.rint(y * 32768), -32768, 32767).astype("<i2")
    if not np.any(pcm):
        raise ValueError("Silent audio after conversion")
    return pcm.tobytes()


def prepare(root, row, fetch=False):
    extension = ".ogg" if row["id"].startswith("fs-") else ".wav"
    path = root / "rc14" / "raw" / (row["id"] + extension)
    raw = codec.materialize(path, row["sha256"], (lambda: codec.download(row)) if fetch else None)
    pcm = pcm16(raw)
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
        intervals = row["intervals_ms"] or [row["activity_ms"]]
        clean = np.pad(pcm, (16000, 16000))
        yield (*tag, "clean", clean)
        for condition, audio in mix(pcm, row["id"], intervals, backgrounds):
            if audio.shape != clean.shape:
                raise ValueError("Unpaired view")
            yield (*tag, condition, audio)


def audit_creators(rows, files, root):
    """Verify cohort boundaries from the original three raw annotation CSVs."""
    if __package__:
        from . import split_audit
    else:
        import split_audit

    split_audit.audit(files)
    older = [row for pool in split_audit.pools().values() for row in pool]
    older.extend(split_audit.read("family33-sources"))
    older.extend(codec.manifest() + codec.extra_manifest())
    previous = {r["id"] for r in older if r["id"].startswith("realdesed-")}
    previous.update("realdesed-" + f.stem for f in root.glob("realdesed-*/*.wav")
                    if re.fullmatch(r"[0-9]{6}", f.stem))
    fresh = {r["id"] for r in rows if r["subgroup"] == "same_creator"}
    codes = split_audit.creators(files, previous | fresh)
    new_ids = set().union(*(codes[k] for k in fresh))
    old_ids = set().union(*(codes[k] for k in previous))
    previous_bells = {r["id"] for r in older if r["label"] == "doorbell"}
    if (fresh & previous or any(len(codes[k]) != 1 for k in fresh)
            or len(new_ids) != len(fresh) or not new_ids.issubset(old_ids)
            or any(codes[k] & new_ids for k in previous_bells)):
        raise ValueError("Unexpected prior doorbell or repeated / missing RealDESED creator")
    return dict(previous=len(previous), unknown=sum(len(codes[k]) != 1 for k in previous),
                known_creators=len(new_ids), known_previous_bell=0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="Audio downloads root outside Git")
    parser.add_argument("--fetch", action="store_true",
                        help="Fetch missing public recordings for noncommercial evaluation only")
    parser.add_argument("--audit-creators", nargs=3, type=Path, metavar=("TRAIN", "VAL", "TEST"),
                        help="Verify RealDESED cohort boundaries locally with annotations_raw.csv")
    args = parser.parse_args()
    rows = manifest()
    if args.audit_creators:
        print("RealDESED", audit_creators(rows, args.audit_creators, args.root))
    for row in rows:
        prepare(args.root, row, args.fetch)
    print("RC14 verified", len(rows), "duration_ms", sum(row["duration_ms"] for row in rows))


if __name__ == "__main__":
    main()
