"""One four-second doorbell reference and a separate selection trial on the melody replay cohorts.

Uses the established household splits; these are regression conditions, not prospective
accuracy measurements. Model fitting and parameter selection never run in this script.
"""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import struct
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


def position_shift(binary, batches, profiles, model):
    """Stress only the second enrollment and later bell queries. The source cache stays intact."""
    import numpy as np
    melody.audio_tools()  # Enable the same command-line sibling imports as melody.prepare.
    from ring_replay import frame_extractor
    frames = frame_extractor(model)
    rows = [row for phase in (0, 1) for pair in batches.values() for row in pair[phase]]
    with binary.open('r+b') as stream:
        for index, (home, _, label, _, expected) in enumerate(rows):
            n, = struct.unpack('>i', stream.read(4))
            if n < 16000 or expected is not None and expected != n:
                raise ValueError('Mismatched replay record')
            offset = stream.tell()
            end = offset + 4 * (n + melody.FRAME_FLOATS * (n // 4000 - 3))
            trial = label == 'enroll' and index % 3 == 1
            if not trial and not (label == 'doorbell' and home in profiles):
                stream.seek(end)
                continue
            # Two deterministic, different sets of reflection delays at 16 kHz.
            # They are perturbations, not measurements of real room responses.
            taps = ((117, .18), (373, -.09)) if trial else ((204, -.17), (511, .11), (933, .06))
            x = np.frombuffer(stream.read(4*n), dtype='>f4').astype(np.float32)
            audio = x * (.50 if trial else .32)
            for delay, scale in taps:
                audio[delay:] += scale * x[:-delay]
            stream.seek(offset)
            stream.write(audio.astype('>f4').tobytes())
            for raw, embedding, cues in frames(audio):
                stream.write(np.concatenate((raw, embedding, cues)).astype('>f4').tobytes())
            if stream.tell() != end:
                raise ValueError('Unexpected number of YAMNet windows')
        if stream.read(5) != struct.pack('>i', -1):
            raise ValueError('Unexpected extra records')


def evaluate(cache, work, batches, profiles, extra, adaptive=False, retry=False, shift_model=None):
    binary = work / 'events.bin'
    melody.merge(cache, batches, binary)
    if shift_model:
        position_shift(binary, batches, profiles, shift_model)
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
    flags = ['-Dquick.adaptive=true'] if adaptive else []
    if retry:
        flags.append('-Dquick.retry=true')
    command = ['java', '-Xmx512m', *flags, '-cp', work, 'QuickBellReplay', str(len(profiles)), *binaries]
    lines = subprocess.check_output(command).splitlines()
    report = summarize(profiles, queries, map(json.loads, lines))
    report['detector'] = 'rc12'
    if adaptive or retry:
        report['enrollment_method'] = 'rc14' if adaptive else 'rc13'
        report['retry_once_if_needed'] = retry
    if shift_model:
        report['position_shift'] = 'simulated-v1'
    report['input_sha256'] = {}
    for path in binaries:
        with path.open('rb') as source:
            report['input_sha256'][path.stem] = hashlib.file_digest(source, 'sha256').hexdigest()
    return report


def compare(folder):
    """Compact paired report for the public repo, with one common input hash per condition."""
    result = {}
    for condition in ('standard', 'retry', 'shift'):
        row = result[condition] = {}
        for method in ('rc13', 'rc14'):
            report = melody.read(folder / f'{condition}-{method}.json')
            if (report['detector'] != 'rc12' or report.get('enrollment_method', 'rc13') != method
                    or report.get('retry_once_if_needed', False) != (condition == 'retry')
                    or report.get('position_shift') != ('simulated-v1' if condition == 'shift' else None)):
                raise ValueError('Incorrect report type')
            groups = report['groups']
            enrollment = report['enrollment']
            positive = report['positives']['all']
            negative = report['negatives']['all']
            total = sum(report['negative_conditions'].values())
            if (total != 886 or len(groups) != 24 or positive['trials'] != 106
                    or enrollment['quick'] != sum(g['quick'] for g in groups.values())
                    or negative['pairs'] != total * enrollment['quick']):
                raise ValueError('Incomplete household comparison')
            row[method] = dict(enrollment=enrollment, positives=positive, negatives=negative)
            if method == 'rc13':
                before = groups
                row['input_sha256'] = report['input_sha256']
                row['negative_conditions'] = report['negative_conditions']
                continue
            if (row['input_sha256'] != report['input_sha256'] or before.keys() != groups.keys()
                    or row['negative_conditions'] != report['negative_conditions']):
                raise ValueError('Unpaired inputs')
            changes = row['changed_groups'] = {}
            for key, old in before.items():
                new = groups[key]
                if old == new:
                    continue
                if (any(old[m] != new[m] for m in ('regular', 'melody', 'group')) or
                        any(old['totals'][m] != new['totals'][m] for m in ('generic', 'legacy', 'trials'))):
                    raise ValueError('Baseline changed')
                changes[key] = dict(enrolled=[old['quick'], new['quick']], trials=old['totals']['trials'],
                                    **{m: [old['totals'][m], new['totals'][m]]
                                       for m in ('matched', 'quick', 'combined')})
    if result['standard']['input_sha256'] != result['retry']['input_sha256']:
        raise ValueError('Retry must use the same recordings')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--cache-root', type=Path)
    mode.add_argument('--downloads', type=Path)
    mode.add_argument('--compare', type=Path, help='Folder with six paired reports')
    parser.add_argument('--model', type=Path)
    parser.add_argument('--extra-negatives', action='store_true')
    parser.add_argument('--adaptive', action='store_true', help='Use the RC14 ranked alternatives')
    parser.add_argument('--retry', action='store_true', help='Only use a third press when the first two failed')
    parser.add_argument('--position-shift', action='store_true', help='Apply deterministic echoes, requires --model')
    args = parser.parse_args()
    if args.compare:
        if args.model or args.position_shift or args.retry or args.extra_negatives or args.adaptive:
            parser.error('Comparison reads completed reports only')
        report = compare(args.compare)
        args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf8')
        return
    if bool(args.model) != bool(args.downloads or args.position_shift):
        parser.error('Pass --model to regenerate features or run the position stress test')
    if args.position_shift and args.retry:
        parser.error('Position stress test requires the same two presses for every policy')
    batches, profiles, _ = melody.plan(melody.BATCHES + (melody.EXTRA,))
    with tempfile.TemporaryDirectory() as folder:
        work = Path(folder)
        cache = args.cache_root or work
        if args.downloads:
            melody.build(args.downloads, args.model, cache, batches)
            if args.extra_negatives:
                build_extra(cache, args.downloads, args.model)
        report = evaluate(cache, work, batches, profiles, args.extra_negatives, args.adaptive, args.retry,
                          args.model if args.position_shift else None)
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True) + '\n', encoding='utf8')
    print(report['enrollment'], report['positives']['all'], report['negatives']['all'])


if __name__ == '__main__':
    main()
