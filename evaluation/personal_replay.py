"""Paired 2.0 phone-policy test of a three-example household knock profile.

Use --cache with the local .bin/.json pair from home_replay.prepare, or provide
--downloads DIR --model MODEL to create the same pair in a temporary directory.
"""
import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'


def labels_summary(label, emitted):
    return Counter(clips=1, hits=int(label in emitted), first_correct=int(emitted[:1] == [label]),
                   missed=int(not emitted), mislabel=int(any(k != label for k in emitted)),
                   notifications=len(emitted))


def evaluate(cache):
    tracks = json.loads(cache.with_suffix('.json').read_text(encoding='utf-8'))
    clean = sorted((key, i) for i, (group, key, label, condition, _) in enumerate(tracks)
                   if (group, label, condition) == ('york', 'knock', 'clean'))
    if len(clean) != 500 or len({key for key, _ in clean}) != 500:
        raise ValueError('Expected 500 distinct York source recordings')
    enrollment = dict(clean[:3])
    with tempfile.TemporaryDirectory() as output:
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', output, *CORE.glob('*.java'),
                        HERE / 'PersonalReplay.java'], check=True)
        result = subprocess.check_output(['java', '-cp', output, 'PersonalReplay', cache,
                                          str(len(tracks)), *map(str, enrollment.values())], text=True)
    rows = list(map(json.loads, result.splitlines()))
    attempts = []
    for index, at, peak, status in rows[:3]:
        key = tracks[index][1]
        if enrollment[key] != index:
            raise ValueError('Wrong enrollment track')
        attempts.append(dict(source=key, peak_support=peak, window_end_ms=at, result=status))

    # Verify the control against the complete 2.0 run before excluding support IDs from both arms.
    control = defaultdict(Counter)
    excluded = Counter()
    groups = defaultdict(Counter)
    for track, (size, matches, before, after) in zip(tracks, rows[4:], strict=True):
        group, key, label, condition, samples = track
        if size != samples:
            raise ValueError('Mismatched audio length: ' + key)
        name = f'{group}/{condition}/{label}'
        control[name].update(labels_summary(label, before))
        if group == 'york' and key in enrollment:
            excluded[condition] += 1
            continue
        row = groups[name]
        row.update(clips=1, matched_clips=int(matches > 0), matched_windows=matches,
                   baseline_hits=int(label in before), learned_hits=int(label in after),
                   recovered=int(label in after and label not in before),
                   lost=int(label in before and label not in after),
                   baseline_wrong=int(any(k != label for k in before)),
                   learned_wrong=int(any(k != label for k in after)),
                   new_false_knocks=int(label != 'knock' and 'knock' in after and 'knock' not in before),
                   changed_notifications=int(before != after))
        if group == 'background':
            row['seconds'] += samples / 16000
    if excluded != {'clean': 3, '10dB': 3, '0dB': 3}:
        raise ValueError('Enrollment sources must be excluded at every noise level')
    reference = json.loads((HERE / 'home-results.json').read_text(encoding='utf-8'))
    if control.keys() != reference.keys():
        raise ValueError('Track groups differ from home-results.json')
    for name, measures in control.items():
        for metric, value in measures.items():
            if value != reference[name]['2.0'][metric]:
                raise ValueError(f'Control mismatch: {name}/{metric}')
    return dict(enrollment=attempts, saved=rows[3], excluded=excluded, groups=groups)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument('--cache', type=Path)
    source.add_argument('--downloads', type=Path)
    parser.add_argument('--model', type=Path)
    args = parser.parse_args()
    if args.cache:
        report = evaluate(args.cache)
    else:
        if not args.model:
            parser.error('--downloads requires --model')
        from home_replay import prepare
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'tracks.bin'
            prepare(args.downloads, args.model, path, fetch=False)
            report = evaluate(path)
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf-8')
