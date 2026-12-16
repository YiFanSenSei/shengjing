"""Probe frozen PretrainedSED features on RC12 training data. No phone export."""
import json

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

import teacher15
import train_residence


def load(rows, name):
    """Each recording retains its own time axis throughout feature preparation."""
    scores, vectors = [], []
    for row in rows:
        with np.load(teacher15.CACHE / name / (row['id']+'.npz'), allow_pickle=False) as z:
            n = int(z['n_samples'])
            p, e = z['p'], z['e'].astype(np.float32)
            if (str(z['audio_sha256']) != row['sha256']
                    or str(z['weights_sha256']) != teacher15.WEIGHTS[name]
                    or z['classes'][[135, 127]].tolist() != ['Doorbell', 'Ding-dong']
                    or not np.isfinite(e).all() or not np.isfinite(p).all()
                    or p.shape != ((n+3999)//4000, 447) or len(p) != len(e)):
                raise ValueError('Teacher cache mismatch ' + row['id'])
            scores.append(p[:, [135, 127]])
            vectors.append(e / np.maximum(np.linalg.norm(e, axis=1, keepdims=True), 1e-8))
    return scores, vectors


def interval_mask(row, length, margin=0):
    start = np.arange(length) * 250
    mask = np.zeros(length, dtype=bool)
    for left, right in row['intervals_ms']:
        mask |= (start+250 > left-margin) & (start < right+margin)
    return mask


def examples(cue, row, target, home):
    """Sample only a training row. Equal weight per recording within each class."""
    index = np.arange(len(cue))
    if target:
        allowed = interval_mask(row, len(cue)) if home else np.ones(len(cue), dtype=bool)
        if not allowed.any():
            raise ValueError('No annotated doorbell frame ' + row['id'])
        peak = np.where(allowed, cue, -1).argmax()
        yield index[allowed & (np.abs(index-peak) <= 1)], True
        if not home:
            return
        index = index[~interval_mask(row, len(cue), margin=750)]
    if len(index):
        # The highest-scoring distractor and local context, plus background coverage.
        peak = index[cue[index].argmax()]
        background = index[np.linspace(0, len(index)-1, 4, dtype=int)]
        yield np.union1d(background, index[np.abs(index-peak) <= 1]), False


def logistic(x, target, weight):
    x = np.asarray(x, dtype=np.float64)
    target, weight = np.asarray(target), np.asarray(weight)
    weight = .5*weight / np.where(target, weight[target].sum(), weight[~target].sum())
    reg = 1e-4

    def loss(theta):
        score = x @ theta[:-1] + theta[-1]
        err = weight * (expit(score) - target)
        value = weight @ (np.logaddexp(0, score) - target*score)
        return (value + .5*reg * (theta[:-1] @ theta[:-1]),
                np.r_[x.T @ err + reg*theta[:-1], err.sum()])

    result = minimize(loss, np.zeros(x.shape[1]+1), method='L-BFGS-B', jac=True,
                      options={'maxiter': 100})
    if not result.success:
        raise ValueError(result.message)
    return result.x


def rank(rows, scores, target, home):
    ids = np.flatnonzero(home)
    peaks = np.asarray([scores[i].max() for i in ids])
    order = ids[np.argsort(-peaks, kind='stable')]
    hit = target[order]
    ap = np.mean((np.cumsum(hit)/np.arange(1, len(order)+1))[hit])
    overlap = sum(interval_mask(rows[i], len(scores[i]))[scores[i].argmax()]
                  for i in ids[target[ids]])
    return dict(ap=round(float(ap), 6), top100=int(hit[:100].sum()), peak_overlap=int(overlap))


def compare(rows, scores, features):
    home = np.asarray([r['author_group'].startswith('home/') for r in rows])
    folds = np.asarray([r['fold'] for r in rows])
    target = np.asarray([r.get('audited_label', r['label']) == 'doorbell' for r in rows])
    if home.sum() != 240 or target[home].sum() != 100 or target.sum() != 197:
        raise ValueError('Check RC12 training labels')
    direct = [s.max(1) for s in scores]
    predicted = [None] * len(rows)
    for fold in range(4):
        x, y, weights = [], [], []
        for i in np.flatnonzero(folds != fold):
            for index, label in examples(direct[i], rows[i], target[i], home[i]):
                x.append(features[i][index])
                y.extend([label]*len(index))
                weights.extend([1/len(index)]*len(index))
        theta = logistic(np.vstack(x), y, weights)
        for i in np.flatnonzero(home & (folds == fold)):
            # No annotation or peak selection on the scored side of the split.
            predicted[i] = features[i] @ theta[:-1] + theta[-1]
    baseline = rank(rows, direct, target, home)
    probe = rank(rows, predicted, target, home)
    return dict(direct=baseline, probe=probe, change={
        key: round(probe[key]-baseline[key], 6) for key in baseline})


def main():
    rows = train_residence.sources()
    if len(rows) != 708 or any(r.get('split') != 'train' for r in rows):
        raise ValueError('Refusing non-training recordings')
    scores, features = [], []
    for name in teacher15.WEIGHTS:
        p, e = load(rows, name)
        print(name, json.dumps(compare(rows, p, e)), flush=True)
        scores.append(p)
        features.append(e)
    p = [np.mean(block, axis=0) for block in zip(*scores, strict=True)]
    e = [np.concatenate(block, axis=1) / np.float32(np.sqrt(len(block)))
         for block in zip(*features, strict=True)]
    print('ensemble', json.dumps(compare(rows, p, e)), flush=True)


if __name__ == '__main__':
    main()
