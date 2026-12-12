"""Replay frozen heads on the seven archived blind batches, without phone policy or retuning."""
import argparse
import hashlib
from pathlib import Path
import struct

import numpy as np

from chime_baseline import audited
from ring_replay import validation
from room_validation import metrics
from train_room import train, windows
from transfer29 import HERE, TARGETS, predict, read, sources, unit, write

# Strict allowlist. Each prefix identifies an existing ring_replay.prepare cache.
BATCHES = {
    '21': 'cache21/blind', '22': 'cache21/hold22', '24': 'v25/holdout24',
    '25': 'v25/holdout25', '26': 'v26/newholdout26', '27': 'v27/holdout27',
    '28': 'v28/holdout28',
}
CONDITIONS = ('clean', '10dB', '0dB')


def archived(root):
    metadata = sources()
    keys = {r['id'].removeprefix('fs-') for r in metadata}
    hashes = {r['sha256'] for r in metadata}
    authors = {r.get('author', '').casefold() for r in metadata} - {''}
    for number, stem in BATCHES.items():
        prefix = root/stem
        manifest = validation('holdout'+number)
        for row in manifest:
            key = row['id'].removeprefix('fs-')
            if key in keys or row['sha256'] in hashes or row['author'].casefold() in authors:
                raise ValueError('Recording overlap or known training author')
            keys.add(key)
            hashes.add(row['sha256'])
        recordist = {r['id']: r['author'].strip().casefold() for r in manifest}
        expected = [(r['id'], r['label'], c) for r in manifest for c in CONDITIONS]
        index = read(prefix.with_suffix('.json'))
        if [tuple(r[1:4]) for r in index] != expected:
            raise ValueError('Recording order differs from holdout'+number)
        with prefix.with_suffix('.bin').open('rb') as f:
            for _, key, label, condition, n in index:
                if n < 16000 or f.read(4) != struct.pack('>i', n):
                    raise ValueError('Unexpected audio length')
                f.seek(n*4, 1)
                count = n//4000-3
                data = np.fromfile(f, dtype='>f4', count=1062*count).reshape(count, 1062)
                yield number, label, condition, data[:, 6:1030].astype(np.float32), recordist[key]
            if f.read(5) != struct.pack('>i', -1):
                raise ValueError('Unexpected end of replay')


def room(embedding, weights):
    score = np.zeros((len(embedding), 2))
    for hops in (3, 5):
        x = windows(embedding, hops, hops == 5)
        for j, target in enumerate(TARGETS):
            vector = weights[target.upper()+str(hops)]
            # The doorbell vector already contains the sum of two classifiers.
            score[:, j] += (x @ vector[:-1]+vector[-1]) / (40000. if j == 0 else 20000.)
    return score


def classify(scores, threshold):
    hit = scores >= threshold
    positions = np.flatnonzero(hit.any(axis=1))
    first = 'none'
    if len(positions):
        pair = hit[positions[0]]
        first = 'both' if pair.all() else TARGETS[int(pair[1])]
    return dict(first=first, peak=scores.max(axis=0), doorbell=hit[:, 0].any(), alarm=hit[:, 1].any())


def summarize(rows):
    out = {}
    for label in (*TARGETS, 'control'):
        subset = [r for r in rows if r[1] == label]
        if not subset:
            continue
        flags = {
            'doorbell': lambda x: x['doorbell'],
            'alarm': lambda x: x['alarm'],
            'first_doorbell': lambda x: x['first'] == 'doorbell',
            'first_alarm': lambda x: x['first'] == 'alarm',
            'first_both': lambda x: x['first'] == 'both',
            'any': lambda x: x['first'] != 'none',
        }
        values = {'clips': len(subset)}
        for k, flag in flags.items():
            a, b = np.array([[flag(r[3]), flag(r[4])] for r in subset], dtype=bool).T
            values[k] = [int(a.sum()), int(b.sum()), int((~a & b).sum()), int((a & ~b).sum())]
        out[label] = values
    return out


def paired_intervals(rows):
    """Paired differences. Resample whole recordists, preserving clips and noise conditions."""
    rng = np.random.default_rng(70429)
    result = {}
    for label in (*TARGETS, 'control'):
        subset = [r for r in rows if r[1] == label]
        authors, groups = np.unique([r[5] for r in subset], return_inverse=True)
        def event(z):
            return z['first'] != 'none' if label == 'control' else z['first'] == label
        differences = np.array([int(event(r[4]))-int(event(r[3])) for r in subset])
        changes = np.bincount(groups, weights=differences)
        sizes = np.bincount(groups)
        draws = rng.integers(len(authors), size=(10000, len(authors)))
        samples = changes[draws].sum(axis=1) / sizes[draws].sum(axis=1)
        result[label] = dict(recordist_groups=len(authors), change=round(float(differences.mean()), 5),
                             interval_95=np.quantile(samples, [.025, .975]).round(5).tolist())
    return result


def frozen(model_path, baseline_path, validation_path):
    validation_report = read(validation_path)
    if hashlib.sha256(model_path.read_bytes()).hexdigest() != validation_report['model_sha256']:
        raise ValueError('Expected the frozen model matching the validation report')
    with np.load(model_path, allow_pickle=False) as f:
        dictionary = unit(f['prototypes'].astype(np.float32))
        weights = f['coefficients']
        cutoffs = f['thresholds']
    thresholds = validation_report['thresholds']
    if not np.array_equal(cutoffs, [thresholds['transfer/'+k] for k in TARGETS]):
        raise ValueError('Mismatched thresholds')
    reference = [thresholds['room/'+k] for k in TARGETS]
    with np.load(baseline_path, allow_pickle=False) as f:
        baseline = dict(f)
    return dictionary, weights, cutoffs, baseline, reference, validation_report


def replay(root, model_path, baseline_path, output, validation_path):
    dictionary, weights, cutoffs, baseline, reference, validation_report = frozen(
        model_path, baseline_path, validation_path)
    thresholds = validation_report['thresholds']
    rows = []
    for batch, label, condition, x, recordist in archived(root):
        a = classify(room(x, baseline), reference)
        b = classify(predict(x, dictionary, weights), cutoffs)
        rows.append((batch, label, condition, a, b, recordist))
    ranking = {}
    for condition in CONDITIONS:
        group = [r for r in rows if r[2] == condition]
        for j, target in enumerate(TARGETS):
            truth = [r[1] == target for r in group]
            for i, name in enumerate(('room', 'transfer')):
                scores = [r[3+i]['peak'][j] for r in group]
                ranking[f'{name}/{target}/{condition}'] = metrics(truth, scores)
    totals = summarize(rows)
    by_condition = {c: summarize([r for r in rows if r[2] == c]) for c in CONDITIONS}
    by_batch = {g: summarize([r for r in rows if r[0] == g]) for g in BATCHES}
    means = {k: float(np.mean([r['average_precision'] for key, r in ranking.items()
                               if key.startswith(k+'/')])) for k in ('room', 'transfer')}
    report = dict(count_order=['room', 'transfer', 'transfer_only', 'room_only'],
                  thresholds=thresholds, clips=len(rows), recordings=len(rows)//len(CONDITIONS),
                  model_sha256=validation_report['model_sha256'], macro_ap=means, metrics=ranking,
                  paired_rate_differences=paired_intervals(rows),
                  total=totals, by_condition=by_condition, by_batch=by_batch)
    print('Macro AP', means)
    print(totals)
    write(output, report)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('root', 'model', 'room_model', 'report'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--refit', type=Path, metavar='ROOM_CACHE',
                        help='retrain the reference on the same audited rows before replay')
    parser.add_argument('--validation', type=Path, default=HERE/'transfer29-validation.json')
    args = parser.parse_args()
    if args.refit:
        np.savez(args.room_model, **train(args.refit, audited()))
    replay(args.root, args.model, args.room_model, args.report, args.validation)
