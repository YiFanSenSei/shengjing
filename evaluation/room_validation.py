"""Four-fold grouped ablation. These are clip ranking metrics, not phone actions."""
import argparse
from collections import Counter
import json
from pathlib import Path

import numpy as np
from scipy.stats import rankdata

from train_room import dataset, fit
from room_audio import HERE, records


def metrics(truth, scores):
    truth = np.asarray(truth, dtype=bool)
    scores = np.asarray(scores)
    p = int(truth.sum())
    n = len(truth)-p
    if not n or not p:
        raise ValueError('Both classes required for ranking')
    auc = (rankdata(scores)[truth].sum() - p*(p+1)/2)/(p*n)
    order = np.argsort(-scores, kind='stable')
    last = np.r_[np.diff(scores[order]) != 0, True]
    tp = np.cumsum(truth[order])[last]
    ap = np.diff(np.r_[0, tp]) @ (tp/np.arange(1, len(scores)+1)[last]) / p
    return dict(positives=p, negatives=n, average_precision=round(float(ap), 5),
                roc_auc=round(float(auc), 5))


def predictions(cache, train, val):
    result = {}
    targets = ('doorbell', 'alarm')
    for hops, root in [(3, False), (5, True)]:
        # View 0 is the original, view 2 adds an equally loud training-room
        # background, view 5 uses only filtering and artificial reflections.
        test = dataset(cache, val, hops, root, {0, 2, 5})
        for method, views in [('original', {0}), ('augmented', None)]:
            inputs = dataset(cache, train, hops, root, views)
            for target in targets:
                w = fit(inputs, target)
                key = (method, target)
                z = (test[0] @ w[:-1] + w[-1])/10000.
                result[key] = result.get(key, 0.) + z/2
            del inputs
    for target in targets:
        # Blend logits before pooling. The phone uses one combined weight vector.
        result['balanced', target] = (result['original', target] + result['augmented', target])/2
    return {k: np.maximum.reduceat(v, test[2]) for k, v in result.items()}


def cross_validate(cache, rows, folds):
    if set(folds) != {r['id'] for r in rows} or set(folds.values()) != set(range(4)):
        raise ValueError('Invalid fold assignment')
    counts, truth, conditions = [], [], []
    scores = {}
    for i in range(4):
        train = [r for r in rows if folds[r['id']] != i]
        val = [r for r in rows if folds[r['id']] == i]
        counts.append(dict(Counter(r['label'] for r in val)))
        print('Fold', i, counts[-1], flush=True)
        for r in val:
            for condition in (['clean', '0dB'] if r['label']=='knock' else ['clean', '0dB', 'filtered']):
                truth.append(r['label'])
                conditions.append(condition)
        for k, v in predictions(cache, train, val).items():
            scores.setdefault(k, []).extend(v.tolist())
    result = {}
    for (method, target), v in scores.items():
        for c in ('clean', '0dB', 'filtered'):
            mask = np.asarray(conditions)==c
            result['/'.join((method, target, c))] = metrics(np.asarray(truth)[mask]==target, np.asarray(v)[mask])
    return dict(folds=counts, metrics=result)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    folds = json.loads((HERE/'room-folds.json').read_text(encoding='utf8'))
    result = cross_validate(args.cache, records(), folds)
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True)+'\n', encoding='utf8')
