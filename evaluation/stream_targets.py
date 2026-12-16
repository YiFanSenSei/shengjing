"""Construct fold-preserving, quarter-second targets from frozen teacher predictions."""

import argparse
import hashlib
from pathlib import Path

import numpy as np
from scipy.ndimage import maximum_filter1d

from scipy.special import expit
import room_audio
import teacher15
import teacher15_features as probe
import stream_features
import train_residence

# AudioSet Strong order. Keep a compact, explicit group of contrasting events.
CLASSES = [
    135,
    127,
    126,
    81,
    27,
    240,
    6,
    7,
    26,
    53,
    379,
    378,
    300,
    30,
    228,
    242,
    253,
    353,
    32,
    34,
    433,
    59,
    330,
    63,
    407,
    299,
    10,
    68,
    9,
    71,
    51,
    434,
]
TEACHERS = ('frame_mn06', 'frame_mn10', 'BEATs', 'ATST-F')


def timing(row, v, n):
    _, speed, _, decay = room_audio.VIEWS[v]
    seed = hashlib.sha256(f"{room_audio.VERSION}/{row['id']}/{v}".encode()).digest()
    rng = np.random.default_rng(int.from_bytes(seed[:8], 'big'))
    if decay:
        room_audio.reflections(np.zeros(1), rng, decay)
    lead = int(rng.integers(0, 4000)) / 16 if v else 0
    return (np.arange(n) * 250 - lead) * 100 / speed


def ensemble(root, row, models):
    preds = []
    n = None
    for name in models:
        with np.load(root / name / (row['id'] + '.npz'), allow_pickle=False) as z:
            y = z['p']
            duration = int(z['n_samples'])
            if (
                str(z['audio_sha256']) != row['sha256']
                or str(z['weights_sha256']) != teacher15.WEIGHTS[name]
                or y.shape != ((duration + 3999) // 4000, 447)
                or not np.isfinite(y).all()
                or y.min() < 0
                or y.max() > 1
                or (n is not None and n != duration)
                or z['classes'][135] != 'Doorbell'
                or z['classes'][127] != 'Ding-dong'
            ):
                raise ValueError('Invalid teacher input')
            n = duration
            preds.append(y[:, CLASSES])
    # Soften isolated disagreements and retain teacher uncertainty.
    return np.mean(preds, axis=0), np.std(preds, axis=0)


def dataset(cache, bands, teachers, models):
    for row in train_residence.sources():
        key = row['id']
        label = row.get('audited_label', row['label'])
        home = row['author_group'].startswith('home/')
        scores, dev = ensemble(teachers, row, models) if models else (None, None)
        if scores is not None:
            smooth = maximum_filter1d(scores, 3, axis=0, mode='constant')
        with np.load(cache / (key + '.npz'), allow_pickle=False) as z, np.load(
            bands / (key + '.npz'), allow_pickle=False
        ) as m:
            if (
                row['sha256'] != str(z['sha'])
                or row['sha256'] != str(m['sha'])
                or not np.array_equal(m['sizes'], z['size'])
            ):
                raise ValueError('Cache mismatch')
            raw, cues, active, mel = z['e'], z['y'], z['active'], m['bands']
            for v, first, n in zip(z['view'], np.cumsum(z['size']) - z['size'], z['size'], strict=True):
                times = timing(row, int(v), n)
                cut = slice(first, first + n)
                emb = raw[cut].astype('f')
                emb *= 10 / np.maximum(1, np.linalg.norm(emb, axis=1, keepdims=True))
                x = np.column_stack((emb, 2 * np.sqrt(cues[cut])))
                truth = np.array([label == t for t in ('doorbell', 'alarm', 'knock')], 'f')
                info = np.zeros((n, 7 + 2 * len(CLASSES)), 'f')
                info[:, 0] = active[cut]
                info[:, 1] = 1.0
                info[:, 2:5] = truth
                info[:, 5] = home
                info[:, 6] = (1.6 if home else 1.0) * (1.8 if v == 0 else 1.0)
                if scores is not None:
                    ix = np.floor((times - 225) / 250).astype(int)
                    valid = (ix >= 0) & (ix < len(scores))
                    info[valid, 7 : 7 + len(CLASSES)] = smooth[ix[valid]]
                    info[valid, 7 + len(CLASSES) :] = dev[ix[valid]]
                yield key, int(row['fold']), int(v), x, mel[cut], info


def save_cache(cache, bands, teacher, models, out):
    out.mkdir(exist_ok=True, parents=True)
    rows = list(dataset(cache, bands, teacher, models))
    keys, folds, views, x, m, info = zip(*rows)
    np.savez(out / 'index.npz', keys=keys, folds=folds, views=views, sizes=list(map(len, x)), models=models)
    for name, blocks in [('x', x), ('m', m), ('info', info)]:
        np.save(out / (name + '.npy'), np.vstack(blocks).astype('e'))
    print(len(rows), sum(map(len, x)), models, flush=True)


def project(src):
    """Create the probe for each fit side, never use its held-out labels."""
    rows = train_residence.sources()
    scores, vectors = [], []
    for name in TEACHERS:
        p, x = probe.load(rows, name)
        scores.append(p)
        vectors.append(x)
    clue = [np.mean(a, axis=0).max(1) for a in zip(*scores, strict=True)]
    features = [np.column_stack(vec) / 2 for vec in zip(*vectors, strict=True)]
    del vectors
    with np.load(src / 'index.npz', allow_pickle=False) as z:
        keys, sizes, views = z['keys'], z['sizes'], z['views']
    spans = []
    for r, h, feat in zip(rows, clue, features, strict=True):
        y = r.get('audited_label', r['label']) == 'doorbell'
        strong = r['author_group'].startswith('home/')
        for ix, label in probe.examples(h, r, y, strong):
            spans.append((r['fold'], feat[ix], np.full(len(ix), label), np.full(len(ix), 1 / len(ix))))
    mapping = {r['id']: i for i, r in enumerate(rows)}
    all_ix = []
    for k, v, n in zip(keys, views, sizes, strict=True):
        i = mapping[k]
        t = timing(rows[i], int(v), n)
        j = np.floor((t - 250) / 250).astype(int)
        all_ix.append((i, j, (j >= 0) & (j < len(clue[i]))))
    for fold in [0, 1, 2, 3, -1]:
        x, y, w = zip(*(entry[1:] for entry in spans if entry[0] != fold))
        theta = probe.logistic(np.vstack(x), np.concatenate(y), np.concatenate(w))
        decoded = [maximum_filter1d(expit((f @ theta[:-1] + theta[-1]) / 1.3), size=3) for f in features]
        target = np.zeros((sum(sizes), 2), 'f')
        start = 0
        for i, j, valid in all_ix:
            if rows[i]['fold'] != fold:
                target[start : start + len(j)][valid, 0] = decoded[i][j[valid]]
                target[start : start + len(j)][valid, 1] = 1.0
            start += len(j)
        np.save(src / f'guide{fold}.npy', target)
        print(fold, len(target), flush=True)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ('downloads', 'layout', 'bands', 'output'):
        cli.add_argument(key, type=Path)
    cli.add_argument('--workers', type=int, default=3)
    args = cli.parse_args()
    stream_features.build(args.downloads, args.bands, args.workers)
    save_cache(args.layout, args.bands, teacher15.CACHE, TEACHERS, args.output)
    project(args.output)
