"""Re-train four verifiers and replay development recordings out of fold.

This evaluates actual alert changes on three views per recording. Timestamps
and labels are used for scoring after Java exits. No holdout manifest is read.
Set OPENBLAS_NUM_THREADS=1. Use train_temporal.py for the separate AP ablation.
"""
import argparse
from collections import Counter
import hashlib
import itertools
import json
from pathlib import Path
import tempfile

import numpy as np

import contrast_replay
import ring_replay
import room_audio
import temporal_audio
import temporal_replay
import timed_replay
import train_temporal as trainer


CONDITIONS = ('clean', '10dB', '0dB')


def clips(records, downloads, backgrounds, offsets):
    for r in records:
        if r['role'] != 'development' or r['split'] != 'train':
            raise ValueError('Non-development source')
        src = room_audio.load_ogg(room_audio.source_file(downloads, r, False))[0]
        views = room_audio.views(src, r['id'], r['label'], backgrounds)
        for condition, signal in zip(CONDITIONS, itertools.islice(views, 3), strict=True):
            if len(signal) - len(src) - 16000 != offsets[r['id'], condition]:
                raise ValueError('Augmentation timing changed')
            yield 'home32-dev', r['id'], r['label'], condition, signal


def timings(records, cache):
    offsets = {}
    for r in records:
        with np.load(temporal_audio.cache_file(cache, r), allow_pickle=False) as f:
            lead = f['lead']
        if len(lead) != 3 or lead[0] != 16000 or lead.min() < 16000 or lead.max() >= 20000:
            raise ValueError('Invalid development timing')
        for name, n in zip(CONDITIONS, lead, strict=True):
            offsets[r['id'], name] = int(n)
    return offsets


def summarize(rows, records, offsets):
    lookup = {r['id']: r for r in records}
    keys = {(r['id'], c) for r in records for c in CONDITIONS}
    if (len(keys) != len(rows) or keys != set(offsets) or
            {(r[1], r[3]) for r in rows} != keys):
        raise ValueError('Incomplete development cohort')
    refs, lead, scored = {}, {}, []
    for group, key, label, condition, samples, traces in rows:
        if group != 'home32-dev' or label != lookup[key]['label']:
            raise ValueError('Unexpected development source')
        if label == 'control':
            continue
        # The same recording has one timeline per augmentation.
        refs[condition, key] = (label, lookup[key]['intervals_ms'])
        lead[condition, key] = offsets[key, condition]
        scored.append((condition, key, label, condition, samples, traces))
    report = contrast_replay.summarize_recovery(rows)
    report['timed'] = timed_replay.compare(scored, refs, lead_samples=lead)
    report['passed'] &= report['timed']['passed']
    report['first_by_condition'] = temporal_replay.conditioned(rows)
    return report


def fit_fold(data, x, fold):
    train = data.fold != fold
    if set(data.group[train]) & set(data.group[~train]):
        raise ValueError('Training overlaps the evaluation fold')
    heads = [trainer.fit(data, x, train, seed) for seed in trainer.SEEDS]
    return trainer.export(heads)


def compare(downloads, model, room_cache, home_cache):
    records = trainer.sources()
    homes = [r for r in records if r.get('role') == 'development']
    offsets = timings(homes, home_cache)
    data = trainer.Clips(trainer.views(records, room_cache, home_cache))
    x = data.features()
    backgrounds = [room_audio.read_background(downloads, k) for k in room_audio.DEMAND]
    cohorts, results = [], {'first': [], 'F': []}
    for fold in range(4):
        held = [r for r in homes if r['fold'] == fold]
        code = fit_fold(data, x, fold)
        cohorts.append(dict(fold=fold, test_files=len(held),
                            test_creator_groups=len({r['author_group'] for r in held}),
                            labels=Counter(r['label'] for r in held),
                            weights_java_sha256_lf=hashlib.sha256(code.encode()).hexdigest()))
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'stream.bin'
            weights = Path(folder) / 'TemporalWeights.java'
            weights.write_text(code, encoding='utf8', newline='\n')
            tracks = ring_replay.prepare(model, [clips(held, downloads, backgrounds, offsets)], path)
            for name, rows in results.items():
                rows.extend(ring_replay.run(path, tracks, temporal=True, first=name == 'first',
                                             fold_weights=weights))
        print('completed fold', fold, len(held), flush=True)
    if any(a[:5] != b[:5] or a[5][0] != b[5][0]
           for a, b in zip(results['first'], results['F'], strict=True)):
        raise ValueError('The RC8 traces differ between verifiers')
    return dict(recordings=len(homes), creator_groups=len({r['author_group'] for r in homes}),
                views=len(offsets), folds=cohorts,
                results={k: summarize(v, homes, offsets) for k, v in results.items()})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'room_cache', 'home_cache', 'output'):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    result = compare(args.downloads, args.model, args.room_cache, args.home_cache)
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + '\n', encoding='utf8')
    if not result['results']['F']['passed']:
        raise SystemExit('Unexpected development alert change. Inspect the report.')
