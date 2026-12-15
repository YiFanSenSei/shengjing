"""Small held-out Freesound challenge. These files have clip labels, not event boundaries."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import tempfile

HERE = Path(__file__).resolve().parent
CHECKSUM = "259bcf8c9c418c9cb3ed093d38fed384e2813556888394d77e5405f650adcfd4"
EXPECTED = Counter(doorbell=5, alarm=8, kitchen=8, call=6)


def fingerprint(row):
    source = row['id'].removeprefix('fs-')
    user = re.search(r'previews/\d+/\d+_(\d+)-', row.get('url', ''))
    return [source, row['sha256'], re.sub(r'[\W_]+', '', row.get('author', '').casefold()),
            user[1] if user else '']


def manifest():
    data = (HERE / 'fs32-sources.json').read_bytes().replace(b'\r\n', b'\n')
    if hashlib.sha256(data).hexdigest() != CHECKSUM:
        raise ValueError('FS32 differs from the frozen list')
    rows = json.loads(data)
    used = [set() for _ in range(4)]
    for name in ('knock-training-cc0', 'transfer-credits', 'ring-training', 'specialist-training',
                 'spectrum-training', 'room-training', 'holdout2', 'holdout21', 'holdout22',
                 'holdout24', 'holdout25', 'holdout26', 'holdout27', 'holdout28', 'fs29-sources'):
        for old in json.loads((HERE / (name+'.json')).read_text(encoding='utf8')):
            for group, value in zip(used, fingerprint(old), strict=True):
                if value:
                    group.add(value)
    if Counter(row['subgroup'] for row in rows) != EXPECTED:
        raise ValueError('Incomplete FS32 stratum')
    for row in rows:
        key, sha, name, uid = fingerprint(row)
        if (not key.isdecimal() or not uid or not name or not re.fullmatch('[0-9a-f]{64}', sha)
                or row['id'] != 'fs-'+key or row['role'] != 'holdout'
                or row['label'] != (row['subgroup'] if row['subgroup'] in ('doorbell', 'alarm') else 'control')
                or row['license'] not in ('CC0-1.0', 'CC-BY-4.0', 'CC-BY-3.0')
                or row['source'] != f'https://freesound.org/s/{key}/'
                or row['url'] != f'https://cdn.freesound.org/previews/{int(key)//1000}/{key}_{uid}-hq.ogg'
                or row['file'] != f'rc9fs/{key}.ogg'):
            raise ValueError('Invalid FS32 metadata for '+key)
        for group, value in zip(used, (key, sha, name, uid), strict=True):
            if value in group:
                raise ValueError('FS32 source overlaps: '+key)
            group.add(value)
    return rows


def prepare(folder, fetch=False):
    import numpy as np
    import ring_replay as replay
    for row in manifest():
        audio = replay.load_ogg(replay.source_file(folder, row, fetch))[0]
        if abs(len(audio)/16 - row['duration_ms']) > 2 or not np.isfinite(audio).all():
            raise ValueError('Unexpected FS32 audio for '+row['id'])
        yield 'fs32', row['id'], row['label'], 'clean', np.pad(audio, (16000, 16000))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('downloads', type=Path)
    parser.add_argument('--fetch', action='store_true', help='Download missing pinned files')
    parser.add_argument('--model', type=Path)
    parser.add_argument('--output', type=Path, help='Without --model/--output only verify files')
    args = parser.parse_args()
    if bool(args.model) != bool(args.output):
        parser.error('Provide --model and --output together')
    streams = prepare(args.downloads, args.fetch)
    if not args.model:
        print('Verified', sum(1 for _ in streams), 'FS32 recordings')
        return
    import contrast_replay
    import ring_replay as replay
    with tempfile.TemporaryDirectory() as work:
        path = Path(work) / 'fs32.bin'
        tracks = replay.prepare(args.model, [streams], path)
        results = replay.run(path, tracks, temporal=True)
    report = contrast_replay.summarize_recovery(results)
    index = {row['id']: row['subgroup'] for row in manifest()}
    if len(index) != len(results) or set(index) != {r[1] for r in results}:
        raise ValueError('Incomplete FS32 replay')
    report['clips'] = [dict(id=k, subgroup=index[k], label=label, before=old, after=new)
                       for _, k, label, _, _, (old, new) in results]
    report['unit'] = 'clip, 1000 ms leading and trailing silence, no onset truth'
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True)+'\n', encoding='utf8')
    if not report['passed']:
        raise SystemExit('Unexpected FS32 change. Inspect individual clips.')


if __name__ == '__main__':
    main()
