"""Additional fixed robustness probes. Calibrate only with registrations retained in each gallery."""
import argparse
from pathlib import Path

import numpy as np

from sequence30 import Bank, METHODS, N, PATTERNS, PRIMARY, blend, fit, frames, load, write

SELECT = {k: METHODS[k] for k in ('beta8', 'calibrated_pool', 'set_blend', PRIMARY,
                                  'change_blend', 'lag_blend')}


def measure(scores, settings, methods):
    out = {}
    for name, (branch, mix, _) in methods.items():
        offset, cutoff = settings[name]
        v = blend(scores, branch, mix)-offset
        out[name] = np.where(v.max(axis=1) >= cutoff, v.argmax(axis=1), -1)
    return out


def summarize(prediction, truth):
    first = prediction['calibrated_pool'] == truth
    result = {}
    for name, pred in prediction.items():
        good = pred == truth
        changes = (good.astype(int)-first.astype(int)).reshape(N, -1).mean(axis=1)
        rng = np.random.default_rng(70431)
        interval = np.quantile(rng.choice(changes, size=(10000, N)).mean(axis=1), [.025, .975])
        result[name] = dict(correct=int(good.sum()), wrong=int(((pred >= 0) & ~good).sum()),
                            missed=int((pred < 0).sum()), gained_vs_calibrated=int((good & ~first).sum()),
                            lost_vs_calibrated=int((~good & first).sum()),
                            delta_vs_calibrated_95=interval.round(5).tolist())
    return result


def controls(cache):
    x = load(cache)
    support = frames(x[:N, :3])
    bank = Bank(support)
    kinds = {a[0] for a in SELECT.values()}
    registered = bank.scores(bank.z, kinds)
    all_settings = fit(registered, SELECT)

    # Drop the three registrations of the omitted pattern as BOTH probes and
    # references. No score depends on unrelated templates before this stage.
    omitted = []
    for f in range(N):
        keep = np.arange(N) != f
        subset = {k: v[np.repeat(keep, 3)][:, keep] for k, v in registered.items()}
        omitted.append(fit(subset, SELECT))
    queries = frames(x[:N, 3:].reshape(-1, 13, 1024))
    false_by_class = {k: [] for k in SELECT}
    all_predictions = {probe: {k: [] for k in SELECT} for probe in ('original', 'shift', 'repeat')}
    for i, z in enumerate(queries.reshape(N, 37, 13, 1024)):
        raw = bank.scores(z, kinds)
        without_class = {k: v[:, np.arange(N) != i] for k, v in raw.items()}
        for name, pred in measure(without_class, omitted[i], SELECT).items():
            false_by_class[name].append(int((pred >= 0).sum()))
        # Timing perturbations are entirely deterministic, using no other clips.
        first = np.arange(37)[:, None]
        shifted = z[first, (np.arange(13)[None, :]+np.where(first % 2 == 0, -2, 2)).clip(0, 12)]
        repeated = z[:, np.rint(np.arange(13)*.8).astype(int)]
        for scenario, values in [('original', raw), ('shift', bank.scores(shifted, kinds)),
                                 ('repeat', bank.scores(repeated, kinds))]:
            for name, pred in measure(values, all_settings, SELECT).items():
                all_predictions[scenario][name].append(pred)
    truth = np.repeat(np.arange(N), 37)
    stats = {k: summarize({m: np.concatenate(v) for m, v in vals.items()}, truth)
             for k, vals in all_predictions.items()}
    result = {k: dict(total=sum(v), by_class=dict(zip(PATTERNS, v))) for k, v in false_by_class.items()}
    for name in SELECT:
        print(name, [stats[k][name]['correct'] for k in stats], sum(false_by_class[name]))
    return dict(clips=len(truth), timing=stats, unregistered_false_accepts=result)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    write(args.report, controls(args.cache))
