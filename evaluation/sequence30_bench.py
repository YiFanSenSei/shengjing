"""Single-clip matching costs on CPU, using precomputed YAMNet embeddings."""
import argparse
import os
from pathlib import Path
from time import perf_counter_ns

for env in ('OPENBLAS_NUM_THREADS', 'OMP_NUM_THREADS', 'MKL_NUM_THREADS', 'BLIS_NUM_THREADS'):
    os.environ[env] = '1'

import numpy as np

from sequence30 import Bank, METHODS, N, PRIMARY, blend, fit, frames, load, pairwise, pooled, similarity, warp, write


def predict(bank, fitted, method, x):
    z = frames(x)
    branch, weight, _ = METHODS[method]
    offset, limit = fitted[method]
    raw = bank.scores(z, {branch})
    scores = blend(raw, branch, weight)[0]-offset
    best = scores.argmax()
    return int(best) if scores[best] >= limit else -1


def pruned(bank, fitted, x):
    """Prune only classes unable to reach the fixed threshold even at perfect DTW."""
    z = frames(x)
    offset, limit = fitted[PRIMARY]
    fixed = .75*similarity(pooled(z), bank.pool)[0]
    # DTW <= 1. The slack protects float32 sums close to the bound.
    keep, = np.nonzero(fixed+.25-offset >= limit-1e-5)
    if not len(keep):
        return -1, 0
    selected = bank.z.reshape(N, bank.shots, 13, 1024)[keep].reshape(-1, 13, 1024)
    temporal = warp(pairwise(z, selected)).reshape(-1, bank.shots).mean(axis=1)
    score = fixed[keep]+.25*temporal-offset[keep]
    best = score.argmax()
    return (int(keep[best]) if score[best] >= limit else -1), len(keep)


def benchmark(cache):
    x = load(cache)
    bank = Bank(frames(x[:N, :3]))
    methods = ('beta8', 'calibrated_pool', 'set_blend', 'lag_blend', 'change_blend', PRIMARY)
    fitted = fit(bank.scores(bank.z, {METHODS[m][0] for m in methods}), {m: METHODS[m] for m in methods})
    queries = np.concatenate([x[:N, 3:].reshape(-1, 13, 1024), x[N:].reshape(-1, 13, 1024)])
    rng = np.random.default_rng(70432)
    trials = methods+('pruned',)
    for clip in queries[:12]:
        for name in methods:
            predict(bank, fitted, name, clip[None])
        pruned(bank, fitted, clip[None])
    times = {name: [] for name in trials}
    kept = []
    counts = {name: [0, 0, 0] for name in trials}
    for i in rng.permutation(len(queries)):
        predictions = {}
        clip = queries[i:i+1]
        for name in rng.permutation(trials):
            start = perf_counter_ns()
            if name == 'pruned':
                result, count = pruned(bank, fitted, clip)
            else:
                result = predict(bank, fitted, name, clip)
            elapsed = perf_counter_ns()-start
            predictions[name] = result
            times[name].append(elapsed/1e6)
            if result != -1:
                counts[name][2 if i >= 888 else int(result != i//37)] += 1
        kept.append(count)
        if predictions[PRIMARY] != predictions['pruned']:
            raise ValueError('Pruning changed an accepted label or rejection')
    per_method = {}
    for name, t in times.items():
        median, p95 = np.quantile(t, [.50, .95])
        per_method[name] = dict(median_ms=round(float(median), 5), p95_ms=round(float(p95), 5),
                                accepted_correct=counts[name][0], wrong=counts[name][1],
                                unknown_accepted=counts[name][2])
        print(name, per_method[name], flush=True)
    return dict(platform='desktop CPU', requested_blas_threads=1, numpy_version=np.__version__,
                clips=len(queries), warmup_clips=12, types=N, enrollments_per_type=bank.shots,
                mean_kept=round(float(np.mean(kept)), 4), skipped_entirely=kept.count(0),
                full_pruned_decision_mismatches=0, methods=per_method)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    write(args.report, benchmark(args.cache))
