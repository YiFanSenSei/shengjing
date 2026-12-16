"""Fit RC12 residential bell centres and the multiple-instance linear head.

Run with OPENBLAS_NUM_THREADS=1. Both Home32 manifests are development
data here. Historical evaluation commands retain their old split semantics.
No Home33 audio, personal profiles or recordings are loaded.
"""
import argparse
import hashlib
import itertools
import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

import ring_replay
import room_audio
import temporal_replay
import train_spectrum
import train_temporal
from train_room import hardest

HERE = Path(__file__).parent


def sources():
    """Keep the RC11 fold of every existing development source.

    The 114 *formerly* held-out clips enter training only here. Creator links
    are stored as representative recording IDs, never as private identifiers.
    """
    prior = train_temporal.sources()
    old = [r for r in prior if r.get('role') != 'development']
    first = [r for r in prior if r.get('role') == 'development']
    second = temporal_replay.home32_sources()
    groups = json.loads((HERE / 'residence-groups.json').read_text(encoding='utf8'))
    known = {r['id']: r['group'] for r in first + second}
    if (set(groups) != set(known) or len(set(groups.values())) != 226
            or any(groups.get(v) != v for v in groups.values())):
        raise ValueError('Home32 creator partition changed')
    records = list(old)
    for r in first + second:
        group = known[groups[r['id']]]
        fold = int(hashlib.sha256(('temporal-v1/' + group).encode()).hexdigest()[:8], 16) % 4
        if r in first and fold != r['fold']:
            raise ValueError('Original author fold changed')
        records.append(dict(r, fold=fold, author_group='home/' + group))
    owners = {}
    if (len(records) != 708 or len(old) != 468 or len({r['id'] for r in records}) != 708
            or len({r['sha256'] for r in records}) != 708
            or any(owners.setdefault(r['author_group'], r['fold']) != r['fold'] for r in records)):
        raise ValueError('Incomplete or overlapping training cohort')
    return records


def views(records, downloads, model, room_cache):
    """Recompute spectra and home embeddings from the pinned, local inputs."""
    infer = ring_replay.frame_extractor(model)
    rooms = [room_audio.read_background(downloads, name) for name in room_audio.DEMAND]
    for row in records:
        key = row['id']
        signal = room_audio.load_ogg(room_audio.source_file(downloads, row, False))[0]
        home = row['author_group'].startswith('home/')
        label = row['subgroup'] if home else row['audited_label']
        label = {'door': 'doorbell', 'wake': 'alarm'}.get(label, label)
        if not home:
            with np.load(room_audio.cache_file(room_cache, row), allow_pickle=False) as prior:
                splits = np.cumsum(prior['sizes'])[:-1]
                vectors = np.split(prior['e'], splits)
                cues = np.split(prior['y'], splits)
        audio = room_audio.views(signal, key, row['label'], rooms)
        for j, x in enumerate(itertools.islice(audio, 3 if home else 11)):
            if j not in (0, 1, 2, 5, 8, 10):
                continue
            fft = train_spectrum.features(train_spectrum.spectrum(x)).astype(np.float32)
            if home:
                _, e, y = zip(*infer(x))
                e, y = np.asarray(e, dtype=np.uint8), np.asarray(y, dtype=np.float32)
                lead = len(x) - len(signal) - 16000
                times = 1000 + np.arange(len(e))*250 - lead/16
                valid = np.zeros(len(e), dtype=bool)
                for start, end in row['intervals_ms']:
                    valid |= (times >= start+100) & (times <= end+750)
            else:
                e, y = vectors[j], cues[j]
                valid = np.ones(len(e), dtype=bool)
            if (e.shape != (len(fft), 1024) or y.shape != (len(fft), 32)
                    or (not valid[2:].any() and label != 'clatter')
                    or not np.isfinite(y).all() or y.min() < 0 or y.max() > 1):
                raise ValueError('Invalid feature stream ' + key)
            yield key, label, j, row['fold'], e, y, valid, fft


class Bags:
    """All lags reset before each augmented clip. No future frame is used."""
    def __init__(self, stream):
        keys, labels, views_, folds, vectors, cues, masks, fft = zip(*stream)
        self.fold, self.view = np.asarray(folds), np.asarray(views_)
        self.home = np.char.startswith(np.asarray(keys), 'realdesed-')
        self.label = np.asarray(labels)
        self.target = self.label == 'doorbell'
        sizes = np.asarray(list(map(len, masks)))
        self.start = np.cumsum(sizes) - sizes
        self.clip = np.repeat(np.arange(len(sizes)), sizes)
        self.pos = np.arange(len(self.clip))
        self.age = self.pos - self.start[self.clip]
        self.active = np.hstack(masks) & (self.age >= 2)
        # The 32 clatter controls have no annotated interval. The frozen fit
        # used only the initial padded background for these, never a claim of
        # supervision on the impact itself. Replay still scores the full clip.
        empty = ~np.maximum.reduceat(self.active, self.start)
        if np.any(empty & (self.label != 'clatter')):
            raise ValueError('Missing supervised span')
        self.active[self.start[empty]] = True
        # A target clip can also supply a hard negative far from the event.
        self.outside = (self.home[self.clip] & self.target[self.clip]
                        & ~self.pool(self.active, 5, peak=True) & (self.age >= 4))
        self.y, self.fft = np.vstack(cues), np.vstack(fft)
        self.z = np.empty((len(self.pos), 1024), dtype=np.float32)
        for start, size, vector in zip(self.start, sizes, vectors, strict=True):
            x = vector.astype(np.float32)
            x /= np.maximum(1, np.linalg.norm(x, axis=1, keepdims=True))
            z = x.copy()
            z[1:] += x[:-1]
            z[2:] += x[:-2]
            self.z[start:start+size] = z/3
        y = self.y
        hint = (np.sqrt(y[:, :2].max(1)) + .35*np.sqrt(y[:, 2:7].max(1))
                + .24*np.sqrt(y[:, [13, 20]].max(1)))
        competing = np.sqrt(y[:, [7, 8, 9, 11, 12, 14, 22]].max(1))
        self.ring = self.pool(np.maximum(hint, .6*competing), 3)

    def pool(self, x, n, peak=False):
        value = x.copy()
        for i in range(1, n):
            previous = x[self.pos - np.minimum(i, self.age)]
            if peak:
                np.maximum(value, previous, out=value)
            else:
                previous[self.age < i] = 0
                value += previous
        return value if peak else value/n


def unit(x):
    return x / np.maximum(1e-5, np.linalg.norm(x, axis=1, keepdims=True))


def centroids(x, rng, n=24):
    x = unit(x)
    centres = x[rng.choice(len(x), n, replace=False)]
    for _ in range(7):
        assignment = (x @ centres.T).argmax(1)
        sums = np.zeros_like(centres)
        np.add.at(sums, assignment, x)
        centres = unit(sums)
    return np.asarray([centres[i] for i in range(n) if np.sum(assignment == i) >= 4])


def encode(x):
    scale = np.max(np.abs(x), axis=1, keepdims=True) / 127
    return np.rint(x / scale).astype(np.int8), scale.astype(np.float32)


def optimize(x, y, weight, initial):
    weight = weight / np.where(y, 2*weight[y].sum(), 2*weight[~y].sum())
    reg = 8e-5

    def objective(theta):
        logit = x @ theta[:-1].astype(np.float32) + theta[-1]
        error = weight * (expit(logit) - y)
        loss = weight @ (np.logaddexp(0, logit) - logit*y) + .5*reg*(theta[:-1] @ theta[:-1])
        return loss, np.r_[x.T @ error.astype(np.float32) + reg*theta[:-1], error.sum()]

    result = minimize(objective, np.zeros(x.shape[1]+1) if initial is None else initial,
                      method='L-BFGS-B', jac=True, options=dict(maxiter=100, maxls=45, gtol=5e-6))
    if not result.success and result.nit < 100:
        raise ValueError(result.message)
    return result.x


def fit(data, fold=-1):
    if fold not in (-1, 0, 1, 2, 3):
        raise ValueError('Invalid fold')
    train = data.fold != fold
    idx = np.flatnonzero(train)
    outside = np.flatnonzero(train & np.maximum.reduceat(data.outside, data.start))
    y = np.r_[data.target[idx], np.zeros(len(outside), dtype=bool)]
    chosen = np.r_[idx, outside]
    weights = (np.where(data.home, 2., 1.) * np.where(data.view == 0, 1.5, 1.)
               * np.where(data.label == 'alarm', 2., 1.))[chosen]
    weights[len(idx):] *= .55
    weights *= np.where(np.isin(data.label[chosen], ('alarm', 'call')), 2., 1.)

    def pick(scores):
        return np.r_[hardest(np.where(data.active, scores, -1e5), data.start)[idx],
                     hardest(np.where(data.outside, scores, -1e5), data.start)[outside]]

    anchor = pick(data.ring)
    rng = np.random.default_rng(704)
    prototypes = np.vstack([centroids(data.z[anchor[y]], rng), centroids(data.z[anchor[~y]], rng)])
    values, scale = encode(prototypes)
    proto = values * scale
    kernel = 4*np.clip(unit(data.z) @ proto.T - .40, 0, 1)**2
    cues = np.sqrt(data.y)
    x = np.hstack([data.z, kernel, .22*data.pool(data.fft, 3),
                   .25*data.pool(cues, 3), .15*data.pool(cues, 5, peak=True)])
    theta, previous = None, anchor
    for _ in range(4):
        if theta is None:
            current = anchor
        else:
            scores = x @ theta[:-1].astype(np.float32)
            current = pick(scores + np.where(data.target[data.clip], .85, .5)*data.ring)
        rows = np.r_[current, previous, anchor]
        theta = optimize(x[rows], np.tile(y, 3), np.r_[weights, weights*.5, weights*.4], theta)
        previous = current
    return np.rint(theta*10000)/10000, proto


def export(theta, proto):
    """Split each centre into a method so javac never sees a giant initializer."""
    values, scale = encode(proto)

    def seq(x):
        return ','.join(str(v) for v in x)

    def lines(x):
        return ',\n'.join('            '+seq(x[i:i+32]) for i in range(0, len(x), 32))

    out = ['package org.shengjing.core;\n',
           '// Generated by evaluation/train_residence.py. Cosine centres use per-row int8 quantization.',
           'final class ResidenceWeights {', '    private ResidenceWeights() {}',
           '    static final int[] HEAD = {', lines(np.rint(theta*10000).astype(int)), '    };',
           '    static final float[] SCALE = {' + seq(str(v)+'f' for v in scale[:, 0]) + '};',
           '    static final byte[][] CENTRES = {' + seq(f"row{i}()" for i in range(len(scale))) + '};']
    for i, row in enumerate(values):
        out.extend([f'    private static byte[] row{i}() {{', '        return new byte[] {',
                    lines(row), '        };', '    }'])
    return '\n'.join([*out, '}', ''])


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'room_cache', 'output'):
        cli.add_argument(arg, type=Path)
    cli.add_argument('--fold', type=int, default=-1, choices=(-1, 0, 1, 2, 3))
    args = cli.parse_args()
    bags = Bags(views(sources(), args.downloads, args.model, args.room_cache))
    if len(bags.start) != 3276 or len(bags.pos) != 186017:
        raise ValueError('Development frame count changed')
    code = export(*fit(bags, args.fold))
    args.output.write_text(code, encoding='utf8', newline='\n')
    print('sha256 LF', hashlib.sha256(code.encode()).hexdigest())
