"""Compare legacy and SoundLesson knock profiles, without the alert policy."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile

import numpy as np
from scipy.signal import correlate

from audio_baseline import MODEL_SHA
from doorbell_probe import load_ogg
from noisy_recognition import source_file
from transfer_audio import extractor

HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'
RATE = 16000
HOP = 4000
WIDTH = 15600


def read(name):
    return json.loads((HERE / ('knock29-' + name + '.json')).read_text(encoding='utf8'))


def clips(downloads):
    sources, plan = read('sources'), read('plan')
    if len(sources) != 21 or any(len({x[key] for x in sources}) != len(sources)
                                 for key in ('id', 'sha256', 'url', 'file')):
        raise ValueError('Incomplete or repeated source')
    events, controls = {}, {}
    for row in sources:
        key = row['id']
        if row['license'] != 'KOGL-Type-1' or not row['author'] or not row['title']:
            raise ValueError('Unattributed source ' + key)
        audio = load_ogg(source_file(downloads, row, fetch=False))[0]
        if not np.isfinite(audio).all() or np.max(np.abs(audio)) < .001:
            raise ValueError('Invalid audio ' + key)
        if row['label'] == 'control':
            controls[key] = audio
            continue
        if row['label'] != 'knock':
            raise ValueError('Invalid label ' + key)
        if key in plan['omitted']:
            continue
        events[key] = {}
        last = -1
        for i, (start, end) in enumerate(plan['intervals_ms'][key]):
            if not last < start < end or end * 16 > len(audio):
                raise ValueError('Overlapping or truncated event ' + key)
            last = end
            name = f'{key}/{i+1:02}'
            clip = audio[16 * start:16 * end]
            if len(clip) < RATE // 2 or np.max(np.abs(clip)) < .01:
                raise ValueError('Short or quiet event ' + name)
            events[key][name] = clip
    if set(events) != set(plan['intervals_ms']) or len(controls) != 14:
        raise ValueError('Source roles differ from frozen plan')
    return events, controls


def similarity(sample, target):
    """Peak absolute sliding NCC of the loudest half second of a teaching event."""
    x, y = sample.astype(float), target.astype(float)
    n = RATE // 2
    energy = np.r_[0, np.cumsum(x*x)]
    pos = np.argmax(energy[n:] - energy[:-n])
    q = x[pos:pos+n]
    q = q - q.mean()
    q /= np.linalg.norm(q)
    e = np.r_[0, np.cumsum(y*y)]
    s = np.r_[0, np.cumsum(y)]
    power = e[n:] - e[:-n] - (s[n:] - s[:-n]) ** 2 / n
    denom = np.sqrt(np.maximum(power, max(1e-10, power.max() * 1e-4)))
    return float(np.max(np.abs(correlate(y, q, mode='valid', method='fft')) / denom))


def frames(infer, clip, teach=False):
    # Mask adjacent actions before framing. The 4 s teaching slot contains one action.
    left = 12000
    right = 4 * RATE - left - len(clip) if teach else RATE
    samples = np.pad(clip, (left, right))
    windows = infer(samples)
    ends = np.arange(RATE, len(samples) + 1, HOP)
    if len(ends) != len(windows) or windows.shape[1] != 1030:
        raise ValueError('Unexpected feature dimensions')
    # Never score an all-padding frame or a sliver of the clip boundary.
    overlap = np.minimum(ends, left + len(clip)) - np.maximum(ends - WIDTH, left)
    return windows[overlap >= 1600]


def prepare(downloads, model):
    events, controls = clips(downloads)
    plan = read('plan')
    infer = extractor(model)
    data = {}
    for key, group in events.items():
        teaching = any(key == profile['enroll'] for profile in plan['profiles'].values())
        for i, (name, audio) in enumerate(group.items()):
            data[name] = frames(infer, audio, teaching and i < 3)
    for name, audio in controls.items():
        data[name] = frames(infer, audio)
    tasks = {}
    for tag, profile in plan['profiles'].items():
        local = events[profile['enroll']]
        examples = list(local)[:3]
        if len(examples) != 3:
            raise ValueError('Need three separate captures')
        tested = {'later': list(local)[3:], 'cross': [], 'same_gate_control': [], 'other_control': []}
        if 'cross' in profile:
            if profile['cross'] == profile['enroll']:
                raise ValueError('Cross-recording trial requires another file')
            tested['cross'] = list(events[profile['cross']])
        for key in controls:
            tested['same_gate_control' if key in profile['related'] else 'other_control'].append(key)
        high, excluded = 0., {}
        for role in ('later', 'cross'):
            for name in list(tested[role]):
                sample = events[name.split('/')[0]][name]
                ncc = max(similarity(local[k], sample) for k in examples)
                if ncc >= .98:
                    excluded[name] = round(ncc, 5)
                    tested[role].remove(name)
                else:
                    high = max(high, ncc)
        tasks[tag] = dict(teaching=examples, tested=tested, excluded_ncc=excluded,
                          highest_retained_ncc=round(high, 5))
    return data, tasks


def compare(data, tasks, strict=False):
    binary = bytearray()
    for trial in tasks.values():
        tests = [name for group in trial['tested'].values() for name in group]
        names = trial['teaching'] + tests
        if len(set(names)) != len(names):
            raise ValueError('Reused event in a trial')
        binary.extend(struct.pack('>i', len(tests)))
        for name in names:
            frameset = data[name]
            binary.extend(struct.pack('>i', len(frameset)))
            binary.extend(frameset.astype('>f4').tobytes())
    jdk = os.environ.get('JAVA_HOME')
    compiler = Path(jdk) / 'bin/javac' if jdk else 'javac'
    runtime = Path(jdk) / 'bin/java' if jdk else 'java'
    with tempfile.TemporaryDirectory() as build:
        subprocess.run([compiler, '-encoding', 'UTF-8', '-d', build, *CORE.glob('*.java'),
                        HERE / 'KnockLessonReplay.java'], check=True)
        lines = subprocess.check_output([runtime, '-cp', build, 'KnockLessonReplay',
                                         str(len(tasks)), str(strict).lower()],
                                        input=binary).splitlines()
    totals = {'legacy': Counter(), 'lesson': Counter()}
    for trial, line in zip(tasks.values(), lines, strict=True):
        results = json.loads(line)
        for version, total in totals.items():
            report = results[version]
            trial[version] = report
            total.update(attempted_profiles=1, installed_profiles=int(report['installed']))
            matches = report.pop('matches')
            if not report['installed']:
                if matches:
                    raise ValueError('Matches from an unavailable profile')
                continue
            offset = 0
            report['matched'] = {}
            for role, names in trial['tested'].items():
                hits = [name for name, flag in zip(names, matches[offset:offset+len(names)], strict=True)
                        if flag]
                report['matched'][role] = hits
                offset += len(names)
                total[role + '_tested'] += len(names)
                total[role + '_matched'] += len(hits)
            if len(matches) != offset:
                raise ValueError('Unexpected number of matches')
    return dict(model_sha256=MODEL_SHA, strict_knock=strict, totals=totals, profiles=tasks)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--strict', action='store_true', help='Enable strict matching only in SoundLesson arm')
    args = parser.parse_args()
    result = compare(*prepare(args.downloads, args.model), strict=args.strict)
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + '\n', encoding='utf8')
