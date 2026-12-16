"""Fit a conservative verifier for the two-peak shortcut, never a new trigger.

Only audited room training recordings and the 55 home32 development controls
are eligible. Use a single BLAS thread for reproducible weight generation.
"""
import argparse
from pathlib import Path
import re

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

import ring_replay
import room_audio
import temporal_folds
import train_temporal
from train_room import hardest

CORE = ring_replay.ROOT / 'agent/engine/src/main/java/org/shengjing/core'


def examples(downloads, model, room_cache, home_cache):
    """Keep each recording with its creator fold, including every noisy view."""
    eligible = {r['id']: r for r in train_temporal.sources()}
    for row in room_audio.records():
        if row['id'] not in eligible:
            continue
        record = eligible[row['id']]
        if row['sha256'] != record['sha256'] or record['split'] != 'train':
            raise ValueError('Room training record mismatch')
        with np.load(room_audio.cache_file(room_cache, row), allow_pickle=False) as archive:
            split = np.split(archive['e'], np.cumsum(archive['sizes'])[:-1])
        if len(split) < 5:
            raise ValueError('Missing room views')
        for data in split[:5]:
            yield record, data
    controls = [row for row in eligible.values()
                if row.get('role') == 'development' and row['label'] == 'control']
    if len(controls) != 55:
        raise ValueError('Expected all 55 home development controls')
    offsets = temporal_folds.timings(controls, home_cache)
    rooms = [room_audio.read_background(downloads, k) for k in room_audio.DEMAND]
    extract = ring_replay.frame_extractor(model)
    for _, key, _, _, audio in temporal_folds.clips(controls, downloads, rooms, offsets):
        yield eligible[key], np.stack([frame[1] for frame in extract(audio)]).astype(np.uint8)


def prior(embeddings):
    """The existing knock head localizes a likely impact inside each training bag."""
    source = (CORE / 'AcousticWeights.java').read_text(encoding='utf8')
    text = source.split(' KNOCK =')[1].split('{', 1)[1].split('}', 1)[0]
    weights = np.array([int(n) for n in re.findall(r'-?[0-9]+', text)]) / 1000
    bias = int(source.split(' KNOCK_BIAS =')[1].split(';')[0]) / 1000
    return expit((embeddings @ weights) /
                 np.maximum(1e-8, np.linalg.norm(embeddings, axis=1)) + bias)


def optimize(x, target, weights):
    weights = weights / np.where(target, 2*weights[target].sum(), 2*weights[~target].sum())
    regularization = 1e-4

    def objective(theta):
        z = x @ theta[:-1] + theta[-1]
        error = (expit(z)-target)*weights
        penalty = .5 * regularization * np.dot(theta[:-1], theta[:-1])
        return (np.dot(weights, np.logaddexp(0, z)-z*target) + penalty,
                np.r_[x.T @ error + regularization*theta[:-1], error.sum()])

    solution = minimize(objective, np.zeros(x.shape[1]+1), method='L-BFGS-B', jac=True,
                        options={'maxiter': 200, 'gtol': 1e-6})
    if not solution.success:
        raise ValueError(solution.message)
    return solution.x


def fit(clips, fold=-1):
    if fold not in (-1, 0, 1, 2, 3):
        raise ValueError('Invalid held-out fold')
    owners = {}
    for row, values in clips:
        if (row['split'] != 'train' or row.get('role', 'development') != 'development'
                or (row.get('role') and row['label'] != 'control')
                or owners.setdefault(row['author_group'], row['fold']) != row['fold']
                or values.dtype != np.uint8 or not len(values) or values.shape[1:] != (1024,)):
            raise ValueError('Disallowed source or broken group')
    if len(clips) != 2505 or len({r['id'] for r, _ in clips}) != 523:
        raise ValueError('Expected 468 audited room sources and 55 development controls')
    original = np.vstack([v for _, v in clips]).astype(np.float32)
    starts = np.r_[0, np.cumsum([len(v) for _, v in clips])[:-1]]
    positive = np.array([r['label'] == 'knock' for r, _ in clips])
    weights = np.array([2. if r.get('role') == 'development' else 1. for r, _ in clips])
    train = np.array([r['fold'] != fold for r, _ in clips])
    priority = prior(original)
    anchors = hardest(priority, starts)
    x = np.sqrt(original)
    x /= np.maximum(1, np.linalg.norm(x, axis=1, keepdims=True))
    selected = []
    theta = None
    for _ in range(4):
        if theta is None:
            chosen = anchors
        else:
            rank = x @ theta[:-1].astype(np.float32) + 2*priority
            chosen = np.where(positive, anchors, hardest(rank, starts))
        selected.append(chosen[train])
        theta = optimize(x[np.hstack(selected)].astype(float),
                         np.tile(positive[train], len(selected)), np.tile(weights[train], len(selected)))
    return np.rint(theta*10000).astype(int)


def export(weights):
    lines = ['package org.shengjing.core;', '',
             '/** Generated by evaluation/train_impact_guard.py. No audio or source features. */',
             'final class ImpactGuardWeights {', '    private ImpactGuardWeights() {}',
             f'    static final int BIAS = {weights[-1]};', '    static final int[] VALUES = {']
    values = weights[:-1]
    if len(values) != 1024:
        raise ValueError('Invalid projection width')
    for i in range(0, len(values), 12):
        lines.append('        ' + ', '.join(map(str, values[i:i+12])) + ',')
    return '\n'.join(lines + ['    };', '}', ''])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'room_cache', 'home_cache', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--fold', default=-1, type=int, choices=(-1, 0, 1, 2, 3))
    args = parser.parse_args()
    data = list(examples(args.downloads, args.model, args.room_cache, args.home_cache))
    args.output.write_text(export(fit(data, args.fold)), encoding='utf8', newline='\n')
