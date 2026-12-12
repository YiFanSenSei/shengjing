"""Separate, clean-only evaluation of the frozen transfer heads on two new sources."""
import argparse
from collections import Counter
from pathlib import Path
import struct

import numpy as np

from transfer29 import HERE, predict, read, sources, write
from transfer29_replay import classify, frozen, room, summarize

EXPECTED = {
    'realdesed': {'doorbell': 48, 'control': 43},
    'kr': {'doorbell': 18, 'control': 19, 'alarm': 2},
}


def records(prefix):
    train = sources()
    ids = {r['id'].removeprefix('fs-') for r in train}
    hashes = {r['sha256'] for r in train}
    expected = {}
    for name, counts in EXPECTED.items():
        rows = read(HERE/f'home29-{name}.json')
        eligible = [row for row in rows if row['label'] not in ('unspecified', 'knock')]
        if Counter(row['label'] for row in eligible) != counts:
            raise ValueError('Unexpected enrollment-free sample count')
        for row in eligible:
            key = row['id'].removeprefix('fs-')
            if key in ids or row['sha256'] in hashes:
                raise ValueError('Duplicated or training recording')
            ids.add(key)
            hashes.add(row['sha256'])
            expected[name, row['id']] = row
    with prefix.with_suffix('.bin').open('rb') as f:
        for name, key, label, group, n in read(prefix.with_suffix('.json')):
            if n < 16000 or f.read(4) != struct.pack('>i', n):
                raise ValueError('Mismatched replay index')
            count = n//4000-3
            f.seek(n*4, 1)
            if name not in EXPECTED or label in ('unspecified', 'knock'):
                f.seek(1062*count*4, 1)
                continue
            row = expected.pop((name, key))
            if row['label'] != label or row['subgroup'] != group:
                raise ValueError('Unexpected recording label')
            matrix = np.fromfile(f, dtype='>f4', count=1062*count).reshape(count, 1062)
            yield name, row, matrix[:, 6:1030].astype(np.float32)
        if expected or f.read(5) != struct.pack('>i', -1):
            raise ValueError('Incomplete recording list or replay data')


def aligned(score, cutoff, spans):
    # The padding at the start is 1 s and the first window ends at 1 s.
    # Echo the event tolerance in lesson_replay.py, not the phone policy.
    time = np.flatnonzero(score[:, 0] >= cutoff[0])*250
    return any(lo <= t <= hi+1000 for t in time for lo, hi in spans)


def replay(prefix, model_path, baseline_path, validation, output):
    dictionary, weights, cutoffs, baseline, reference, audit = frozen(
        model_path, baseline_path, validation)
    rows, during = [], []
    for name, record, x in records(prefix):
        previous, candidate = room(x, baseline), predict(x, dictionary, weights)
        label = record['label']
        rows.append((name, label, 'clean', classify(previous, reference), classify(candidate, cutoffs)))
        if name == 'realdesed' and label == 'doorbell':
            during.append((aligned(previous, reference, record['bell_ms']),
                           aligned(candidate, cutoffs, record['bell_ms'])))
    result = {name: summarize([r for r in rows if r[0] == name]) for name in EXPECTED}
    a, b = np.asarray(during, dtype=bool).T
    result['realdesed']['doorbell']['during_event'] = [
        int(a.sum()), int(b.sum()), int((~a & b).sum()), int((a & ~b).sum())]
    print(result)
    write(output, dict(count_order=['room', 'transfer', 'transfer_only', 'room_only'],
                       condition='clean', model_sha256=audit['model_sha256'],
                       thresholds=audit['thresholds'], by_source=result))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('prefix', 'model', 'room_model', 'output'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--validation', type=Path, default=HERE/'transfer29-validation.json')
    args = parser.parse_args()
    replay(args.prefix, args.model, args.room_model, args.validation, args.output)
