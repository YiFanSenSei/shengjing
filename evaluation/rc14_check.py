"""Paired streaming RC13 / RC14 replay on source-disjoint developer folds and regressions.

Use the same local cache layout, folds and input preparation as rc13_check.
Do not open the optional unknown recordings until the candidate is locked.
"""
import argparse
import hashlib
import json
from pathlib import Path

import rc13_check as base
import rc13_data

HERE = Path(__file__).resolve().parent
ARMS = ('rc13', 'rc14')
WEIGHT = 'EventWeights.java'


def backgrounds(downloads):
    for name in base.room_audio.DEMAND:
        yield 'ambient', name, 'control', 'original', base.room_audio.read_background(downloads, name)
    other = base.residence_noise
    for name, pcm in zip(other.BACKGROUNDS, other.rooms(downloads), strict=True):
        yield 'ambient', name, 'control', 'original', pcm


def renamed(stats):
    result = dict(stats)
    first, second = result.pop('rc12'), result.pop('rc13')
    result.update(rc13=first, rc14=second)
    return result


def compare(rows, panel, sources=None):
    reference = json.loads((HERE / 'rc13-results.json').read_bytes())['panels']
    if panel in reference and base.trace_digest(rows, 0) != reference[panel]['trace_sha256'][1]:
        raise ValueError('RC13 mismatch for ' + panel)
    if panel == 'novel':
        sources = rc13_data.manifest()
    if panel == 'ambient':
        if len(rows) != 5 or {r[1] for r in rows} != set(base.room_audio.DEMAND) | set(base.residence_noise.BACKGROUNDS):
            raise ValueError('Incomplete continuous replay')
    stats = base.measures(rows, panel, sources, reference={})
    for mode in base.MODES:
        for name in stats[mode]:
            stats[mode][name] = renamed(stats[mode][name])
    if panel == 'ambient':
        stats['duration_seconds'] = sum(r[4] for r in rows) / 16000
        stats['per_recording'] = {r[1]: {mode: renamed(base.summarize([(*r, None)], mode))
                                        for mode in base.MODES} for r in rows}
    return stats


def report(panels, folder):
    required = set(base.REFERENCE) | {'novel', 'ambient'}
    if set(panels) not in (required, required | {'challenge'}):
        raise ValueError('Incomplete RC14 replay')
    extra = None
    if 'challenge' in panels:
        import rc14_data
        extra = rc14_data.manifest()
    scores = {k: compare(rows, k, extra if k == 'challenge' else None) for k, rows in panels.items()}
    weights = {}
    for i in range(-1, 4):
        name = 'full' if i < 0 else f'fold{i}'
        path = base.prior.CORE if i < 0 else folder/name
        weights[name] = hashlib.sha256((path/WEIGHT).read_text(encoding='utf8').encode()).hexdigest()
    if len(set(weights.values())) != 5:
        raise ValueError('Missing creator-specific weights')
    return dict(event_weights_sha256_lf=weights, tolerance_ms=base.timed_replay.TOLERANCE_MS, panels=scores)


def home_replay(downloads, model, folds, *, skip_zero=False, arms=ARMS, extra_weights=()):
    homes = [r for r in base.train_residence.sources() if r['author_group'].startswith('home/')]
    noise = [base.room_audio.read_background(downloads, n) for n in base.room_audio.DEMAND]

    def samples(fold):
        for r in homes:
            if r['fold'] == fold:
                audio = base.room_audio.load_ogg(base.room_audio.source_file(downloads, r, False))[0]
                copies = base.room_audio.views(audio, r['id'], r['label'], noise)
                for v, pcm in zip(base.temporal_folds.CONDITIONS, copies):
                    yield 'home32', r['id'], r['label'], v, pcm

    rows = []
    for i in range(4):
        path = folds / f'fold{i}'
        weights = base.weights(path)
        for name in (WEIGHT, *extra_weights):
            weights[name] = (path / name).read_text(encoding='utf8')
        rows.extend(base.run(model, samples(i), weights, arms=arms, skip_zero=skip_zero))
    return rows


def check_input(downloads, model, folds):
    """Sensitivity to skipping digitally silent input. Separate from the locked RC13 trace test."""
    import rc14_data
    panels = dict(home32=home_replay(downloads, model, folds, skip_zero=True),
                  challenge=base.run(model, rc14_data.challenge(downloads), arms=ARMS, skip_zero=True))
    output = {}
    for key, rows in panels.items():
        sources = rc14_data.manifest() if key == 'challenge' else None
        result = base.measures(rows, key, sources, reference={})
        for mode in base.MODES:
            result[mode] = {name: renamed(values) for name, values in result[mode].items()}
        output[key] = result
    return output


def replay(downloads, model, folds, challenge):
    panels = {'home32': home_replay(downloads, model, folds)}
    streams = dict(history=base.contrast_replay.history(downloads),
                   existing=base.contrast_replay.independent(downloads),
                   fs32=base.fs32_replay.prepare(downloads), home33=base.prior.home33(downloads),
                   mixed=base.residence_noise.challenge(downloads),
                   fresh=base.residence_noise.challenge(downloads, True),
                   extra=base.residence_noise.extra(downloads), novel=rc13_data.challenge(downloads),
                   ambient=backgrounds(downloads))
    if challenge:
        import rc14_data
        streams['challenge'] = rc14_data.challenge(downloads)
    for key, rows in streams.items():
        panels[key] = base.run(model, rows, arms=ARMS)
    return report(panels, folds)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'folds', 'output'):
        cli.add_argument(arg, type=Path)
    scope = cli.add_mutually_exclusive_group()
    scope.add_argument('--challenge', action='store_true')
    scope.add_argument('--input-check', action='store_true', help='Home32 + challenge, skip digitally silent windows')
    args = cli.parse_args()
    data = (check_input(args.downloads, args.model, args.folds) if args.input_check else
            replay(args.downloads, args.model, args.folds, args.challenge))
    args.output.write_text(json.dumps(data, sort_keys=True, indent=2)+'\n', encoding='utf8', newline='\n')
