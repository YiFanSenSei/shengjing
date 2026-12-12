"""Fit two causal kernel ridge heads to quantized, shared YAMNet recording prototypes."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.linalg import solve
from scipy.ndimage import maximum_filter1d

from chime_baseline import audited
from chime_compare import compare
from room_audio import HERE, VIEWS, cache_file
from train_room import smooth

TARGETS = ('doorbell', 'alarm')
DEGREES = (3, 2)
LAMBDA = 1.
VIEWS_USED = (0, 1, 2, 5, 7, 10, 13, 15)
TEST = {0: 'clean', 2: '0dB', 5: 'filtered'}


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def write(path, values):
    path.write_text(json.dumps(values, indent=2, sort_keys=True, allow_nan=False)+'\n', encoding='utf8')


def sources():
    rows = sorted(audited(), key=lambda r: r['fold'])
    groups = read(HERE/'chime-groups.json')
    if (len(rows) != 468 or any(r['split'] != 'train' for r in rows)
            or len({r['sha256'] for r in rows}) != len(rows)
            or {r['fold'] for r in rows} != set(range(4))):
        raise ValueError('Expected the audited training split')
    if len({(groups[r['id']], r['fold']) for r in rows}) != len({groups[r['id']] for r in rows}):
        raise ValueError('A recordist occurs in multiple folds')
    return rows


def unit(x):
    return x/np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-7)


def frames(embedding):
    if (embedding.ndim != 2 or embedding.shape[1] != 1024 or not len(embedding)
            or not np.isfinite(embedding).all() or embedding.min() < 0 or embedding.max() > 255):
        raise ValueError('Expected a nonempty matrix of 1024 YAMNet embedding values per frame')
    return unit(embedding.astype(np.float32)**.25)


def prototype(views):
    # All transforms here are local to one training recording, without cross-source statistics.
    vectors = np.stack([unit(frames(x).mean(0)) for i, x in enumerate(views) if i in VIEWS_USED])
    z = vectors[0]+unit(vectors.sum(0))
    return np.rint(255*z/max(z.max(), 1e-7)).astype(np.uint8)


def extract(cache, row):
    with np.load(cache_file(cache, row), allow_pickle=False) as data:
        sizes, embedding = data['sizes'], data['e']
    if (sizes.shape != (5 if row['label'] == 'knock' else len(VIEWS),)
            or sizes.min() <= 0 or embedding.shape != (sizes.sum(), 1024)
            or embedding.dtype != np.uint8):
        raise ValueError('Invalid room cache')
    return np.split(embedding, np.cumsum(sizes)[:-1])


def fit(codebook, labels):
    dictionary = unit(codebook.astype(np.float32))
    kernel = dictionary @ dictionary.T
    weights = []
    for target, d in zip(TARGETS, DEGREES):
        y = (labels == target).astype(np.float64)
        if not 0 < y.sum() < len(y):
            raise ValueError('Both classes required')
        weights.append(solve(kernel**d+LAMBDA*np.eye(len(y)), y, assume_a='pos'))
    return np.stack(weights, axis=1).astype(np.float32)


def predict(embedding, dictionary, weights):
    """One independent recording. Returns raw evidence, one row every 250 ms."""
    x = frames(embedding)
    # origin=7 moves the 16-sample filter entirely into current/past positions.
    trailing = (unit(smooth(x, 8)), unit(maximum_filter1d(x, size=16, axis=0,
                                                        origin=7, mode='constant', cval=0)))
    scores = [((z @ dictionary.T)**d) @ weights[:, j] for j, (z, d)
              in enumerate(zip(trailing, DEGREES))]
    return np.stack(scores, axis=1)


def train(cache, model, report):
    rows = sources()
    labels = np.array([r['audited_label'] for r in rows])
    folds = np.array([r['fold'] for r in rows])
    codebook, tests = [], []
    for i, row in enumerate(rows):
        views = extract(cache, row)
        codebook.append(prototype(views))
        tests.extend((i, c, views[j].copy()) for j, c in TEST.items() if j < len(views))
    codebook = np.stack(codebook)
    result = []
    for f in range(4):
        # No held-out prototype or target is used by this fold.
        select = folds != f
        dictionary = unit(codebook[select].astype(np.float32))
        weights = fit(codebook[select], labels[select])
        for i, condition, x in tests:
            if folds[i] != f:
                continue
            z = predict(x, dictionary, weights)
            if len(x) > 20:
                # Keep identical matrix dimensions to avoid BLAS accumulation order differences.
                masked = x.copy()
                masked[20:] = 0
                np.testing.assert_array_equal(predict(masked, dictionary, weights)[:20], z[:20])
            result.append((labels[i], condition, *z.max(axis=0)))
        print('Completed fold', f, flush=True)
    truth, conditions, db, clock = zip(*result)
    scores = np.stack((db, clock), axis=1)
    measured, thresholds = compare(np.array(truth), np.array(conditions), {'transfer': scores})
    baseline = read(HERE/'chime-validation.json')
    measured.update({k: v for k, v in baseline['metrics'].items() if k.startswith('room/')})
    thresholds.update({k: v for k, v in baseline['thresholds'].items() if k.startswith('room/')})
    means = {k: float(np.mean([r['average_precision'] for key, r in measured.items()
                               if key.startswith(k+'/')])) for k in ('room', 'transfer')}
    np.savez_compressed(model, prototypes=codebook, coefficients=fit(codebook, labels),
                        thresholds=np.array([thresholds['transfer/'+target] for target in TARGETS]))
    report_data = dict(method='transfer29', training_views=VIEWS_USED,
                       source_labels=dict(Counter(labels.tolist())), validation_views=len(result),
                       metrics=measured, macro_ap=means, thresholds=thresholds,
                       model_sha256=hashlib.sha256(model.read_bytes()).hexdigest())
    write(report, report_data)
    print(means, thresholds)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('model', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    train(args.cache, args.model, args.report)
