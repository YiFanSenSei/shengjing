"""Paired replay of the tail review. No household profiles, network access or audio export."""
import argparse
from collections import Counter
import json
from pathlib import Path
import tempfile

import numpy as np

import fs29_replay
from ring_guard import compare_tracks, regression_free
import ring_replay as replay
import room_audio
import time30_fetch


def independent(downloads):
    training = room_audio.records()
    used_ids = {r['id'].removeprefix('fs-') for r in training}
    hashes = {r['sha256'] for r in training}
    authors = {r.get('author', '').strip().casefold() for r in training}
    for group, rows in [('realdesed', time30_fetch.manifest('test')), ('fs29', fs29_replay.manifest()[0])]:
        for row in rows:
            key = row['id'].removeprefix('fs-')
            if (key in used_ids or row['sha256'] in hashes
                    or row['author'].strip().casefold() in authors):
                raise ValueError('Overlapping evaluation recording: ' + key)
            used_ids.add(key)
            hashes.add(row['sha256'])
            audio = replay.load_ogg(replay.source_file(downloads, row, False))[0]
            yield group, row['id'], row['label'], 'clean', np.pad(audio, (16000, 16000))


def history(downloads):
    yield from replay.development(downloads, False)
    yield from replay.esc(downloads)
    for version in (21, 22, 24, 25, 26, 27, 28):
        yield from replay.blind(downloads, False, 'holdout' + str(version))


def summarize(rows):
    changes = compare_tracks(rows)
    groups, safeguards = {}, Counter()
    changed = set()
    for group, key, label, condition, _, (before, after) in rows:
        start = 1000 * (1 + int(condition)) if group == 'paired' else 0
        stats = groups.setdefault(label, {'before': Counter(), 'after': Counter()})
        if before != after:
            stats['changed'] = stats.get('changed', 0) + 1
            changed.add((group, key))
            if label in ('knock', 'alarm'):
                safeguards['changed_knock_or_alarm'] += 1
        if len([a for a in after if not a[1]]) > len([a for a in before if not a[1]]):
            safeguards['extra_requests'] += 1
        if before and (not after or before[0][2] != after[0][2]):
            safeguards['lost_or_shifted_first_notice'] += 1
        if label == 'doorbell' and any(a[0] == label for a in before):
            if not any(a[0] == label for a in after):
                safeguards['lost_bell_including_updates'] += 1
        for side, track in [('before', before), ('after', after)]:
            events = [event for event in track if event[2] >= start]
            notices = [kind for kind, update, _ in events if not update]
            kinds = {kind for kind, _, _ in events}
            stats[side].update(clips=1, requests=len(notices), notified=int(bool(notices)),
                               first_correct=int(notices[:1] == [label]),
                               alarm_request=int('alarm' in notices),
                               doorbell_request=int('doorbell' in notices),
                               alarm=int('alarm' in kinds), doorbell=int('doorbell' in kinds),
                               knock=int('knock' in kinds), uncertain=int('uncertain_ring' in kinds))
    return dict(clips=len(rows), changed_sources=len(changed), by_label=groups,
                changes=changes, regressions=dict(safeguards),
                passed=bool(rows) and not safeguards and regression_free(changes))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--set', choices=('history', 'independent', 'both'), default='both')
    args = parser.parse_args()
    report = {}
    for name, streams, expected in [('history', history, 4879), ('independent', independent, 160)]:
        if args.set not in (name, 'both'):
            continue
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'audio.bin'
            tracks = replay.prepare(args.model, [streams(args.downloads)], path)
            if len(tracks) != expected:
                raise ValueError(f'Expected {expected} tracks for {name}, found {len(tracks)}')
            report[name] = summarize(replay.run(path, tracks, contrast=True))
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf8')
    if not all(r['passed'] for r in report.values()):
        raise SystemExit('Unexpected notification change. Inspect the report.')
