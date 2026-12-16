"""Paired RC10 and RC11 Java replay of the weak knock-pair guard.

Requires the pinned public audio and model on disk. Never records audio,
fetches new sources or touches a phone. Run from the repository root.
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
import ring_replay
import room_audio
import temporal_folds
import temporal_replay
import timed_replay
import train_impact_guard
import train_temporal

HERE = Path(__file__).parent
CORE = train_impact_guard.CORE


def weighted_sources(folder, replacements):
    files = {p.name: p for p in CORE.glob('*.java')}
    for name, text in replacements.items():
        if name not in files:
            raise ValueError('Unknown model ' + name)
        files[name] = folder / name
        files[name].write_text(text, encoding='utf8', newline='\n')
    return list(files.values())


def run(model, streams, replacements=None):
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        sources = weighted_sources(work, replacements or {})
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', work, *sources,
                        HERE / 'ImpactGuardReplay.java'], check=True)
        binary = work / 'stream.bin'
        index = ring_replay.prepare(model, [streams], binary)
        with binary.open('rb') as audio:
            lines = subprocess.check_output(['java', '-Xmx256m', '-cp', work, 'ImpactGuardReplay'],
                                            stdin=audio, text=True).splitlines()
        return [(*row, json.loads(line)) for row, line in zip(index, lines, strict=True)]


def summarize(rows, refs=None, offsets=None):
    """Do not credit shifted false alerts, lost true alerts, or silent updates."""
    by_label = {}
    changes = []
    errors = Counter()
    traces = []
    filtered = 0
    for group, key, label, condition, samples, (before, after, suppressed) in rows:
        filtered += suppressed
        if label != 'control' and refs is not None:
            traces.append((group, key, label, condition, samples, [before, after]))
        start = (1 + int(condition))*1000 if group == 'paired' else 0
        stats = by_label.setdefault(label, {'before': Counter(), 'after': Counter()})
        for side, trace in (('before', before), ('after', after)):
            events = [kind for kind, update, at in trace if not update and at >= start]
            stats[side].update(clips=1, notified=int(bool(events)), requests=len(events),
                               first_correct=int(events[:1] == [label]),
                               first_knock=int(events[:1] == ['knock']),
                               first_alarm=int(events[:1] == ['alarm']))
        if before == after:
            continue
        changes.append(dict(id=key, group=group, label=label, condition=condition,
                            before=before, after=after))
        if label in ('knock', 'alarm'):
            errors['changed_knock_or_alarm'] += 1
        if label == 'doorbell' and refs is None:
            errors['changed_untimed_doorbell'] += 1
        if [a for a in before if a[0] != 'knock'] != [a for a in after if a[0] != 'knock']:
            errors['changed_other_actions'] += 1
        if sum(not u for _, u, _ in after) > sum(not u for _, u, _ in before):
            errors['extra_requests'] += 1
    result = dict(clips=len(rows), filtered_frames=filtered, by_label=by_label,
                  changed_traces=changes, regressions=errors)
    if refs is not None:
        result['timed'] = timed_replay.compare(traces, refs, lead_samples=offsets)
        errors.update(result['timed']['regressions'])
    result['passed'] = bool(rows) and not errors
    return result


def development(args):
    records = train_temporal.sources()
    homes = [r for r in records if r.get('role') == 'development']
    offsets = temporal_folds.timings(homes, args.home_cache)
    backgrounds = [room_audio.read_background(args.downloads, name) for name in room_audio.DEMAND]
    data = train_temporal.Clips(train_temporal.views(records, args.room_cache, args.home_cache))
    features = data.features()
    clips = list(train_impact_guard.examples(args.downloads, args.model, args.room_cache, args.home_cache))
    output = []
    for fold in range(4):
        held = [r for r in homes if r['fold'] == fold]
        guard = train_impact_guard.export(train_impact_guard.fit(clips, fold))
        temporal = temporal_folds.fit_fold(data, features, fold)
        inputs = temporal_folds.clips(held, args.downloads, backgrounds, offsets)
        output.extend(run(args.model, inputs, {'TemporalWeights.java': temporal,
                                               'ImpactGuardWeights.java': guard}))
    intervals = {r['id']: r['intervals_ms'] for r in homes if r['label'] != 'control'}
    return summarize_development(output, offsets, intervals)


def summarize_development(rows, offsets, intervals):
    refs, lead, tracks = {}, {}, []
    if len(rows) != 378 or {(row[1], row[3]) for row in rows} != set(offsets):
        raise ValueError('Incomplete development set')
    for _, key, label, condition, samples, outputs in rows:
        tracks.append((condition, key, label, condition, samples, outputs))
        if label != 'control':
            refs[condition, key] = label, intervals[key]
            lead[condition, key] = offsets[key, condition]
    return summarize(sorted(tracks, key=lambda r: (r[1], r[3])), refs, lead)


def external(rows, cohort):
    if cohort == 'existing':
        return summarize(rows, timed_replay.references())
    if cohort == 'fs32':
        return summarize(rows)
    manifest = home33_replay.sources() if cohort == 'home33' else temporal_replay.home32_sources()
    refs = {(r['subgroup'] if cohort == 'home33' else 'home32', r['id']): (r['label'], r['intervals_ms'])
            for r in manifest if r['label'] != 'control'}
    result = summarize(rows, refs)
    if cohort == 'home33':
        result['first_in_time'] = {k: v['after']['first_correct_in_time']
                                   for k, v in result['timed']['by_source'].items()}
    return result


def home33(downloads):
    for item in home33_replay.sources():
        audio = ring_replay.load_ogg(ring_replay.source_file(downloads, item, False))[0]
        yield item['subgroup'], item['id'], item['label'], 'clean', np.pad(audio, (16000, 16000))


def report(results):
    expected = {'history': 4879, 'development': 378, 'existing': 160,
                'home32': 114, 'home33': 106, 'fs32': 27}
    if {name: item['clips'] for name, item in results.items()} != expected:
        raise ValueError('Incomplete replay')
    weights = (CORE / 'ImpactGuardWeights.java').read_text(encoding='utf8').encode()
    return dict(weights_sha256_lf=hashlib.sha256(weights).hexdigest(),
                passed=all(r['passed'] for r in results.values()), results=results)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'room_cache', 'home_cache', 'output'):
        parser.add_argument(arg, type=Path)
    args = parser.parse_args()
    results = {'development': development(args),
               'history': summarize(run(args.model, contrast_replay.history(args.downloads)))}
    for name, inputs in [('existing', contrast_replay.independent(args.downloads)),
                         ('home32', temporal_replay.home32(args.downloads, temporal_replay.home32_sources())),
                         ('home33', home33(args.downloads)), ('fs32', fs32_replay.prepare(args.downloads))]:
        results[name] = external(run(args.model, inputs), name)
    output = report(results)
    args.output.write_text(json.dumps(output, indent=2, sort_keys=True) + '\n', encoding='utf8')
    if not output['passed']:
        raise SystemExit('Unexpected regression. Inspect individual traces.')
