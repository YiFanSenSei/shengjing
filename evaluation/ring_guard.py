"""Compare alert sequences before aggregation to catch offsetting errors."""
from collections import Counter


def compare_tracks(records):
    """Count clips with each change. A paired alarm starts after its doorbell."""
    changes = Counter()
    for group, _, label, condition, _, (before, after) in records:
        start = 1000 * (1 + int(condition)) if group == 'paired' else 0
        def events(track, include_updates=False):
            return [kind for kind, update, time in track if time >= start and
                    (include_updates or not update)]
        old, new = events(before), events(after)
        if label in ('doorbell', 'alarm', 'knock'):
            if old[:1] == [label] and new[:1] != [label]:
                changes['lost_first_correct'] += 1
            if new[:1] == [label] and not old:
                changes['recovered_' + label] += 1
        elif len(new) > len(old):
            changes['extra_control_alert'] += 1
        for kind in ('alarm', 'doorbell', 'knock'):
            if kind == label:
                continue
            # An extra vibration is a regression even if an existing history
            # update already showed the wrong kind without vibrating.
            if new.count(kind) > old.count(kind) or (
                    events(after, True).count(kind) > events(before, True).count(kind)):
                changes['extra_' + label + '_as_' + kind] += 1
    return dict(changes)


def regression_free(changes):
    return not any(n > 0 and key.startswith(('lost_', 'extra_')) for key, n in changes.items())
