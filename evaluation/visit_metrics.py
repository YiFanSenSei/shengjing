"""Count visits and interruptions in an independently annotated knock trial."""
import math
from bisect import bisect_right
from collections import Counter


def bout_at(bouts, starts, at):
    # Allow two seconds after the bout, capped by the next independent annotation.
    index = bisect_right(starts, at) - 1
    if index >= 0 and at <= bouts[index]['offset_s'] + 2:
        return index
    return None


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
        index = bout_at(bouts, starts, at)
        if index is None:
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


def visit_decisions(bouts, trace):
    """Summarize emitted KNOCK decisions over each arrival and its repeats."""
    starts = [bout['onset_s'] for bout in bouts]
    visits, owners = [], []
    for bout in bouts:
        if bout['role'] == 'arrival':
            visits.append({'peak': None, 'reasons': Counter()})
        owners.append(len(visits)-1)
    for millis, score, reason in trace:
        index = bout_at(bouts, starts, int(millis)/1000)
        if index is None or bouts[index]['role'] == 'distractor':
            continue
        visit = visits[owners[index]]
        peak = visit['peak']
        value = float(score)
        visit['peak'] = value if peak is None else max(peak, value)
        visit['reasons'][reason] += 1
    for visit in visits:
        reasons = set(visit['reasons'])
        if reasons & {'new_event', 'temporal_event', 'impact_pair'}:
            outcome = 'hit'
        elif reasons == {'below_threshold'}:
            outcome = 'below_threshold'
        elif 'cooldown' in reasons and reasons <= {'below_threshold', 'cooldown', 'same_event'}:
            outcome = 'cooldown'
        elif 'same_event' in reasons and reasons <= {'below_threshold', 'same_event'}:
            outcome = 'same_event'
        else:
            outcome = 'unresolved'
        visit['outcome'] = outcome
    return visits
