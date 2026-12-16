"""Paired end-to-end acoustic replay, including the RC12 knock veto.

Use local public caches only. The visit arm enables the task-specific detector
for the whole recording. The downstream policy is identical across all arms
(no scheduled followups, personal examples, or device delivery).
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

import contrast_replay
import fs32_replay
import home33_replay
import impact_guard_replay
import residence_noise
import residence_replay
import timed_replay


def measurements(rows, refs=None, subgroups=False):
    """One first request per clip, independent of corrections to that request."""
    groups = {}
    if not rows:
        raise ValueError('Empty replay')
    seen = set()
    for group, key, label, view, samples, tracks in rows:
        if len(tracks) != 3 or (group, key, view) in seen:
            raise ValueError('Inconsistent paired replay')
        seen.add((group, key, view))
        name = group + '/' + label if subgroups else label
        target = groups.setdefault(name, {k: Counter() for k in ('rc11', 'normal', 'visit')})
        start = (1 + int(view))*1000 if group == 'paired' else 0
        for (_, counts), actions in zip(target.items(), tracks, strict=True):
            kinds = [kind for kind, update, at in actions if not update and at >= start]
            counts.update(clips=1, triggered=int(bool(kinds)), requests=len(kinds),
                          first_correct=int(kinds[:1] == [label]), first_alarm=int(kinds[:1] == ['alarm']),
                          first_uncertain=int(kinds[:1] == ['uncertain_ring']))
    result = dict(clips=len(rows), groups=groups)
    if refs is not None:
        timing = {}
        for i, name in enumerate(('normal', 'visit'), 1):
            paired = [(*r[:5], [r[5][0], r[5][i]]) for r in rows]
            compared = timed_replay.compare(paired, refs)
            timing[name] = {k: [v[arm]['first_correct_in_time'] for arm in ('before', 'after')]
                            for k, v in compared['by_source'].items()}
            timing[name]['regressions'] = compared['regressions']
        result['timed'] = timing
    return result


def report(panels):
    sizes = dict(history=4879, existing=160, fs32=27, home33=106, mixed=212, fresh=72, extra=11)
    if {name: len(rows) for name, rows in panels.items()} != sizes:
        raise ValueError('Missing replay rows')
    home = {(r['subgroup'], r['id']): (r['label'], r['intervals_ms'])
            for r in home33_replay.sources() if r['label'] != 'control'}
    results = {'history': measurements(panels['history']),
               'existing': measurements(panels['existing'], timed_replay.references()),
               'fs32': measurements(panels['fs32']),
               'extra': measurements(panels['extra'], subgroups=True),
               'home33': measurements(panels['home33'], home, True)}
    for name, conditions in [('mixed', ('10','0')), ('fresh', ('clean','10','0'))]:
        originals = None
        for condition in conditions:
            subset = [r for r in panels[name] if r[3] == condition]
            ids = {(r[0], r[1], r[2]) for r in subset}
            if len(subset)*len(conditions) != sizes[name] or (originals is not None and ids != originals):
                raise ValueError('Mismatched room replay')
            originals = ids
            results[name+'_'+condition] = measurements(subset, home if name == 'mixed' else None, True)
    weights = (impact_guard_replay.CORE/'KnockContextWeights.java').read_text(encoding='utf8')
    return dict(knock_weights_sha256=hashlib.sha256(weights.encode()).hexdigest(),
                timing_tolerance_ms=timed_replay.TOLERANCE_MS, panels=results)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    d = args.downloads
    streams = {'history': contrast_replay.history(d), 'existing': contrast_replay.independent(d),
               'fs32': fs32_replay.prepare(d), 'home33': impact_guard_replay.home33(d),
               'mixed': residence_noise.challenge(d), 'fresh': residence_noise.challenge(d, True),
               'extra': residence_noise.extra(d)}
    panels = {k: residence_replay.run(args.model, v, visit=True, combined=True)
              for k, v in streams.items()}
    args.output.write_text(json.dumps(report(panels), indent=2, sort_keys=True)+'\n', encoding='utf8')
