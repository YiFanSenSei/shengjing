"""Compare RC12 and the duplex recognizer on identical local PCM and cached frame outputs.

Ordinary/awaiting are separate acoustic counterfactuals, not a simulated task or device.
Home32 uses four creator folds. Only run the optional new panel after model selection.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path
import subprocess
import tempfile

import contrast_replay
import fs32_replay
import home33_replay
import impact_guard_replay as prior
import rc12_data
import residence_noise
import ring_replay
import room_audio
import temporal_folds
import timed_replay
import train_impact_guard
import train_residence
import train_temporal

HERE = Path(__file__).resolve().parent
MODES = ('normal', 'visit')
ARMS = ('rc12', 'rc13')
# Sorted metadata (group, recording, label, condition, sample count) and both full action
# traces. Reference generated with the engine at 3507b69 and matched to the RC12 runs.
REFERENCE = {
    'history': '90e6b14babfac7b06df9c368b633efe9217f3c0e919aee36babc52bf8450c11a',
    'existing': 'f49ca05c5b5f4d74ec768a068dec88d98997e7448b900727bb38cf130e30be21',
    'home33': '9f0fd8a68ca7660338724f5624663112b51dbc4dc1c290dafb9546d92b06f42b',
    'fs32': '226c3c389c0baad7bbaea6acd5b3fb1d23fc8d4ae549075d6ed90aa2accd1d31',
    'mixed': '368b8871881b00bf031df3de20b2be590d2ee154ac4945a9df2a960ff75d94aa',
    'fresh': 'd2a25fda1242e5766c8dabdda490a6435d7bff6d832378248d0bab4881dd8495',
    'extra': '9a9de8c2ebcc3f4e318f39daaa22cf2a02df071401ac09e61a7bfc830aef19b9',
    'home32': '9111743cc8073152b81d40a110d068c4801c7f844ce09efb47b0945bb9eea173',
}
LEGACY = ('TemporalWeights.java', 'ImpactGuardWeights.java', 'ResidenceWeights.java')
DUPLEX = 'DuplexWeights.java'


def trace_digest(rows, arm):
    payload = sorted([*r[:5], *(r[5][mode][arm] for mode in MODES)] for r in rows)
    return hashlib.sha256(json.dumps(payload, separators=(',', ':')).encode()).hexdigest()


def views(rows, panel, sources=None):
    """Attach reference times only after detection. Never infer onsets from energy peaks."""
    if not rows:
        raise ValueError('Empty replay')
    refs = {}
    if panel == 'existing':
        refs = timed_replay.references()
    if panel in ('mixed', 'home33'):
        sources = home33_replay.sources()
    if panel == 'home32':
        sources = [r for r in train_residence.sources() if r['author_group'].startswith('home/')]
    if panel == 'fresh':
        sources = rc12_data.manifest()
    if sources is not None:
        groups = {('home32' if panel == 'home32' else r['subgroup'], r['id']): r for r in sources}
        kinds = set(temporal_folds.CONDITIONS) if panel == 'home32' else {'clean', '10', '0'}
        if panel in ('mixed', 'home33'):
            kinds = {'10', '0'} if panel == 'mixed' else {'clean'}
        expected = {(g, k, r['label'], v) for (g, k), r in groups.items() for v in kinds}
        if len(expected) != len(rows) or expected != {tuple(r[:4]) for r in rows}:
            raise ValueError('Incomplete or mislabeled set of views')
        refs = {k: (r['label'], r['intervals_ms']) for k, r in groups.items()
                if r['label'] != 'control' and r.get('intervals_ms')}
    clean = {(g, k): n for g, k, _, v, n, _ in rows if v == 'clean'}
    seen = set()
    for g, k, label, v, n, tracks in rows:
        if (g, k, v) in seen or set(tracks) != set(MODES) or any(len(t) != 2 for t in tracks.values()):
            raise ValueError('Unpaired recordings')
        seen.add((g, k, v))
        truth = None
        if (g, k) in refs:
            name, intervals = refs[g, k]
            jitter = n - clean[g, k] if panel == 'home32' else 0
            if name != label or not 0 <= jitter < 4000:
                raise ValueError('Reference alignment changed')
            truth = timed_replay.targets(label, intervals, n, 1000 + jitter / 16, tail_ms=1000)
        yield g, k, label, v, n, tracks, truth


def score(label, samples, track, truth=None, start=0):
    """Exclude silent updates. For paired alarms ignore only the known pre-alarm prefix."""
    previous = -1
    events = []
    for kind, update, at in track:
        if (type(update) is not bool or type(at) is not int or not max(previous, 0) <= at <= samples/16
                or kind not in ('knock', 'alarm', 'doorbell', 'uncertain_ring')):
            raise ValueError('Invalid notification')
        previous = at
        if not update and at >= start:
            events.append((kind, at))
    first = events[0][0] if events else 'silent'
    values = Counter(requests=len(events), triggered=int(bool(events)), first_correct=int(first == label))
    values['first_' + first] += 1
    delay = None
    if truth:
        counts, matches, _ = timed_replay.score_trace(truth, samples, track)
        values.update(timed_views=1, first_in_time=counts['first_correct_in_time'],
                      matched_intervals=counts['matched_intervals'], duplicates=counts['duplicates'],
                      early=counts['early'], late_or_between=counts['after_or_between'])
        if values['first_in_time']:
            # Match the nearest active interval, as in metrics.match_events.
            at = events[0][1]
            delay = round(at - max(truth[i]['onset_s']*1000 for i in matches
                                   if truth[i]['onset_s'] <= at/1000 <= truth[i]['offset_s'] +
                                   timed_replay.TOLERANCE_MS/1000), 3)
    return values, delay


def summarize(rows, mode):
    totals, latencies, changes = [Counter(), Counter()], [[], []], Counter()
    gains = []
    changed = set()
    for g, k, label, v, samples, tracks, truth in rows:
        before, after = tracks[mode]
        start = (1 + int(v))*1000 if g == 'paired' else 0
        if before != after:
            changes['traces'] += 1
            changed.add((g, k))
            if [e for e in before if e[2] < start] != [e for e in after if e[2] < start]:
                changes['prefix_changes'] += 1
        pair = []
        for i, trace in enumerate((before, after)):
            stats, delay = score(label, samples, trace, truth, start)
            pair.append(stats)
            totals[i].update(stats)
            if delay is not None:
                latencies[i].append(delay)
        for metric in ('first_correct', 'triggered', 'first_in_time', 'requests'):
            delta = pair[1][metric] - pair[0][metric]
            if delta:
                changes[('gained_' if delta > 0 else 'lost_') + metric] += abs(delta)
        if pair[1]['first_in_time'] and not pair[0]['first_in_time']:
            gains.append(latencies[1][-1])
        if truth and before != after:
            old, new = (timed_replay.score_trace(truth, samples, trace) for trace in (before, after))
            if old[1] - new[1]:
                changes['lost_intervals'] += len(old[1] - new[1])
            for (reason, _), count in (new[2] - old[2]).items():
                changes['added_' + reason] += count
    for counts, delays in zip(totals, latencies):
        if delays:
            delays.sort()
            for q in (50, 95):
                counts[f'first_p{q}_ms'] = delays[math.ceil(len(delays) * q / 100) - 1]
    if changed:
        changes['sources'] = len(changed)
    result = dict(views=len(rows), recordings=len({(r[0], r[1]) for r in rows}),
                  rc12=totals[0], rc13=totals[1], changes=changes)
    if gains:
        result['new_timely_first_ms'] = sorted(gains)
    return result


def measures(rows, panel, sources=None, *, reference=REFERENCE):
    before = trace_digest(rows, 0)
    if panel in reference and before != reference[panel]:
        raise ValueError('Baseline mismatch on ' + panel)
    buckets = defaultdict(list)
    for row in views(rows, panel, sources):
        group, key, label, view = row[:4]
        if panel == 'history':
            buckets[label].append(row)
            if label == 'doorbell':
                buckets[view + '/' + label].append(row)
        elif panel in ('home32', 'existing', 'fs32'):
            buckets[view + '/' + label].append(row)
        else:
            buckets[view + '/' + group + '/' + label].append(row)
            if label == 'control':
                buckets[view + '/all/control'].append(row)
    return dict(views=len(rows), trace_sha256=[before, trace_digest(rows, 1)],
                **{m: {name: summarize(group, m) for name, group in buckets.items()} for m in MODES})


def weights(folder):
    return {name: (folder / name).read_text(encoding='utf8') for name in (*LEGACY, DUPLEX)}


def report(panels, folds):
    if set(panels) not in (set(REFERENCE), set(REFERENCE) | {'novel'}):
        raise ValueError('Missing cohort')
    novel = None
    if 'novel' in panels:
        import rc13_data
        novel = rc13_data.manifest()
    scores = {k: measures(rows, k, novel if k == 'novel' else None) for k, rows in panels.items()}
    digests = {}
    for group, folder in [('full', prior.CORE)] + [(f'fold{i}', folds / f'fold{i}') for i in range(4)]:
        digests[group] = {k: hashlib.sha256(v.encode()).hexdigest() for k, v in weights(folder).items()}
    if len({row[DUPLEX] for row in digests.values()}) != 5:
        raise ValueError('Missing distinct fold-specific duplex weights')
    return dict(weights_sha256_lf=digests, tolerance_ms=timed_replay.TOLERANCE_MS, panels=scores)


def run(model, streams, replacements=None, *, arms=ARMS, skip_zero=False):
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        sources = prior.weighted_sources(work, replacements or {})
        subprocess.run(['javac', '-encoding', 'utf8', '-d', work, *sources,
                        HERE / 'ResidenceReplay.java', HERE / 'AcousticReplay13.java'], check=True)
        path = work / 'stream.bin'
        if 'rc14' in arms or 'rc15' in arms:
            with (work/'scene.bin').open('wb') as scene:
                metadata = ring_replay.prepare(model, [streams], path, scene=scene)
        else:
            metadata = ring_replay.prepare(model, [streams], path)
        records = [(*r, {}) for r in metadata]
        for mode in MODES:
            traces = []
            for arm in arms:
                command = ['java', '-Xmx256m', '-cp', work, 'AcousticReplay13',
                           arm, mode, 'home32' if replacements else 'full']
                if arm in ('rc14', 'rc15'):
                    command.append(work/'scene.bin')
                if skip_zero:
                    command.append('--skip-zero')
                with path.open('rb') as src:
                    traces.append(subprocess.check_output(command, stdin=src).splitlines())
            for row, old, new in zip(records, *traces, strict=True):
                row[5][mode] = [json.loads(old), json.loads(new)]
        return records


def prepare_legacy(args):
    records = train_residence.sources()
    bags = train_residence.Bags(train_residence.views(records, args.downloads, args.model, args.room_cache))
    legacy = train_temporal.Clips(train_temporal.views(train_temporal.sources(), args.room_cache, args.home_cache))
    features = legacy.features()
    examples = list(train_impact_guard.examples(args.downloads, args.model, args.room_cache, args.home_cache))
    for i in range(4):
        folder = args.folds / f'fold{i}'
        folder.mkdir(exist_ok=True, parents=True)
        for name, text in zip(LEGACY, (temporal_folds.fit_fold(legacy, features, i),
                                       train_impact_guard.export(train_impact_guard.fit(examples, i)),
                                       train_residence.export(*train_residence.fit(bags, i))), strict=True):
            (folder / name).write_text(text, encoding='utf8', newline='\n')


def replay(args):
    d, model = args.downloads, args.model
    homes = [r for r in train_residence.sources() if r['author_group'].startswith('home/')]
    rooms = [room_audio.read_background(d, name) for name in room_audio.DEMAND]

    def clips(fold):
        for row in homes:
            if row['fold'] == fold:
                audio = room_audio.load_ogg(room_audio.source_file(d, row, False))[0]
                stream = room_audio.views(audio, row['id'], row['label'], rooms)
                for v, x in zip(temporal_folds.CONDITIONS, stream):
                    yield 'home32', row['id'], row['label'], v, x

    panels = {'home32': []}
    for fold in range(4):
        panels['home32'].extend(run(model, clips(fold), weights(args.folds / f'fold{fold}')))
    streams = {'history': contrast_replay.history(d), 'existing': contrast_replay.independent(d),
               'fs32': fs32_replay.prepare(d), 'home33': prior.home33(d),
               'mixed': residence_noise.challenge(d), 'fresh': residence_noise.challenge(d, True),
               'extra': residence_noise.extra(d)}
    if args.novel:
        import rc13_data
        streams['novel'] = rc13_data.challenge(d)
    for name, stream in streams.items():
        panels[name] = run(model, stream)
    return report(panels, args.folds)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ('downloads', 'model', 'folds'):
        cli.add_argument(key, type=Path)
    action = cli.add_subparsers(dest='action', required=True)
    legacy = action.add_parser('legacy', help='rebuild only the three RC12 fold-specific heads')
    legacy.add_argument('room_cache', type=Path)
    legacy.add_argument('home_cache', type=Path)
    check = action.add_parser('check')
    check.add_argument('output', type=Path)
    check.add_argument('--novel', action='store_true', help='also evaluate new holdout after freeze')
    args = cli.parse_args()
    if args.action == 'legacy':
        prepare_legacy(args)
    else:
        args.output.write_text(json.dumps(replay(args), sort_keys=True, indent=2) + '\n',
                               encoding='utf8', newline='\n')
