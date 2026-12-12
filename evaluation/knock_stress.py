"""Replay a shifted, noisier mix of the historical short-knock set; do not fit on this sweep."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import tempfile

import numpy as np

from audio_baseline import DEMAND, mix_at_snr
from continuous_background import read_background
from doorbell_probe import load_ogg
from noisy_recognition import source_file
from ring_guard import compare_tracks, regression_free
from ring_replay import prepare, run


def mixes(downloads):
    rooms = [read_background(downloads, key) for key in DEMAND]
    seen = set()
    for part in ('corpus', 'extra', 'frozen'):
        manifest = Path(__file__).with_name('recognition-015-' + part + '.json')
        for row in json.loads(manifest.read_text(encoding='utf8')):
            if row['sha256'] in seen:
                raise ValueError('Repeated source')
            seen.add(row['sha256'])
            audio = load_ogg(source_file(downloads, row, False))[0]
            seed = int(hashlib.sha256(row['id'].encode()).hexdigest()[:12], 16)
            # Unlike impact_replay.sources, use the next room and a new offset.
            room = rooms[(seed + 1) % len(rooms)]
            start = (seed + 17 * 16000) % (len(room) - len(audio) + 1)
            for level in (0, -3):
                mixed, _ = mix_at_snr(audio, room[start:start + len(audio)], level)
                yield (row['subgroup'], row['id'], row['label'], f'{level}dB',
                       np.pad(mixed, (16000, 16000)))


def report(tracks):
    groups = {}
    for group, _, label, condition, _, pair in tracks:
        target = group if label == 'knock' else 'non_knock'
        counts = groups.setdefault(condition + '/' + target, Counter())
        counts['clips'] += 1
        for name, events in zip(('rc2', 'rc3'), pair, strict=True):
            counts[name] += int(any(kind == 'knock' and not revised for kind, revised, _ in events))
    return dict(knock_clips=groups, changes=compare_tracks(tracks))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as cache:
        binary = Path(cache) / 'tracks.bin'
        records = prepare(args.model, [mixes(args.downloads)], binary)
        result = report(run(binary, records, knock=True))
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + '\n', encoding='utf8')
    if not regression_free(result['changes']):
        raise SystemExit('Individual regressions. Inspect comparison before accepting.')
