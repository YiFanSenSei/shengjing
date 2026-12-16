"""Prepare the frozen RC12 holdout. No model, inference, remote service or training imports."""
from __future__ import annotations

from collections import Counter
import argparse
import hashlib
import io
import json
import math
from pathlib import Path
import re
import struct
from urllib.request import HTTPRedirectHandler, Request, build_opener
import wave
from zipfile import ZipFile
import zlib


MANIFEST = Path(__file__).with_name("rc12_sources.json")
LOCK = "d1b85ee8f170428a40c3c34e6854b974ee5618796e4e37003708b905f9f8feb4"
ZENODO = "https://zenodo.org/records/20056072"
ZIP_SIZE = {"train": 5647895421, "validation": 1586397692}
MAX_BYTES = 8_000_000
EXPECTED = Counter(door=4, door_weak=3, oven=8, call=5, wake=3, small_bell=1)
LABELS = dict(door="doorbell", door_weak="doorbell", oven="control", call="control",
              wake="alarm", small_bell="control")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def pcm16(data):
    """Average channels without gain control. Return little-endian PCM at 16 kHz."""
    import numpy as np
    import soundfile as sf
    from scipy.signal import resample_poly

    with sf.SoundFile(io.BytesIO(data)) as src:
        if (src.channels not in (1, 2) or not 8000 <= src.samplerate <= 192000
                or not 0 < len(src) <= 40 * src.samplerate):
            raise ValueError("Unexpected dimensions")
        rate = src.samplerate
        x = src.read(dtype="float64", always_2d=True).mean(axis=1)
    if not np.isfinite(x).all() or not np.any(x):
        raise ValueError("Invalid waveform")
    gcd = math.gcd(rate, 16000)
    y = resample_poly(x, 16000 // gcd, rate // gcd)
    return np.clip(np.rint(y * 32768), -32768, 32767).astype("<i2").tobytes()


def wav_bytes(pcm):
    out = io.BytesIO()
    with wave.open(out, "wb") as writer:
        writer.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
        writer.writeframes(pcm)
    return out.getvalue()


def validate(rows):
    if Counter(r["subgroup"] for r in rows) != EXPECTED:
        raise ValueError("Wrong source counts")
    authors = set()
    for field in ("id", "sha256", "pcm_sha256", "wav_sha256"):
        if len({r[field] for r in rows}) != len(rows):
            raise ValueError("Repeated source or audio")
    for row in rows:
        key, group = row["id"], row["subgroup"]
        duration = row["duration_ms"]
        if (not re.fullmatch(r"(?:fs|realdesed)-[0-9]{6}", key)
                or row["license"] != "CC0-1.0" or row["role"] != "holdout"
                or row["label"] != LABELS[group] or row["file"] != f"rc12/16k/{key}.wav"
                or not 0 < duration <= 40000
                or any(not re.fullmatch("[a-f0-9]{64}", row[field])
                       for field in ("sha256", "pcm_sha256", "wav_sha256"))
                or any(not 0 <= a < b <= duration for a, b in [row["activity_ms"], *row["intervals_ms"]])
                or any(not 0 <= a < duration for a in row["onsets_ms"])):
            raise ValueError("Invalid source or timing")
        number = key[-6:]
        if group in ("wake", "small_bell"):
            split = "validation" if group == "wake" else "train"
            if (key != "realdesed-" + number or not row["intervals_ms"] or row["split"] != split
                    or row["source"] != ZENODO or row["url"] != f"{ZENODO}/files/{split}.zip?download=1"
                    or not 0 < row["size"] <= MAX_BYTES or not 0 < row["compressed"] < MAX_BYTES - 128
                    or not 0 <= row["offset"] < ZIP_SIZE[split] - row["compressed"] - 128):
                raise ValueError("Invalid RealDESED member")
        else:
            prefix = f"https://cdn.freesound.org/previews/{int(number) // 1000}/{number}_"
            m = re.fullmatch(re.escape(prefix) + r"([0-9]+)-hq\.ogg", row["url"])
            if (key != "fs-" + number or row["source"] != f"https://freesound.org/s/{number}/"
                    or row["intervals_ms"] or not m or m[1] in authors):
                raise ValueError("Invalid Freesound preview or repeated uploader")
            authors.add(m[1])


def manifest():
    content = MANIFEST.read_text(encoding="utf8")
    if sha(content.encode("utf8")) != LOCK:
        raise ValueError("Changed holdout list")
    rows = json.loads(content)
    validate(rows)
    return rows


def extra_manifest():
    content = MANIFEST.with_name('rc12_extra.json').read_text(encoding='utf8')
    if sha(content.encode()) != 'bc9436ea9c411a83b25f11e3723f77d859cf264ac56d092b0dbf8a8e3cb30130':
        raise ValueError('Changed extra panel')
    rows = json.loads(content)
    if Counter(r['subgroup'] for r in rows) != {'call': 9, 'door_weak': 2}:
        raise ValueError('Unexpected supplementary sources')
    all_rows = manifest() + rows
    for name in ('id', 'sha256', 'pcm_sha256', 'wav_sha256'):
        if len({r[name] for r in all_rows}) != len(all_rows):
            raise ValueError('Repeated extra source')
    for r in rows:
        if (not re.fullmatch(r'realdesed-[0-9]{6}', r['id']) or r['source'] != ZENODO
                or r['license'] != 'CC0-1.0' or r['role'] != 'holdout'
                or r['file'] != 'rc12/16k/' + r['id'] + '.wav'
                or r['split'] not in ZIP_SIZE or r['url'] != f"{ZENODO}/files/{r['split']}.zip?download=1"):
            raise ValueError('Invalid supplementary source')
    return rows


def audit_creators(rows, files, root=None):
    if __package__:
        from .split_audit import audit, creators
    else:
        from split_audit import audit, creators

    # Check that the three input tables are complete before joining them.
    audit(files)
    previous = set()
    for name in ("home29-realdesed", "time30-train", "time30-test", "time31-sources",
                 "home32-dev", "home32-holdout", "home33-sources", "family33-sources"):
        items = json.loads(MANIFEST.with_name(name + ".json").read_text(encoding="utf8"))
        previous.update(r["id"] for r in items)
    if root:
        previous.update("realdesed-" + f.stem for f in root.glob("realdesed-*/*.wav")
                        if re.fullmatch("[0-9]{6}", f.stem))
    fresh = {r["id"] for r in rows if r["id"].startswith("realdesed-")}
    coded = creators(files, previous | fresh)
    known = set().union(*(coded[k] for k in previous))
    new = set().union(*(coded[k] for k in fresh))
    if (fresh & previous or new & known or len(new) != len(fresh)
            or any(len(coded[k]) != 1 for k in fresh)):
        raise ValueError("Missing or repeated RealDESED creator")
    return dict(previous=len(previous), prior_unknown=sum(len(coded[k]) != 1 for k in previous),
                new_creators=len(new), known_overlap=0)


def audit_pcm(rows, root):
    """Recheck exact normalized audio locally, without exporting old clip names or hashes."""
    if not (root / "fsd-subset").is_dir():
        raise ValueError("Use the historical audio-downloads root")
    limit = 32_000_000
    fresh = {r["pcm_sha256"] for r in rows}
    prior, stats = set(), Counter()

    def check(data):
        try:
            value = sha(pcm16(data))
        except (ValueError, RuntimeError):
            stats["outside_scope"] += 1
            return
        if value in fresh:
            raise ValueError("Prior corpus contains an exact PCM match")
        stats["checked"] += 1
        prior.add(value)

    for path in root.rglob("*"):
        if ("rc12" in path.relative_to(root).parts or path.is_symlink()
                or path.suffix.lower() not in (".ogg", ".mp3", ".wav", ".ogv") or not path.is_file()):
            continue
        if path.stat().st_size > limit:
            stats["outside_scope"] += 1
            continue
        check(path.read_bytes())
    for archive in ("fsl-domestic.zip", "york-knocking.zip", "ESC-50-33c8ce9.zip"):
        with ZipFile(root / archive) as z:
            for info in z.infolist():
                if not info.filename.lower().endswith(".wav"):
                    continue
                if info.file_size > limit:
                    stats["outside_scope"] += 1
                    continue
                check(z.read(info))
    return dict(stats, distinct=len(prior), exact_matches=0)


def unzip_one(data, row):
    if (len(data) != row["compressed"] + 129 or data[:4] != b"PK\x03\x04"
            or struct.unpack_from("<H", data, 8)[0] != 8):
        raise ValueError("Unexpected ZIP header or range size")
    n, extra = struct.unpack_from("<HH", data, 26)
    pos = 30 + n + extra
    if data[30:30+n] != ("audio/" + row["id"][-6:] + ".wav").encode() or pos > 129:
        raise ValueError("Unexpected ZIP member")
    stream = zlib.decompressobj(-15)
    raw = stream.decompress(data[pos:pos+row["compressed"]], row["size"] + 1)
    if (not stream.eof or stream.unused_data or len(raw) != row["size"]
            or zlib.crc32(raw) != row["crc32"]):
        raise ValueError("Unexpected WAV length or checksum")
    return raw


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def download(row):
    request = Request(row["url"], headers={"Accept-Encoding": "identity"})
    archive = row["id"].startswith("realdesed-")
    if archive:
        start = row["offset"]
        stop = start + row["compressed"] + 128
        request.add_header("Range", f"bytes={start}-{stop}")
    with build_opener(NoRedirect()).open(request, timeout=45) as response:
        if archive:
            expected = f"bytes {start}-{stop}/{ZIP_SIZE[row['split']]}"
            if response.status != 206 or response.headers.get("Content-Range") != expected:
                raise ValueError("Server did not honor the exact range")
            data = unzip_one(response.read(stop - start + 2), row)
        elif response.status == 200:
            data = response.read(MAX_BYTES + 1)
        else:
            raise ValueError("Unexpected preview response")
    if len(data) > MAX_BYTES or sha(data) != row["sha256"]:
        raise ValueError("Source changed")
    return data


def materialize(path, digest, build):
    if path.is_symlink():
        raise ValueError("Refusing symlink")
    if path.exists():
        if path.stat().st_size > MAX_BYTES:
            raise ValueError("Oversized file")
        data = path.read_bytes()
    else:
        if build is None:
            raise FileNotFoundError(path.name + " missing, use --fetch to download")
        data = build()
        if len(data) > MAX_BYTES or sha(data) != digest:
            raise ValueError("Unexpected bytes for " + path.name)
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("xb") as f:
            f.write(data)
    if sha(data) != digest:
        raise ValueError("Existing file mismatch: " + path.name)
    return data


def prepare(root, row, fetch=False):
    extension = ".ogg" if row["id"].startswith("fs-") else ".wav"
    raw = root / "rc12" / "raw" / (row["id"] + extension)
    data = materialize(raw, row["sha256"], (lambda: download(row)) if fetch else None)
    pcm = pcm16(data)
    if sha(pcm) != row["pcm_sha256"] or round(len(pcm) / 32) != row["duration_ms"]:
        raise ValueError("PCM differs, check decoder & resampler versions")
    materialize(root / row["file"], row["wav_sha256"], lambda: wav_bytes(pcm))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="Path to audio-downloads, outside Git")
    parser.add_argument("--fetch", action="store_true", help="Download missing pinned sources")
    parser.add_argument("--include-extra", action="store_true", help="Also verify the second independent panel")
    parser.add_argument("--audit-pcm", action="store_true",
                        help="Compare local corpus and ESC-50, FSL and York ZIPs using normalized PCM")
    parser.add_argument("--audit-creators", nargs=3, type=Path, metavar=("TRAIN", "VAL", "TEST"),
                        help="RealDESED annotations_raw.csv files, processed locally")
    args = parser.parse_args()
    rows = manifest()
    if args.include_extra:
        rows.extend(extra_manifest())
    if args.audit_creators:
        print("RealDESED", audit_creators(rows, args.audit_creators, args.root))
    for row in rows:
        prepare(args.root, row, args.fetch)
    if args.audit_pcm:
        print("Historical PCM", audit_pcm(rows, args.root))
    print("RC12 holdout verified", dict(Counter(r['subgroup'] for r in rows)),
          "duration_ms", sum(r["duration_ms"] for r in rows))


if __name__ == "__main__":
    main()
