"""Compare RC8 with temporal recovery on exactly the same Java replay.

The historical panels are regression sets. The separate home32 holdout must
only be run after freezing the candidate. No local household profile or network.
"""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import tempfile

import numpy as np

import contrast_replay
import ring_replay
import room_audio
import time30_fetch
import timed_replay


def authors(rows):
    # CC0 is a license, not an author's name. Its provenance can be checked
    # for duplicate IDs/bytes, but not for uncredited author or room overlap.
    return {re.sub(r'[\W_]+', '', r.get('author', '').casefold()) for r in rows
            if r.get('author') and r.get('author') != 'RealDESED (CC0)'}


def separate(held, existing):
    def values(rows, field):
        return {r[field] for r in rows if r.get(field)}

    if not held or any(len(values(held, field)) != len(held) for field in ('id', 'sha256', 'group')):
        raise ValueError('Empty or duplicate home32 cohort')
    for field in ('id', 'sha256', 'group'):
        if values(held, field) & values(existing, field):
            raise ValueError('Overlapping home32 ' + field)
    if authors(held) & authors(existing):
        raise ValueError('Overlapping credited author')


def development():
    rows = time30_fetch.manifest('home32-dev')
    separate(rows, room_audio.records() + time30_fetch.manifest('train')
             + time30_fetch.manifest('test') + time30_fetch.manifest('extra'))
    if len(rows) != 126:
        raise ValueError('Incomplete home32 development list')
    return rows


def home32_sources():
    rows = time30_fetch.manifest('home32-holdout')
    separate(rows, development() + room_audio.records() + time30_fetch.manifest('train')
             + time30_fetch.manifest('test') + time30_fetch.manifest('extra'))
    if len(rows) != 114:
        raise ValueError('Incomplete home32 holdout')
    return rows


def home32(downloads, sources):
    for row in sources:
        if row['role'] != 'holdout':
            raise ValueError('Refusing development sources in the holdout replay')
        audio = ring_replay.load_ogg(ring_replay.source_file(downloads, row, False))[0]
        yield 'home32', row['id'], row['label'], 'clean', np.pad(audio, (16000, 16000))


def conditioned(rows):
    """First requests and alarms by noise level, excluding updates."""
    stats = {}
    for _, _, label, condition, _, tracks in rows:
        if label != 'doorbell':
            continue
        info = stats.setdefault(condition, {'before': Counter(), 'after': Counter()})
        for key, trace in zip(('before', 'after'), tracks, strict=True):
            requests = [kind for kind, update, _ in trace if not update]
            info[key].update(clips=1, correct=int(requests[:1] == [label]),
                             silent=int(not requests), alarm=int('alarm' in requests))
    return stats


def details(rows):
    """Count files and requests separately. Updates never count as new requests."""
    counts, shifts = {}, Counter()
    for group, _, label, condition, _, tracks in rows:
        if group == 'paired':
            start = (1 + int(condition))*1000
            condition = f'paired_{condition}s'
        else:
            start = 0
        item = counts.setdefault(label, {}).setdefault(condition, {
            'before': Counter(), 'after': Counter(), 'earlier_ms': Counter()})
        first = []
        for key, track in zip(('before', 'after'), tracks, strict=True):
            events = [(kind, ms) for kind, update, ms in track if not update and ms >= start]
            head, when = events[0] if events else ('silent', None)
            item[key].update(clips=1, requests=len(events), first_correct=int(head == label))
            item[key]['first_' + head] += 1
            first.append((head, when))
            if label == 'doorbell':
                alarm = sum(kind == 'alarm' for kind, _ in events)
                item[key].update(files_with_alarm=int(alarm > 0), alarm_requests=alarm,
                                 alarm_only_after_first=int(alarm > 0 and head != 'alarm'),
                                 later_alarm_requests=alarm - int(head == 'alarm'))
        if (first[0][0] == first[1][0] == label == 'doorbell' and first[1][1] < first[0][1]):
            delta = str(first[0][1] - first[1][1])
            item['earlier_ms'][delta] += 1
            shifts[delta] += 1
    return counts, shifts


def weight_summary():
    source = ring_replay.ROOT / 'agent/engine/src/main/java/org/shengjing/core/TemporalWeights.java'
    code = source.read_text(encoding='utf8')
    arrays = re.findall(r'=\s*\{([\d,\s-]+)\};', code)
    sizes = [len(re.findall(r'-?\d+', array)) for array in arrays]
    if sizes != [128*12, 12, 12, 1] * 2:
        raise ValueError('Unexpected verifier architecture')
    return dict(coefficients=sum(sizes), input_width=128, hidden_width=12, heads=2,
                weights_java_sha256_lf=hashlib.sha256(code.encode('utf8')).hexdigest())


def summarize(rows, name, sources=None):
    report = contrast_replay.summarize_recovery(rows)
    report['first_by_condition'] = conditioned(rows)
    if name in ('history', 'independent'):
        report['by_label_condition'], report['earlier_ms'] = details(rows)
        report['verifier'] = weight_summary()
        if 'doorbell' in report['by_label_condition']:
            by_condition = report['by_label_condition']['doorbell']
            for key in ('before', 'after'):
                totals = Counter()
                for stats in by_condition.values():
                    totals.update(stats[key])
                report['by_label']['doorbell'][key].update({
                    field: totals[field] for field in (
                        'first_silent', 'first_doorbell', 'first_alarm', 'first_knock', 'first_uncertain_ring',
                        'alarm_only_after_first', 'later_alarm_requests', 'alarm_requests')})
                aggregate = report['by_label']['doorbell'][key]
                if (aggregate['clips'] != totals['clips'] or aggregate['first_correct'] != totals['first_doorbell']
                        or aggregate['alarm_request'] != totals['files_with_alarm']
                        or aggregate['notified'] + totals['first_silent'] != aggregate['clips']):
                    raise ValueError('Mismatched doorbell subtotals')
    if name == 'history':
        controls = [r for r in rows if r[2] == 'control']
        background = [r for r in controls if r[0] == 'background']
        report['background'] = dict(tracks=len(background), samples=sum(r[4] for r in background), rate=16000)
        report['control_first'] = {}
        for side, key in enumerate(('before', 'after')):
            report['control_first'][key] = Counter(
                next((kind for kind, update, _ in r[-1][side] if not update), 'silent') for r in controls)
            report['background'][key + '_requests'] = sum(
                not update for r in background for _, update, _ in r[-1][side])
        return report
    refs = None
    if name == 'home32':
        refs = {('home32', r['id']): (r['label'], r['intervals_ms'])
                for r in sources if r['label'] != 'control'}
        subgroups = {r['id']: r['subgroup'] for r in sources}
        if len(rows) != len(subgroups) or {r[1] for r in rows} != set(subgroups):
            raise ValueError('Mismatched home32 streams')
        report['control_by_subgroup'] = {
            group: contrast_replay.summarize([r for r in rows if subgroups[r[1]] == group])['by_label']['control']
            for group in ('call', 'oven', 'clatter')
        }
    report['timed'] = timed_replay.compare(rows, refs)
    report['passed'] &= report['timed']['passed']
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--set', choices=('history', 'independent', 'both', 'home32'), default='both')
    parser.add_argument('--first', action='store_true', help='Replay the rejected first RC9 verifier')
    args = parser.parse_args()
    results = {}
    sets = [('history', contrast_replay.history, 4879), ('independent', contrast_replay.independent, 160)]
    sources = None
    if args.set == 'home32':
        sources = home32_sources()
        sets = [('home32', lambda folder: home32(folder, sources), len(sources))]
    for name, streams, expected in sets:
        if args.set not in (name, 'both'):
            continue
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'audio.bin'
            tracks = ring_replay.prepare(args.model, [streams(args.downloads)], path)
            if len(tracks) != expected:
                raise ValueError(f'Expected {expected} tracks for {name}, found {len(tracks)}')
            rows = ring_replay.run(path, tracks, temporal=True, first=args.first)
        results[name] = summarize(rows, name, sources)
    args.output.write_text(json.dumps(results, indent=2, sort_keys=True) + '\n', encoding='utf8')
    if not all(r['passed'] for r in results.values()):
        raise SystemExit('Unexpected notification change. Inspect the report.')
