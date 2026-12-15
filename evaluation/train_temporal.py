"""Learn a small causal bell verifier with interval and recording-level supervision.

No home32 holdout list or evaluation audio is loaded. Older source metadata is
used only to reject overlaps. Run with OPENBLAS_NUM_THREADS=1 for reproducible
quantization. Evaluation of notifications is a separate Java replay.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.special import expit, softmax

from chime_baseline import audited
from room_audio import HERE, cache_file
from room_validation import metrics
import temporal_audio
from temporal_replay import authors, development
from train_room import hardest

VIEWS = (0, 1, 2, 4, 5, 8, 10, 13)
SEEDS = (33, 77)
UNITS = 12
SCALE = 10000


def sources():
    """Keep the original author folds and put each new group in just one fold."""
    groups = json.loads((HERE/'chime-groups.json').read_text(encoding='utf8'))
    rows = [dict(row, author_group='room/' + str(groups[row['id']])) for row in audited()]
    home = development()
    representatives = json.loads((HERE/'home32-groups.json').read_text(encoding='utf8'))
    raw_groups = {row['id']: row['group'] for row in home}
    if (set(representatives) != set(raw_groups) or len(set(representatives.values())) != 122 or
            any(representatives.get(rep) != rep or rep > key for key, rep in representatives.items())):
        raise ValueError('Incomplete or unstable creator groups')
    for row in home:
        # Official creator annotations link several CC0 recordings that have
        # no public author names. Use only the representative recording ID.
        key = raw_groups[representatives[row['id']]]
        digest = hashlib.sha256(('temporal-v1/' + key).encode()).hexdigest()
        rows.append(dict(row, author_group='home/' + key, fold=int(digest[:8], 16) % 4))
    if len({r['sha256'] for r in rows}) != len(rows) or len({r['id'] for r in rows}) != len(rows):
        raise ValueError('Duplicate training recording')
    groups, credited = {}, {}
    for row in rows:
        if (row['split'] != 'train' or row.get('role', 'development') != 'development'
                or groups.setdefault(row['author_group'], row['fold']) != row['fold']
                or any(credited.setdefault(name, row['fold']) != row['fold'] for name in authors([row]))):
            raise ValueError('Non-development source or split author group')
    return rows


def views(rows, room_cache, home_cache):
    for row in rows:
        home = row.get('role') == 'development'
        if row['split'] != 'train' or ('role' in row and not home):
            raise ValueError('Refusing an evaluation recording')
        label = row.get('audited_label', row['label'])
        path = temporal_audio.cache_file(home_cache, row) if home else cache_file(room_cache, row)
        with np.load(path, allow_pickle=False) as data:
            cues, sizes = data['y'], data['sizes']
            lead = data['lead'] if home else None
        if (len(sizes) != (3 if home else (5 if row['label'] == 'knock' else 16))
                or cues.shape != (sum(sizes), 32) or not np.isfinite(cues).all()
                or cues.min() < 0 or cues.max() > 1 or np.any(sizes <= 0)
                or (home and (lead.shape != (3,) or lead[0] != 16000
                              or lead.min() < 16000 or lead.max() >= 20000))):
            raise ValueError('Invalid cache entry for ' + row['id'])
        for j, y in enumerate(np.split(cues, np.cumsum(sizes)[:-1])):
            if j not in VIEWS:
                continue
            active = np.ones(len(y), dtype=bool)
            if home and label != 'control':
                # Limit the search for a positive training instance to the event.
                # Only the training labels use future annotations. The network
                # receives neither timestamps nor interval boundaries.
                ms = 1000 + np.arange(len(y))*250 - lead[j]/16
                active[:] = False
                for start, end in row['intervals_ms']:
                    active |= (ms >= start + 100) & (ms <= end + 750)
                if not active.any():
                    raise ValueError('Unaligned source ' + row['id'])
            yield row['id'], row['author_group'], row['fold'], label, j, home, y, active


class Clips:
    """Time operations reset at each recording or augmented view."""

    def __init__(self, stream):
        key, group, fold, label, view, home, y, active = zip(*stream)
        self.key, self.group = np.asarray(key), np.asarray(group)
        self.fold, self.label = np.asarray(fold), np.asarray(label)
        self.view, self.home = np.asarray(view), np.asarray(home)
        self.size = np.asarray(list(map(len, y)))
        self.start = np.cumsum(self.size) - self.size
        self.y, self.active = np.vstack(y), np.hstack(active)
        self.pos = np.arange(len(self.y))
        self.clip = np.repeat(np.arange(len(y)), self.size)
        self.age = self.pos - self.start[self.clip]
        self.clean = np.maximum.accumulate(np.where(self.view == 0, np.arange(len(y)), 0))
        if not np.array_equal(self.key[self.clean], self.key) or np.any(self.view[self.clean]):
            raise ValueError('Each recording must start with its original view')
        p = np.sqrt(self.y)
        self.hint = self.mean(p[:, :2].max(1) + .35*p[:, 2:7].max(1) + .24*p[:, [13, 20]].max(1), 3)

    def mean(self, x, n, lag=0):
        cumulative = np.cumsum(x, axis=0, dtype=np.float64)
        cumulative = np.concatenate([cumulative, np.zeros_like(cumulative[:1])])
        end = self.pos - lag
        floor = self.start[self.clip] - 1
        return ((cumulative[np.maximum(floor, end)] -
                 cumulative[np.maximum(floor, end-n)])/n).astype(np.float32)

    def peak(self, x, n):
        peak = x.copy()
        for i in range(1, n):
            np.maximum(peak, x[self.pos - np.minimum(self.age, i)], out=peak)
        return peak

    def best_index(self, value):
        return hardest(value, self.start)

    def best(self, value):
        return np.maximum.reduceat(value, self.start)

    def features(self, ordered=True):
        """Seven hops, or a pooled ablation with the same time horizon."""
        x = np.sqrt(self.y)
        periods = [self.mean(x, 2), self.mean(x, 2, 2), self.mean(x, 3, 4)] if ordered else [self.mean(x, 7)]
        return np.hstack([*periods, self.peak(x, 5)])

    def outside_bell(self):
        """Same-home hard negatives. Leave a 1.25 s gap after the training mask."""
        outside = (self.label[self.clip] == 'doorbell') & ~self.active & (self.age >= 4)
        for lag in range(1, 6):
            outside &= ~self.active[self.pos - np.minimum(self.age, lag)]
        return outside


def bags(d, train):
    """Weakly supervised max pooling with clean-view alignment and hard negatives."""
    target = d.label == 'doorbell'
    allowed = (d.age >= 4) & d.active
    outside = d.outside_bell()
    regular = np.flatnonzero(train & d.best(allowed))
    extra = np.flatnonzero(train & d.best(outside))
    y = np.r_[target[regular], np.zeros(len(extra))].astype(np.float32)
    index = np.r_[regular, extra]
    # Home recordings keep their original per-recording weight. Creator groups
    # affect fold assignment and uncertainty, never the frozen full-fit model.
    weight_group = np.where(d.home, d.key, d.group)
    counts = Counter(weight_group[train])
    weights = np.where(d.view == 0, 3., 1.) * np.where(d.home, 1.4, 1.) * np.where(d.label == 'alarm', 1.7, 1.)
    weights /= np.sqrt([max(1, counts[group]) for group in weight_group])
    weights = weights[index]
    if len(set(y)) != 2:
        raise ValueError('Training requires both classes')
    weights /= np.where(y > 0, 2*(weights @ y), 2*(weights @ (1-y)))

    def pick(z):
        return np.r_[d.best_index(np.where(allowed, z, -1.e5))[regular],
                     d.best_index(np.where(outside, z, -1.e5))[extra]]

    centers = d.best_index(np.where(allowed, d.hint, -1.))
    aligned = d.age[centers[d.clean]] * d.size / d.size[d.clean]
    prior = pick(d.hint)
    clean = pick(d.hint - .25*(d.age - aligned[d.clip])**2)
    grid = np.rint(np.linspace(d.start[index] + 4, d.start[index] + d.size[index] - 1, 14)).astype(int)
    indices = np.vstack([prior, clean, prior-1, prior+1, clean-1, clean+1, grid, prior]).T
    indices = np.clip(indices, d.start[index, None], d.start[index, None] + d.size[index, None] - 1)
    valid = allowed[indices]
    valid[len(regular):] = outside[indices[len(regular):]]
    return np.where(valid, indices, prior[:, None]), y, weights.astype(np.float32), pick


def predict(x, model):
    w, bias, output, offset = model
    return (np.tanh(x @ w + bias) @ output + offset).ravel()


def fit(d, x, train, seed, epochs=32):
    """Train one small tanh head. Use an EM-style attention step, then Adam."""
    rng = np.random.default_rng(seed)
    table, y, weights, pick = bags(d, train)
    init = [rng.normal(size=(x.shape[1], UNITS))*np.sqrt(2/x.shape[1]), np.zeros(UNITS),
            rng.normal(size=(UNITS, 1))/np.sqrt(UNITS), np.zeros(1)]
    model = [a.astype(np.float32) for a in init]
    first, second = ([np.zeros_like(w) for w in model] for _ in range(2))
    step = 0
    batches = min(24, len(y))
    for epoch in range(epochs):
        if epoch % 5 == 1:
            table[:, -1] = pick(predict(x, model))
        rate = .011*(.75 + .25*np.cos(np.pi*epoch/epochs))
        for batch in np.array_split(rng.permutation(len(y)), batches):
            indices = table[batch]
            local = x[indices]
            # Drop the same input channels for every candidate in a training bag.
            dropout = rng.random((len(batch), 1, x.shape[1])) > .12
            local *= dropout.astype(np.float32)/.88
            a = local.reshape(-1, x.shape[1])
            h = np.tanh(a @ model[0] + model[1])
            z = (h @ model[2] + model[3]).reshape(indices.shape)
            focus = d.hint[indices]*y[batch, None]*(4. if epoch < 8 else 1.)
            alpha = softmax((z + focus)*2, axis=1)
            prob = expit((z*alpha).sum(1))
            dz = ((weights[batch]*batches*(prob - y[batch]))[:, None]*alpha).reshape(-1, 1)
            dh = (dz @ model[2].T)*(1-h*h)
            grads = [a.T @ dh, dh.sum(0), h.T @ dz, dz.sum(0)]
            step += 1
            for k, g in enumerate(grads):
                if k in (0, 2):
                    g += .0002*model[k]
                first[k] = .9*first[k] + .1*g
                second[k] = .999*second[k] + .001*g*g
                model[k] -= rate*first[k]/(1-.9**step)/(np.sqrt(second[k]/(1-.999**step)) + 1.e-7)
    if any(not np.isfinite(w).all() for w in model):
        raise ValueError('Non-finite weights')
    return [np.rint(w*SCALE).astype(int) for w in model]


def ensemble(x, models):
    # Evaluate the actual exported coefficients, not the floating-point parents.
    return np.mean([predict(x, [w/SCALE for w in model]) for model in models], axis=0)


def evaluate(d, scores):
    eligible = d.age >= 4
    peak = d.best(np.where(eligible, scores, -1.e5))
    inside = d.best(np.where(eligible & d.active, scores, -1.e5))
    outside = d.best(np.where(d.outside_bell(), scores, -1.e5))
    result = {}
    for name, cohort in (('room', ~d.home), ('home32', d.home)):
        for view, condition in enumerate(('original', '10dB', '0dB')):
            mask = cohort & (d.view == view)
            report = metrics(d.label[mask] == 'doorbell', peak[mask])
            if name == 'home32':
                known = mask & (d.label == 'doorbell') & (outside > -1.e5)
                report['in_event_stronger'] = int(np.sum(inside[known] > outside[known]))
                report['with_background'] = int(known.sum())
            result[name + '/' + condition] = report
    return result


def out_of_fold(d, ordered, include_home=True):
    x = d.features(ordered)
    scores = np.full(len(d.pos), np.nan)
    for fold in range(4):
        train = d.fold != fold
        if not include_home:
            train &= ~d.home
        val = d.fold == fold
        if set(d.group[train]) & set(d.group[val]):
            raise ValueError('Author leakage')
        models = [fit(d, x, train, seed) for seed in SEEDS]
        scores[val[d.clip]] = ensemble(x[val[d.clip]], models)
        print('completed fold', fold, flush=True)
    if not np.isfinite(scores).all():
        raise ValueError('Incomplete cross validation')
    return scores


def resampled_ap(truth, scores, multiplicity):
    """AP for many resamples. Collapse tied scores before integrating precision."""
    order = np.argsort(-scores, kind='stable')
    last = np.r_[np.diff(scores[order]) != 0, True]
    count = multiplicity[:, order]
    tp = np.cumsum(count * truth[order], axis=1)[:, last]
    total = np.cumsum(count, axis=1)[:, last]
    precision = tp / np.maximum(1, total)
    return (np.diff(tp, axis=1, prepend=0)*precision).sum(1) / tp[:, -1]


def paired_changes(truth, scores, groups, repeats=2000):
    """Sample creator groups together for each method, including mixed labels."""
    if len(set(truth)) != 2:
        raise ValueError('Paired comparison needs both classes')
    rng = np.random.default_rng(704)
    unique, inverse = np.unique(groups, return_inverse=True)
    positive = np.bincount(inverse, weights=truth) > 0
    negative = np.bincount(inverse, weights=~truth) > 0
    count = np.zeros((repeats, len(unique)), dtype=np.int32)
    for stratum in (positive & ~negative, negative & ~positive, positive & negative):
        ids = np.flatnonzero(stratum)
        if len(ids) == 0:
            continue
        draw = rng.choice(ids, size=(repeats, len(ids)), replace=True)
        np.add.at(count, (np.arange(repeats)[:, None], draw), 1)
    per_file = count[:, inverse]
    ap = {name: resampled_ap(truth, value, per_file) for name, value in scores.items()}
    return {name: [round(float(q), 5) for q in np.quantile(ap['ordered'] - values, [.025, .975])]
            for name, values in ap.items() if name != 'ordered'}


def compare(d):
    """Development-only ablation. Distinct recordings, never pooled mixtures."""
    reports, peaks = {}, {}
    for mode in ('room-only', 'pooled', 'ordered'):
        frame = out_of_fold(d, mode != 'pooled', mode != 'room-only')
        reports[mode] = evaluate(d, frame)
        peaks[mode] = d.best(np.where(d.age >= 4, frame, -1.e5))
    bands = {}
    for view, condition in enumerate(('original', '10dB', '0dB')):
        mask = d.home & (d.view == view)
        if len(set(d.group[mask])) != 122 or mask.sum() != 126:
            raise ValueError('Unexpected creator grouping')
        scores = {name: value[mask] for name, value in peaks.items()}
        bands[condition] = paired_changes(d.label[mask] == 'doorbell', scores, d.group[mask])
    return dict(recordings=len(set(d.key)), groups=len(set(d.group)), views=len(d.size),
                frames=len(d.y), folds=4, metrics=reports, bootstrap_repeats=2000,
                home32_groups=122, bootstrap_unit='creator_group',
                home32_ordered_minus_baseline_ap_95=bands)


def export(models):
    parts = ['package org.shengjing.core;', '',
             '/** Generated by evaluation/train_temporal.py. No audio or source features. */',
             'final class TemporalWeights {', '    private TemporalWeights() {}',
             f'    static final int UNITS = {UNITS}, SCALE = {SCALE};']
    for i, model in enumerate(models):
        for name, w in zip(('INPUT', 'BIAS', 'OUTPUT', 'OFFSET'), model, strict=True):
            values = w.ravel()
            parts.append('    static final int[] ' + name + str(i) + ' = {')
            for j in range(0, len(values), 12):
                parts.append('        ' + ', '.join(map(str, values[j:j+12])) + ',')
            parts.append('    };')
    return '\n'.join(parts + ['}', ''])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('room_cache', 'home_cache', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--mode', choices=('pooled', 'ordered', 'room-only', 'compare', 'export'), required=True)
    args = parser.parse_args()
    data = Clips(views(sources(), args.room_cache, args.home_cache))
    if args.mode == 'export':
        features = data.features()
        heads = [fit(data, features, data.fold >= 0, seed) for seed in SEEDS]
        args.output.write_text(export(heads), encoding='utf8', newline='\n')
    else:
        report = (compare(data) if args.mode == 'compare' else
                  evaluate(data, out_of_fold(data, args.mode != 'pooled', args.mode != 'room-only')))
        args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf8')
