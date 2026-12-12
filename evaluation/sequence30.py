"""Fixed three-shot sequence matching on FSL domestic. Offline, one decision per 4 s."""
import argparse
import json
from pathlib import Path

import numpy as np

from fewshot29 import ARCHIVE_MD5, MODEL_SHA, PATTERNS, UNWANTED, similarity, unit
from room_validation import metrics

N = len(PATTERNS)
PRIMARY = 'dtw_blend'
# (additional evidence, temporal weight, support-only impostor correction)
METHODS = {
    'beta8': ('pool', 0., 0.),
    'calibrated_pool': ('pool', 0., .5),
    'dtw_only': ('dtw', 1., 0.),
    'uncalibrated_blend': ('dtw', .25, 0.),
    'direct_blend': ('direct', .25, .5),
    'set_blend': ('set', .25, .5),
    'change_blend': ('change', .25, .5),
    'lag_blend': ('lag', .25, .5),
    PRIMARY: ('dtw', .25, .5),
}
SEEDS = tuple(range(70430, 70440))


def write(path, data):
    path.write_text(json.dumps(data, sort_keys=True, indent=2, allow_nan=False)+'\n', encoding='utf8')


def load(cache):
    with np.load(cache, allow_pickle=False) as f:
        x = f['embeddings']
        if (str(f['md5']) != ARCHIVE_MD5 or str(f['model']) != MODEL_SHA
                or x.shape != (34, 40, 13, 1024) or x.dtype != np.uint8):
            raise ValueError('Expected the original domestic fewshot29 feature cache')
    return x


def frames(x):
    return unit(np.sqrt(x.astype(np.float32)))


def pooled(z):
    return np.stack([unit(z.mean(axis=1)), unit(z.max(axis=1)),
                     unit(np.abs(np.diff(z, axis=1)).mean(axis=1))], axis=1)


def lags(z):
    return np.stack([unit(np.abs(z[:, h:]-z[:, :-h]).mean(axis=1)) for h in range(1, 9)], axis=1)


def pairwise(a, b):
    """Pairwise frame cosine. Layout is time A, time B, query, template."""
    x = a.reshape(-1, a.shape[-1])
    y = b.reshape(-1, b.shape[-1])
    return (x @ y.T).reshape(len(a), a.shape[1], len(b), b.shape[1]).transpose(1, 3, 0, 2)


def warp(cosine):
    """Endpoint-constrained symmetric DTW with a 3-hop band and two rolling rows."""
    n, _, queries, references = cosine.shape
    previous = np.full((n+1, queries, references), np.inf, dtype=np.float32)
    current = np.empty_like(previous)
    previous[0] = 0
    for i in range(1, n+1):
        current.fill(np.inf)
        for j in range(max(1, i-3), min(n, i+3)+1):
            d = np.maximum(0., 1.-cosine[i-1, j-1])
            # Enter diagonal cells with weight 2. Horizontal and vertical steps each
            # have weight 1 plus .03, so the total cell weight always equals 2*n.
            current[j] = d+np.minimum(previous[j-1]+d,
                                      np.minimum(previous[j], current[j-1])+.03)
        previous, current = current, previous
    return 1.-previous[-1]/(2*n)


def aggregate(z, shots):
    return unit(z.reshape(N, shots, *z.shape[1:]).sum(axis=1))


class Bank:
    def __init__(self, support):
        # Only the caller's enrollment split enters this object.
        if support.shape[0] != N or support.shape[1] not in (2, 3) or support.shape[2:] != (13, 1024):
            raise ValueError('Expected two or three registrations per pattern')
        self.shots = support.shape[1]
        self.z = support.reshape(-1, 13, 1024)
        self.pool = aggregate(pooled(self.z), self.shots)
        self.lag = aggregate(lags(self.z), self.shots)
        self.change = unit(np.abs(np.diff(self.z, axis=1)))

    def scores(self, z, kinds):
        result = {'pool': similarity(pooled(z), self.pool)}
        if 'lag' in kinds:
            result['lag'] = similarity(lags(z), self.lag)
        if 'change' in kinds:
            change = unit(np.abs(np.diff(z, axis=1)))
            result['change'] = self.combine(warp(pairwise(change, self.change)))
        if {'dtw', 'set', 'direct'} & kinds:
            c = pairwise(z, self.z)
            if 'dtw' in kinds:
                result['dtw'] = self.combine(warp(c))
            if 'set' in kinds:
                result['set'] = self.combine(.5*(c.max(0).mean(0)+c.max(1).mean(0)))
            if 'direct' in kinds:
                result['direct'] = self.combine(np.diagonal(c, axis1=0, axis2=1).mean(axis=-1))
        return result

    def combine(self, values):
        return values.reshape(len(values), N, self.shots).mean(axis=2)


def blend(scores, branch, weight):
    return scores['pool'] if not weight else (1.-weight)*scores['pool']+weight*scores[branch]


def fit(scores, methods):
    """Use enrollment examples only. Remove the true class before judging impostors."""
    classes = scores['pool'].shape[1]
    y = np.repeat(np.arange(classes), len(scores['pool'])//classes)
    result = {}
    for name, (branch, weight, correction) in methods.items():
        impostors = blend(scores, branch, weight).copy()
        impostors[np.arange(len(y)), y] = -np.inf
        attraction = np.sort(impostors, axis=0)[-3:].mean(axis=0)
        offsets = correction*(attraction-attraction.mean())
        peak = np.sort((impostors-offsets).max(axis=1))[::-1]
        limit = float(np.nextafter(peak[int(.05*len(peak))], np.float32(np.inf)))
        result[name] = (offsets, limit)
    return result


def develop(support):
    """Leave one enrollment index out per class. Artificial shifts operate on features only."""
    methods = {name: METHODS[name] for name in ('beta8', 'calibrated_pool', 'set_blend', PRIMARY)}
    kinds = {v[0] for v in methods.values()}
    stats = {k: {} for k in methods}
    y = np.arange(N)
    for i in range(3):
        bank = Bank(np.delete(support, i, axis=1))
        trained = fit(bank.scores(bank.z, kinds), methods)
        q = support[:, i]
        idx = np.arange(13)[None, :]+np.where(y[:, None] % 2 == 0, -2, 2)
        probes = dict(held_out=q, shifted=q[y[:, None], idx.clip(0, 12)],
                      repeated_frames=q[:, np.rint(np.arange(13)*.8).astype(int)],
                      mixed_features=unit(.8*q+.2*np.roll(q, 7, axis=0)))
        for scenario, trial in probes.items():
            scores = bank.scores(trial, kinds)
            for method, (branch, weight, _) in methods.items():
                offset, threshold = trained[method]
                values = blend(scores, branch, weight)-offset
                valid = values.max(axis=1) >= threshold
                good = values.argmax(axis=1) == y
                s = stats[method].setdefault(scenario, dict(correct=0, wrong=0, ambiguous=0))
                s['correct'] += int((valid & good).sum())
                s['wrong'] += int((valid & ~good).sum())
                s['ambiguous'] += int(((values >= threshold).sum(axis=1) > 1).sum())
    return stats


def benchmark(values, threshold, truth, baseline):
    known = truth >= 0
    accepted = values.max(axis=1) >= threshold
    correct = values.argmax(axis=1) == truth
    hits = correct & accepted
    competing = (values >= threshold) & (truth[:, None] != np.arange(N)[None, :])
    by_class = {}
    for i, pattern in enumerate(PATTERNS):
        own = truth == i
        by_class[pattern] = dict(correct=int(hits[own].sum()), wrong=int((accepted & ~correct & own).sum()),
                                 ap=metrics(own, values[:, i])['average_precision'])
    counts = hits[known].reshape(N, 37).sum(axis=1)
    delta = (hits[known].astype(int)-baseline[known].astype(int)).reshape(N, 37).mean(axis=1)
    rng = np.random.default_rng(70430)
    interval = np.quantile(rng.choice(delta, size=(10000, N)).mean(axis=1), [.025, .975])
    return dict(cutoff=threshold, known_accepted_correct=int(hits.sum()), closed_correct=int(correct.sum()),
                known_accepted_wrong=int((known & accepted & ~correct).sum()),
                known_rejected=int((known & ~accepted).sum()),
                competing_known=int((known & competing.any(axis=1)).sum()),
                unknown_false_accepts=int(accepted[~known].sum()),
                unknown_by_class=dict(zip(UNWANTED, accepted[~known].reshape(-1, 40).sum(1).tolist())),
                mean_ap=round(float(np.mean([r['ap'] for r in by_class.values()])), 5),
                known_vs_unknown_auc=metrics(known, values.max(axis=1))['roc_auc'],
                gained=int((hits & ~baseline).sum()), lost=int((baseline & ~hits).sum()),
                improved_patterns=int((delta > 0).sum()), worse_patterns=int((delta < 0).sum()),
                worst_correct=int(counts.min()), delta_interval95=interval.round(5).tolist(),
                by_pattern=by_class)


def run(cache, output):
    x = load(cache)
    support = frames(x[:N, :3])
    development = develop(support)
    bank = Bank(support)
    kinds = {v[0] for v in METHODS.values()}
    trained = fit(bank.scores(bank.z, kinds), METHODS)
    print('Frozen support thresholds:', {k: round(v[1], 5) for k, v in trained.items()}, flush=True)
    # This fixed query slice is identical to fewshot29. No registration position is recycled.
    query = np.concatenate((x[:N, 3:].reshape(-1, 13, 1024), x[N:].reshape(-1, 13, 1024)))
    truth = np.r_[np.repeat(np.arange(N), 37), np.full(400, -1)]
    if len(query) != len(truth):
        raise ValueError('Unexpected test shape')
    chunks = {name: [] for name in METHODS}
    controls = ['reverse']+['shuffle_'+str(seed) for seed in SEEDS]
    chunks.update({name: [] for name in controls})
    # Permute only the sequence branch, keeping the baseline descriptor and cutoff fixed.
    permutations = {seed: np.random.default_rng(seed).permuted(
        np.tile(np.arange(13), (len(query), 1)), axis=1) for seed in SEEDS}
    for start in range(0, len(query), 64):
        z = frames(query[start:start+64])
        raw = bank.scores(z, kinds)
        for name, (branch, weight, _) in METHODS.items():
            chunks[name].append(blend(raw, branch, weight)-trained[name][0])
        for name in controls:
            if name == 'reverse':
                changed = z[:, ::-1]
            else:
                p = permutations[int(name.split('_')[1])][start:start+len(z)]
                changed = z[np.arange(len(z))[:, None], p]
            warped = bank.combine(warp(pairwise(changed, bank.z)))
            chunks[name].append(.75*raw['pool']+.25*warped-trained[PRIMARY][0])
    result = {}
    base = np.concatenate(chunks['beta8'])
    baseline = (base.argmax(1) == truth) & (base.max(1) >= trained['beta8'][1])
    for name, batches in chunks.items():
        values = np.concatenate(batches)
        limit = trained[name if name in METHODS else PRIMARY][1]
        result[name] = benchmark(values, limit, truth, baseline)
        if name in controls:
            result[name].pop('by_pattern')
        print(name, *(result[name][k] for k in ('closed_correct', 'known_accepted_correct',
              'known_accepted_wrong', 'unknown_false_accepts', 'competing_known', 'mean_ap')), flush=True)
    previous = json.loads((Path(__file__).parent/'fewshot29-results.json').read_text(encoding='utf8'))
    original = previous['results']['three_views']
    for a, b in [('closed_correct', 'closed_correct'), ('accepted_correct', 'known_accepted_correct'),
                 ('accepted_wrong', 'known_accepted_wrong'), ('known_rejected', 'known_rejected'),
                 ('mean_ap', 'mean_ap'), ('known_with_competing_hit', 'competing_known')]:
        if original[a] != result['beta8'][b]:
            raise ValueError('Beta 8 baseline mismatch: '+a)
    write(output, dict(primary=PRIMARY, model_sha256=MODEL_SHA, archive_md5=ARCHIVE_MD5,
                       enrollment=72, known=888, unknown=400, development=development, results=result))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    run(args.cache, args.report)
