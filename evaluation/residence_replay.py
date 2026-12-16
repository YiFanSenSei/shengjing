"""Replay the isolated RC12 bell changes, without the separate knock veto.

Use local, pinned public corpora only. Both Home32 panels are now development
panels. The historical panel influenced selection. External panels use frozen
weights and do not select parameters. No task or personal profile is inferred.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import numpy as np

import contrast_replay
import fs32_replay
import home33_replay
import impact_guard_replay as previous
import ring_replay
import room_audio
import temporal_folds
import timed_replay
import train_impact_guard
import train_residence as learner
import train_temporal


def run(model, streams, replacements=None, visit=False, *, combined=False):
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        files = previous.weighted_sources(work, replacements or {})
        subprocess.run(['javac', '-encoding', 'utf8', '-d', work, *files,
                        previous.HERE / 'ResidenceReplay.java'], check=True)
        binary = work / 'stream.bin'
        rows = ring_replay.prepare(model, [streams], binary)
        command = ['java', '-Xmx256m', '-cp', work, 'ResidenceReplay']

        def process(options):
            with binary.open('rb') as stream:
                lines = subprocess.check_output(command + options, stdin=stream, text=True).splitlines()
            return [json.loads(s)[:2] for s in lines]

        standard = process(['--full'] if combined else [])
        if not visit:
            return [(*r, e) for r, e in zip(rows, standard, strict=True)]
        waiting = process(['--visit'] if combined else ['--visit-only'])
        if any(s[0] != v[0] for s, v in zip(standard, waiting, strict=True)):
            raise ValueError('Unstable reference')
        return [(*r, [*s, v[1]]) for r, s, v in zip(rows, standard, waiting, strict=True)]


def summarize(rows, refs=None, leads=None):
    """Only first, non-update events matched to an annotated onset count."""
    timing, changed, totals, lost = [], Counter(), {}, Counter()
    gains = {}
    for group, key, label, view, samples, (old, new) in rows:
        if old != new:
            changed[label] += 1
        name = view + '/' + label if leads is not None else label
        stats = totals.setdefault(name, {'before': Counter(), 'after': Counter()})
        start = (1+int(view))*1000 if group == 'paired' else 0
        first = []
        for side, trace in zip(('before', 'after'), (old, new), strict=True):
            events = [k for k, update, at in trace if not update and at >= start]
            stats[side].update(files=1, notified=int(bool(events)), requests=len(events),
                               first_correct=int(events[:1] == [label]), alarm=int('alarm' in events))
            first.append(events[:1])
        if first[0] == [label] and first[1] != first[0]:
            lost[label] += 1
        if refs is not None and label != 'control':
            pool = view if leads is not None else group
            timing.append((pool, key, label, view, samples, [old, new]))
            if label == 'doorbell' and old != new:
                lead = 1000 if leads is None else leads[pool, key] / 16
                truth = timed_replay.targets(label, refs[pool, key][1], samples, lead, tail_ms=1000)
                before, after = (timed_replay.score_trace(truth, samples, seq) for seq in (old, new))
                if not before[0]['first_correct_in_time'] and after[0]['first_correct_in_time']:
                    first_at = next(t for _, update, t in new if not update)
                    start = truth[min(after[1])]['onset_s']*1000
                    gains.setdefault(pool, []).append(round(first_at-start, 3))
    out = dict(views=len(rows), changed=dict(changed), lost_first=dict(lost), metrics=totals)
    if refs is not None:
        out['timing'] = timed_replay.compare(timing, refs, lead_samples=leads)
        out['new_first_latency_ms'] = {k: sorted(v) for k, v in gains.items()}
    return out


def compare(rows, refs=None, leads=None):
    def pair(i):
        return summarize([(*r[:5], r[5][i:i+2]) for r in rows], refs, leads)
    out = {'ordinary': pair(0)}
    if len(rows[0][5]) == 3:
        out['visit_increment'] = pair(1)
    return out


def development(rows, homes, offsets):
    if len(rows) != 720 or len(offsets) != 720 or {(r[1], r[3]) for r in rows} != set(offsets):
        raise ValueError('Incomplete development views')
    refs = {(c, r['id']): (r['label'], r['intervals_ms'])
            for c in temporal_folds.CONDITIONS for r in homes if r['label'] != 'control'}
    lead = {(c, k): offsets[k, c] for c, k in refs}
    return compare(rows, refs, lead)


def folds(args):
    records = learner.sources()
    homes = [r for r in records if r['author_group'].startswith('home/')]
    data = learner.Bags(learner.views(records, args.downloads, args.model, args.room_cache))
    if learner.export(*learner.fit(data)) != (previous.CORE / 'ResidenceWeights.java').read_text(encoding='utf8'):
        raise ValueError('Full weights differ; check environment and inputs')
    legacy = train_temporal.Clips(train_temporal.views(train_temporal.sources(), args.room_cache, args.home_cache))
    features = legacy.features()
    knock = list(train_impact_guard.examples(args.downloads, args.model, args.room_cache, args.home_cache))
    rooms = [room_audio.read_background(args.downloads, name) for name in room_audio.DEMAND]
    rows, offsets = [], {}

    def audio(sources):
        for r in sources:
            src = room_audio.load_ogg(room_audio.source_file(args.downloads, r, False))[0]
            for condition, x in zip(temporal_folds.CONDITIONS, room_audio.views(src, r['id'], r['label'], rooms)):
                offsets[r['id'], condition] = len(x)-len(src)-16000
                yield 'home32', r['id'], r['label'], condition, x

    for f in range(4):
        held = [r for r in homes if r['fold'] == f]
        weights = {'TemporalWeights.java': temporal_folds.fit_fold(legacy, features, f),
                   'ImpactGuardWeights.java': train_impact_guard.export(train_impact_guard.fit(knock, f)),
                   'ResidenceWeights.java': learner.export(*learner.fit(data, f))}
        rows.extend(run(args.model, audio(held), weights, True))
    return development(rows, homes, offsets)


def external(name, rows):
    if name == 'existing':
        return compare(rows, timed_replay.references())
    if name == 'home33':
        refs = {(r['subgroup'], r['id']): (r['label'], r['intervals_ms'])
                for r in home33_replay.sources() if r['label'] != 'control'}
        return compare(rows, refs)
    return compare(rows)


def report(parts):
    expected = {'development': 720, 'history': 4879, 'existing': 160, 'fs32': 27, 'home33': 106}
    if {k: item['ordinary']['views'] for k, item in parts.items()} != expected:
        raise ValueError('Missing views')
    weights = (previous.CORE / 'ResidenceWeights.java').read_text(encoding='utf8')
    return dict(weights_sha256_lf=hashlib.sha256(weights.encode()).hexdigest(), panels=parts)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ('downloads', 'model', 'room_cache', 'home_cache', 'output'):
        cli.add_argument(key, type=Path)
    args = cli.parse_args()
    parts = {'development': folds(args)}
    for name, stream in [('history', contrast_replay.history(args.downloads)),
                         ('existing', contrast_replay.independent(args.downloads)),
                         ('home33', previous.home33(args.downloads)),
                         ('fs32', fs32_replay.prepare(args.downloads))]:
        parts[name] = external(name, run(args.model, stream, visit=name == 'history'))
    args.output.write_text(json.dumps(report(parts), sort_keys=True, indent=2) + '\n', encoding='utf8')
