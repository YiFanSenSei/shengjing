"""Count visits and interruptions in an independently annotated knock trial."""
import math
from bisect import bisect_right


def visit_counts(bouts, knock_times, duration_s):
    """A repeat belongs to the most recent arrival. Each visit earns at most one hit."""
    counts = dict(visits=0, first_bout_hits=0, recovered_on_repeat=0, missed_visits=0,
                  duplicate_alerts=0, distractor_alerts=0, background_alerts=0)
    if not math.isfinite(duration_s) or duration_s <= 0:
        raise ValueError('Invalid visit trial duration')
    starts, owners = [], []
    previous_end = None
    for bout in bouts:
        role, start, end = bout['role'], bout['onset_s'], bout['offset_s']
        if not (0 <= start <= end <= duration_s):
            raise ValueError('Visit interval outside the session')
        if starts and (start <= starts[-1] or start < previous_end):
            raise ValueError('Visit annotations must be sequential and non-overlapping')
        if role == 'arrival':
            counts['visits'] += 1
        elif role == 'repeat' and counts['visits'] == 0:
            raise ValueError('A repeat requires an earlier arrival')
        elif role not in ('repeat', 'distractor'):
            raise ValueError('Unknown visit annotation')
        starts.append(start)
        previous_end = end
        owners.append(counts['visits'])

    seen = set()
    for at in sorted(knock_times):
        if not 0 <= at <= duration_s:
            raise ValueError('Knock outside the session')
        # Allow two seconds after the bout, capped by the next independent annotation.
        index = bisect_right(starts, at) - 1
        if index < 0 or at > bouts[index]['offset_s'] + 2:
            counts['background_alerts'] += 1
        elif bouts[index]['role'] == 'distractor':
            counts['distractor_alerts'] += 1
        elif owners[index] in seen:
            counts['duplicate_alerts'] += 1
        else:
            seen.add(owners[index])
            key = 'first_bout_hits' if bouts[index]['role'] == 'arrival' else 'recovered_on_repeat'
            counts[key] += 1
    counts['missed_visits'] = counts['visits'] - len(seen)
    return counts
