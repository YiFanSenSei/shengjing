"""Pair RC14 and RC15 action traces. Only open the unseen panel after model selection."""
import argparse
import hashlib
import json
from pathlib import Path

import rc14_check as previous
import rc14_data

base = previous.base
HERE = Path(__file__).resolve().parent
ARMS = ('rc14', 'rc15')
WEIGHT = 'StreamWeights.java'
REQUIRED = set(base.REFERENCE) | {'novel', 'ambient', 'challenge'}


def renamed(stats):
    result = dict(stats)
    result.update(rc14=result.pop('rc12'), rc15=result.pop('rc13'))
    return result


def _measures(rows, panel):
    sources = None
    if panel == 'novel':
        sources = previous.rc13_data.manifest()
    elif panel == 'challenge':
        sources = rc14_data.manifest()
    elif panel == 'unseen':
        import rc15_data
        sources = rc15_data.manifest()
    stats = base.measures(rows, panel, sources, reference={})
    for mode in base.MODES:
        stats[mode] = {name: renamed(values) for name, values in stats[mode].items()}
    if panel == 'ambient':
        stats['duration_seconds'] = sum(r[4] for r in rows) / 16000
        stats['per_recording'] = {r[1]: {mode: renamed(base.summarize([(*r, None)], mode))
                                        for mode in base.MODES} for r in rows}
    return stats


def compare(rows, panel):
    if panel in REQUIRED:
        reference = json.loads((HERE / 'rc14-results.json').read_bytes())['panels'][panel]
        if base.trace_digest(rows, 0) != reference['trace_sha256'][1]:
            raise ValueError('RC14 mismatch for ' + panel)
    elif panel != 'unseen':
        raise ValueError('Unknown panel ' + panel)
    return _measures(rows, panel)


def report(panels, folder):
    if set(panels) not in (REQUIRED, REQUIRED | {'unseen'}):
        raise ValueError('Incomplete RC15 replay')
    scores = {key: compare(rows, key) for key, rows in panels.items()}
    weights = {}
    for i in range(-1, 4):
        name = 'full' if i < 0 else f'fold{i}'
        path = base.prior.CORE if i < 0 else folder / name
        weights[name] = hashlib.sha256((path / WEIGHT).read_text(encoding='utf8').encode()).hexdigest()
    if len(set(weights.values())) != 5:
        raise ValueError('Missing distinct fold-specific stream weights')
    return dict(stream_weights_sha256_lf=weights, tolerance_ms=base.timed_replay.TOLERANCE_MS, panels=scores)


def home_replay(downloads, model, folds, *, skip_zero=False):
    return previous.home_replay(downloads, model, folds, arms=ARMS, extra_weights=(WEIGHT,),
                                skip_zero=skip_zero)


def check_input(downloads, model, folds):
    """Skip digitally silent windows in both arms, separately from the baseline trace check."""
    import rc15_data
    panels = dict(home32=home_replay(downloads, model, folds, skip_zero=True),
                  unseen=base.run(model, rc15_data.challenge(downloads), arms=ARMS, skip_zero=True))
    return {key: _measures(rows, key) for key, rows in panels.items()}


def replay(downloads, model, folds, unseen=False):
    panels = {'home32': home_replay(downloads, model, folds)}
    streams = dict(history=base.contrast_replay.history(downloads),
                   existing=base.contrast_replay.independent(downloads),
                   fs32=base.fs32_replay.prepare(downloads), home33=base.prior.home33(downloads),
                   mixed=base.residence_noise.challenge(downloads),
                   fresh=base.residence_noise.challenge(downloads, True),
                   extra=base.residence_noise.extra(downloads), novel=previous.rc13_data.challenge(downloads),
                   ambient=previous.backgrounds(downloads), challenge=rc14_data.challenge(downloads))
    if unseen:
        import rc15_data
        streams['unseen'] = rc15_data.challenge(downloads)
    for key, rows in streams.items():
        panels[key] = base.run(model, rows, arms=ARMS)
    return report(panels, folds)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'folds', 'output'):
        cli.add_argument(arg, type=Path)
    scope = cli.add_mutually_exclusive_group()
    scope.add_argument('--unseen', action='store_true', help='Also replay the frozen RC15 holdout')
    scope.add_argument('--input-check', action='store_true', help='Home32 + unseen, skip digitally silent windows')
    args = cli.parse_args()
    data = (check_input(args.downloads, args.model, args.folds) if args.input_check else
            replay(args.downloads, args.model, args.folds, args.unseen))
    args.output.write_text(json.dumps(data, sort_keys=True, indent=2)+'\n', encoding='utf8', newline='\n')
