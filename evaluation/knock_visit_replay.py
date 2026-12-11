"""Replay scripted visits using ESC-50 knocks, distractors and continuous DEMAND backgrounds."""
import argparse
from collections import Counter
import csv
import io
import json
from pathlib import Path
import tempfile
import zipfile

import numpy as np
from audio_baseline import DEMAND, ESC_SHA, MODEL_SHA, digest, read_audio
from continuous_background import compile_policy, load_model, read_background, replay_lines, replay_scores
from visit_metrics import visit_counts, visit_decisions

RATE = 16000
ROUND_S = 74


def render_round(background, sources, index):
    keys = sources['door_wood_knock']
    first = keys[2 * index]
    plan = [(5, 'arrival', first), (13, 'repeat', first),
            (23, 'distractor', sources['keyboard_typing'][index]),
            (34, 'arrival', keys[2 * index + 1]),
            (48, 'distractor', sources['mouse_click'][index]),
            (66, 'arrival', keys[(2 * index + 2) % len(keys)])]
    mixed = background.copy()
    inserts = np.zeros_like(background)
    bouts = []
    for start, role, (name, signal) in plan:
        pos = start * RATE
        segment = mixed[pos:pos+len(signal)]
        noise_norm = np.linalg.norm(segment.astype(float))
        signal_norm = np.linalg.norm(signal.astype(float))
        if len(segment) != len(signal) or min(noise_norm, signal_norm) == 0:
            raise ValueError('Cannot mix silence or a truncated clip')
        scaled = signal * (noise_norm / signal_norm * 10**0.5)
        inserts[pos:pos+len(signal)] = scaled
        segment += scaled
        bouts.append(dict(role=role, onset_s=start, offset_s=start+len(signal)/RATE, clip=name))
    divisor = max(1., float(np.abs(mixed).max())/.999)
    return {'mixed': mixed/divisor, 'inserts_only': inserts/divisor,
            'background_only': background/divisor}, bouts


def mix_round(background, sources, index):
    signals, bouts = render_round(background, sources, index)
    return signals['mixed'], bouts


def load_clips(downloads, fold=5):
    archive_path = downloads / 'ESC-50-33c8ce9.zip'
    if digest(archive_path) != ESC_SHA:
        raise ValueError('Unexpected ESC-50 archive')
    with zipfile.ZipFile(archive_path) as archive:
        meta = next(name for name in archive.namelist() if name.endswith('/meta/esc50.csv'))
        base = meta.removesuffix('meta/esc50.csv')
        records = list(csv.DictReader(io.StringIO(archive.read(meta).decode())))
        sources = {}
        for category, wanted in [('door_wood_knock', 8), ('keyboard_typing', 4), ('mouse_click', 4)]:
            names = sorted(r['filename'] for r in records if r['fold']==str(fold) and r['category']==category)
            if len(names) < wanted:
                raise ValueError('Missing clips for ' + category)
            sources[category] = [(name, read_audio(archive.read(base+'audio/'+name))) for name in names[:wanted]]
        return sources


def diagnose_round(signals, bouts, mixed_rows, score_windows, classes, counts):
    traces = {}
    for signal, audio in signals.items():
        rows = mixed_rows if signal == 'mixed' else score_windows(audio)
        scenes = ('HOME', 'STUDY') if signal == 'mixed' else ('HOME',)
        for scene in scenes:
            trace = replay_lines(rows, classes, scene, True, 'knock-trace')
            if len(trace) != len(rows):
                raise ValueError('Missing knock decisions')
            visits = visit_decisions(bouts, trace)
            if signal == 'mixed':
                missed = sum(visit['outcome'] != 'hit' for visit in visits)
                if missed != counts[scene+'_enhanced']['missed_visits']:
                    raise ValueError('Policy trace disagrees with scored visits')
            traces[signal+'_'+scene] = visits
    return traces


def diagnosis_summary(rounds):
    combinations = Counter()
    for record in rounds:
        traces = record['enhanced_visit_diagnosis']
        for home, study, inserts, background in zip(traces['mixed_HOME'], traces['mixed_STUDY'],
                                                    traces['inserts_only_HOME'], traces['background_only_HOME'], strict=True):
            combinations[(home['outcome'], study['outcome'], inserts['outcome'], background['outcome'])] += 1
    return [dict(mixed_home=home, mixed_study=study, inserts_only_home=inserts, background_only_home=bg, visits=n)
            for (home, study, inserts, bg), n in sorted(combinations.items())]


def run(downloads, model, *, diagnose=False, fold=5):
    sources = load_clips(downloads, fold)
    score_windows, version = load_model(model)
    totals = {}
    report = dict(source='public_audio_scripted_visits', model_sha256=MODEL_SHA, tensorflow=version,
                  round_duration_s=ROUND_S, esc_fold=fold, snr_db=10, rounds=[], totals=totals)
    with tempfile.TemporaryDirectory() as classes:
        compile_policy(classes)
        for name in DEMAND:
            background = read_background(downloads, name)
            for index in range(4):
                start = index * ROUND_S * RATE
                segment = background[start:start+ROUND_S*RATE]
                signals, bouts = render_round(segment, sources, index)
                rows = score_windows(signals['mixed'])
                result = {}
                for enhanced in (False, True):
                    for mode in ('episodes', 'HOME', 'STUDY', 'STUDY_VISITORS'):
                        alerts = replay_scores(rows, classes, 'HOME' if mode=='episodes' else mode,
                                               enhanced, episodes_only=mode=='episodes')
                        knocks = [a['at_s'] for a in alerts if a['kind']=='KNOCK']
                        counts = visit_counts(bouts, knocks, ROUND_S)
                        counts['other_label_alerts'] = len(alerts) - len(knocks)
                        key = mode + ('_enhanced' if enhanced else '_standard')
                        result[key] = counts
                        totals.setdefault(key, Counter()).update(counts)
                record = dict(environment=name, background_offset_s=start//RATE,
                              bouts=bouts, windows=len(rows), counts=result)
                if diagnose:
                    record['enhanced_visit_diagnosis'] = diagnose_round(signals, bouts, rows, score_windows,
                                                                       classes, result)
                report['rounds'].append(record)
            print(name, 'complete', flush=True)
    if diagnose:
        report['enhanced_visit_summary'] = diagnosis_summary(report['rounds'])
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--diagnose', action='store_true', help='include per-visit policy reasons and paired controls')
    parser.add_argument('--fold', type=int, choices=range(1,6), default=5)
    args = parser.parse_args()
    report = run(args.downloads, args.model, diagnose=args.diagnose, fold=args.fold)
    args.output.write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
