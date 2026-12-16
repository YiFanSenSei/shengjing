"""One four-second doorbell reference and one held-out check on the melody replay cohorts.

Uses the established household splits; these are regression conditions, not prospective
accuracy measurements. Model fitting and parameter selection never run in this script.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

if __package__:
    from . import melody_replay as melody
else:
    import melody_replay as melody

HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'
# Existing local cache names. Each panel remains separate even if sources overlap.
PANELS = {'rc11-audio/fs29': 160, 'rc11-audio/fs32': 27, 'rc11-audio/home32': 114,
          'rc11-audio/home33': 106, 'rc12-z/fresh': 72, 'rc12-z/noise': 212}


def build_extra(cache, downloads, model):
    import contrast_replay
    import fs32_replay
    import impact_guard_replay
    import residence_noise
    import temporal_replay
    streams = (contrast_replay.independent(downloads), fs32_replay.prepare(downloads),
               temporal_replay.home32(downloads, temporal_replay.home32_sources()),
               impact_guard_replay.home33(downloads), residence_noise.challenge(downloads, True),
               residence_noise.challenge(downloads))
    for name, stream in zip(PANELS, streams, strict=True):
        prefix = cache / name
        prefix.parent.mkdir(parents=True, exist_ok=True)
        rows = melody.prepare(model, [stream], prefix.with_suffix('.bin'))
        prefix.with_suffix('.json').write_text(json.dumps(rows), encoding='utf8')


def first(actions):
    return next((kind for kind, update, _ in actions if not update), None)


def summarize(profiles, queries, results):
    result = iter(results)
    report = dict(enrollment=Counter(), positives=defaultdict(Counter), negatives=defaultdict(Counter),
                  negative_changes=[], groups={})
    for key, info in profiles.items():
        draft, passed, regular, motif = next(result)
        if passed and not draft:
            raise ValueError('Verified without a reference')
        report['enrollment'].update(groups=1, draft=draft, quick=passed, ordinary=regular, melody=motif)
        report['groups'][key] = dict(group=info['group'], quick=passed, regular=regular, melody=motif,
                                     totals=Counter())

    tracks = Counter()
    for (panel, row), (n, generic, *trial) in zip(queries, result, strict=True):
        source, key, label, view, length = row
        if length is not None and n != length:
            raise ValueError('Mismatched query duration')
        if label != 'doorbell':
            tracks[panel] += 1
        for home, (hit, base, quick, both) in zip(profiles, trial, strict=True):
            saved = report['groups'][home]['quick']
            if hit and not saved or not hit and (generic != quick or base != both):
                raise ValueError('Unmatched profile changed behavior')
            if label == 'doorbell':
                # No claim that other recordings are distinct physical doorbells.
                if panel != 'lessons' or source != home:
                    continue
                old, new = first(generic), first(quick)
                values = dict(trials=1, matched=hit, generic=old == label, quick=new == label,
                              legacy=first(base) == label, combined=first(both) == label,
                              gained=old != label and new == label, lost=old == label and new != label)
                values = {name: int(count) for name, count in values.items()}
                group = report['groups'][home]
                group['totals'].update(values)
                for name in ('all', group['group']):
                    report['positives'][name].update(values)
            elif saved:
                if label not in ('control', 'alarm', 'knock'):
                    raise ValueError('Unknown label')
                changed = generic != quick or base != both
                for name in (panel, panel + '/' + label, 'all'):
                    report['negatives'][name].update(pairs=1, matches=hit, changed=changed)
                if changed:
                    report['negative_changes'].append(dict(home=home, panel=panel, query=key, view=view,
                                                           label=label, before=generic, after=quick,
                                                           legacy=base, combined=both))
    for panel, count in tracks.items():
        if report['negatives'][panel]['pairs'] != count * report['enrollment']['quick']:
            raise ValueError('Incomplete negative matrix')
    if report['positives']['all']['trials'] != 106 or tracks['lessons'] != 408:
        raise ValueError('Historical cohorts changed')
    report['negative_conditions'] = tracks
    return report


def evaluate(cache, work, batches, profiles, extra):
    binary = work / 'events.bin'
    melody.merge(cache, batches, binary)
    binaries = [binary]
    queries = [('lessons', row) for _, test in batches.values() for row in test]
    if extra:
        for name, expected in PANELS.items():
            rows = melody.read((cache / name).with_suffix('.json'))
            if len(rows) != expected:
                raise ValueError('Wrong number of conditions in ' + name)
            binaries.append((cache / name).with_suffix('.bin'))
            queries.extend((name.split('/')[-1], row) for row in rows)
    subprocess.run(['javac', '-encoding', 'UTF-8', '-d', work, *CORE.glob('*.java'),
                    HERE / 'QuickBellReplay.java'], check=True)
    command = ['java', '-Xmx512m', '-cp', work, 'QuickBellReplay', str(len(profiles)), *binaries]
    lines = subprocess.check_output(command).splitlines()
    report = summarize(profiles, queries, map(json.loads, lines))
    report['detector'] = 'rc12'
    report['input_sha256'] = {}
    for path in binaries:
        with path.open('rb') as source:
            report['input_sha256'][path.stem] = hashlib.file_digest(source, 'sha256').hexdigest()
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--cache-root', type=Path)
    mode.add_argument('--downloads', type=Path)
    parser.add_argument('--model', type=Path)
    parser.add_argument('--extra-negatives', action='store_true')
    args = parser.parse_args()
    if bool(args.model) != bool(args.downloads):
        parser.error('Pass --model and --downloads together to regenerate features')
    batches, profiles, _ = melody.plan(melody.BATCHES + (melody.EXTRA,))
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        cache = args.cache_root or work
        if args.downloads:
            melody.build(args.downloads, args.model, cache, batches)
            if args.extra_negatives:
                build_extra(cache, args.downloads, args.model)
        report = evaluate(cache, work, batches, profiles, args.extra_negatives)
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf8')
    print(report['enrollment'], report['positives']['all'], report['negatives']['all'])


if __name__ == '__main__':
    main()
