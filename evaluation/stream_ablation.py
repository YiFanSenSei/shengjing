"""Compare the students before app policy, on fixed Home32 development folds.

Use the exact same seed, epochs, training views and quantization for each arm.
Clip ranking is not a count of reminders or a field measurement.
"""

import argparse
import json
from pathlib import Path

import numpy as np
import torch

from export_duplex import quantize
from train_stream import Student
import train_residence


def restore(model):
    student = Student("hybrid")
    with np.load(model, allow_pickle=False) as z:
        weights = {
            k: torch.from_numpy(scale * codes.astype(np.float32))
            for k in z.files
            for scale, codes in [quantize(z[k])]
        }
    student.load_state_dict(weights)
    return student.eval()


def ranking(values):
    ordered = sorted(values, key=lambda r: (-r[0], r[1]))
    y = np.array([r[2] for r in ordered], dtype=int)
    if (len(y), int(y.sum()), len({r[1] for r in ordered})) != (240, 100, 240):
        raise ValueError("Incomplete Home32 cohort")
    ap = (y.cumsum() / np.arange(1, len(y) + 1))[y != 0].mean()
    return dict(average_precision=round(float(ap), 6), top_100=int(y[:100].sum()))


@torch.inference_mode()
def evaluate(features, folder, epochs):
    with np.load(features / 'index.npz', allow_pickle=False) as z:
        keys, groups, views, sizes = (z[n] for n in ('keys', 'folds', 'views', 'sizes'))
    refs = {r['id']: r for r in train_residence.sources() if r['author_group'].startswith('home/')}
    arrays = [np.load(features / (k + '.npy'), mmap_mode='r', allow_pickle=False) for k in ('x', 'm')]
    start = sizes.cumsum() - sizes
    conditions = ('clean', '10dB', '0dB')
    results = {v: [] for v in conditions}
    for f in range(4):
        model = restore(folder / f'fold{f}_{epochs}.npz')
        for i in np.flatnonzero((groups == f) & (views < 3)):
            k = keys[i]
            if k not in refs:
                continue
            if refs[k]['fold'] != f:
                raise ValueError("Wrong creator fold")
            s = slice(start[i], start[i] + sizes[i])
            x, m = (torch.from_numpy(a[s].astype('f')).unsqueeze(0) for a in arrays)
            z = model(x, m, torch.ones((1, sizes[i])))[0][0].numpy()
            score = z[:, 0] + 0.3 * z[:, 3] - 0.15 * np.clip(z[:, 1], -3, 4)
            best = np.minimum(score[1:], score[:-1] + 1).max()
            results[conditions[views[i]]].append((best, k, refs[k]['label'] == 'doorbell'))
    return {v: ranking(rows) for v, rows in results.items()}


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ('features', 'supervised', 'ensemble', 'adapted'):
        cli.add_argument(key, type=Path)
    cli.add_argument('--epochs', type=int, default=22)
    args = cli.parse_args()
    torch.set_num_threads(1)
    print(
        json.dumps(
            {
                k: evaluate(args.features, getattr(args, k), args.epochs)
                for k in ('supervised', 'ensemble', 'adapted')
            },
            indent=2,
        )
    )
