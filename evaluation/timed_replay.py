"""Time-anchored scores for padded RealDESED and FS29 traces.

Only annotated target intervals are scored. Adjacent ringing periods can describe
one visit. Report interval matches separately from the first request per file.
No interpolation of unobserved onsets, deliveries, or phone/watch latencies.
"""
from collections import Counter
import json
from pathlib import Path

if __package__:
    from .metrics import match_events
else:
    from metrics import match_events

HERE = Path(__file__).resolve().parent
PADDING_MS = 1000
TOLERANCE_MS = 2000


def references():
    """Times in the source files, without the replay's leading/trailing silence."""
    bells = json.loads((HERE / 'time30-test.json').read_text(encoding='utf8'))
    knocks = json.loads((HERE / 'fs29-sources.json').read_text(encoding='utf8'))
    spans = json.loads((HERE / 'fs29-intervals.json').read_text(encoding='utf8'))
    refs = {}
    for group, source in [('realdesed', bells), ('fs29', knocks)]:
        for row in source:
            label, key = row['label'], row['id']
            if label == 'control':
                continue  # Whole-clip controls are reported separately.
            if (group, key) in refs:
                raise ValueError('Duplicate timed source')
            refs[group, key] = (label, row['bell_ms'] if group == 'realdesed' else spans[key])
    return refs


def targets(label, intervals, samples, padding_ms=PADDING_MS, *, tail_ms=None):
    if tail_ms is None:
        tail_ms = padding_ms
    duration_ms = samples / 16
    previous = -1
    truth = []
    for start, end in intervals:
        if (type(start) is not int or type(end) is not int or not previous <= start < end
                or start < 0 or end * 16 > samples - 16 * (padding_ms + tail_ms) + 9):
            # Audio annotation times were rounded to ms, allow half a millisecond at EOF.
            raise ValueError('Invalid event interval')
        previous = end
        truth.append(dict(label=label, onset_s=(start + padding_ms) / 1000,
                          offset_s=(end + padding_ms) / 1000))
    if not truth or min(padding_ms, tail_ms) < 0 or duration_ms <= padding_ms + tail_ms:
        raise ValueError('Missing timed evidence')
    return truth


def score_trace(truth, samples, track):
    """An update can relabel a card but cannot create a new vibration."""
    times = [at for _, _, at in track]
    if times != sorted(times) or any(type(at) is not int or not 0 <= at * 16 <= samples for at in times):
        raise ValueError('Invalid action timestamps')
    events = [dict(label=kind, at_s=at/1000) for kind, update, at in track if not update]
    pairs, duplicates = match_events(truth, events, samples/16000, TOLERANCE_MS/1000)
    matched = {j: i for i, j in pairs}
    expected = truth[0]['label']
    counts = Counter(files=1, annotated_intervals=len(truth), requests=len(events),
                     matched_intervals=len(pairs), files_with_match=int(bool(pairs)),
                     duplicates=duplicates, silent=int(not events),
                     first_correct_label=int(bool(events) and events[0]['label'] == expected),
                     first_correct_in_time=int(0 in matched))
    misses = Counter()
    for i, event in enumerate(events):
        if i in matched:
            continue
        if event['at_s'] < truth[0]['onset_s']:
            reason = 'early'
        elif not any(t['onset_s'] <= event['at_s'] <= t['offset_s'] + TOLERANCE_MS / 1000
                     for t in truth):
            reason = 'after_or_between'
        elif event['label'] != expected:
            reason = 'competing_label'
        else:
            reason = 'duplicate'
        counts[reason] += 1
        misses[reason, event['label']] += 1
    return counts, set(matched.values()), misses


def compare(rows, refs=None, *, padding_ms=PADDING_MS, lead_samples=None):
    """Never offset a lost timed event or added off-window request with a new hit."""
    if refs is None:
        refs = references()
    groups, seen, changes = {}, set(), Counter()
    for group, key, label, _, samples, tracks in rows:
        source = group, key
        if label == 'control' and source not in refs:
            continue
        if source in seen or source not in refs or label != refs[source][0] or len(tracks) != 2:
            raise ValueError('Missing, repeated or mismatched timed source')
        seen.add(source)
        if lead_samples is not None and type(lead_samples.get(source)) is not int:
            raise ValueError('Missing or invalid sample offset')
        lead = padding_ms if lead_samples is None else lead_samples[source] / 16
        truth = targets(label, refs[source][1], samples, lead, tail_ms=padding_ms)
        old, new = (score_trace(truth, samples, trace) for trace in tracks)
        stats = groups.setdefault(group + '/' + label, {'before': Counter(), 'after': Counter()})
        stats['before'].update(old[0])
        stats['after'].update(new[0])
        if old[1] - new[1]:
            changes['lost_interval'] += len(old[1] - new[1])
        if old[0]['first_correct_in_time'] > new[0]['first_correct_in_time']:
            changes['lost_first'] += 1
        for (reason, _), count in (new[2] - old[2]).items():
            changes['added_' + reason] += count
    if not seen or seen != set(refs) or (lead_samples is not None and seen != set(lead_samples)):
        raise ValueError('Incomplete timed cohort')
    if lead_samples is not None:
        return dict(by_source=groups, tolerance_ms=TOLERANCE_MS, tail_ms=padding_ms,
                    lead_samples=[min(lead_samples.values()), max(lead_samples.values())],
                    regressions=dict(changes), passed=not changes)
    return dict(by_source=groups, tolerance_ms=TOLERANCE_MS, padding_ms=padding_ms,
                regressions=dict(changes), passed=not changes)
