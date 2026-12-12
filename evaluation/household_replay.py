"""Fixed, chronological enrollment and evaluation on separate doorbell events."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent

# Milliseconds from the start of the decoded recording, not inferred from classifier scores.
# 'rapid21' is a separate stress case: pad two seconds to four for the enrollment UI.
# 'replay24' is for retrospective checks only. No selection on enrollment success.
CASES = {
    'fs-577280': ('dev21', 4000, (0, 9600, 18200, 27800, 33600)),
    'fs-376945': ('dev21', 4000, (0, 8000, 17500, 27000, 35800)),
    'fs-586409': ('rapid21', 2000, (
        4300, 7000, 9550, 11850, 14100, 16300, 18450, 20650, 23000,
        25350, 27650, 29800, 32250, 34600, 36950, 39050, 41300)),
    'fs-491404': ('replay24', 4000, (0, 6800, 14000, 23900)),
    'fs-733560': ('replay24', 4000, (
        1900, 11800, 18200, 27000, 37500, 44700, 50000, 56300,
        63400, 82300, 112100, 118400)),
}
EXAMPLES = 3


def intervals(duration, starts, samples):
    if duration not in (2000, 4000) or len(starts) <= EXAMPLES:
        raise ValueError('Require three examples and a later event')
    end = -1
    for start in starts:
        if start < 0 or start <= end or (start + duration)*16 > samples:
            raise ValueError('Unordered, overlapping or out-of-range event')
        end = start + duration
        yield start*16, end*16


def cut(audio, duration, starts):
    import numpy as np
    from scipy.signal import correlate
    parts, normalized = [], []
    for start, stop in intervals(duration, starts, len(audio)):
        part = audio[start:stop]
        centered = part.astype('float64') - part.mean()
        norm = np.linalg.norm(centered)
        if not np.isfinite(norm) or norm < 1e-8:
            raise ValueError('Empty or invalid event')
        unit = centered / norm
        # A repeated digital copy at a different offset must not count as a new event.
        if any(np.max(np.abs(correlate(unit, old, method='fft'))) > .95 for old in normalized):
            raise ValueError('Possible duplicated audio, inspect the source')
        parts.append(part)
        normalized.append(unit)
    return parts


def streams(folder, fetch, keys, external_alarms=False):
    import numpy as np
    from ring_replay import blind, bundle, load_ogg, mix_at_snr, source_file, validation
    sources = {r['id']:r for r in validation()}
    if any(CASES[key][0]=='replay24' for key in keys):
        sources.update({r['id']:r for r in validation('holdout24')})
    clips = {}
    for key in keys:
        _, duration, starts = CASES[key]
        row = sources[key]
        if row['label'] != 'doorbell':
            raise ValueError(key)
        audio = load_ogg(source_file(folder, row, fetch))[0]
        clips[key] = cut(audio, duration, starts)
        for i, part in enumerate(clips[key][:EXAMPLES]):
            pad = (64000 - len(part)) // 2
            yield key, str(starts[i]), 'enroll', 'clean', np.pad(part, (pad, pad))

    if external_alarms:
        for name in ('holdout22','holdout24'):
            for _,key,label,condition,audio in blind(folder,fetch,name):
                if label=='alarm':
                    yield 'negative'+name[-2:],key,label,condition,audio
        return

    with bundle(folder, 'OHALLWAY_16k.zip', fetch) as archive:
        channel, = [n for n in archive.namelist() if n.endswith('ch01.wav')]
        noise = load_ogg(io.BytesIO(archive.read(channel)))[0]
    for key in keys:
        for start, part in zip(CASES[key][2][EXAMPLES:], clips[key][EXAMPLES:], strict=True):
            seed = int(hashlib.sha256(f'{key}/{start}'.encode()).hexdigest()[:12], 16)
            offset = seed % (len(noise) - len(part) + 1)
            for condition in ('clean', '10dB', '0dB'):
                audio = part if condition == 'clean' else mix_at_snr(
                    part, noise[offset:offset+len(part)], int(condition[:-2]))[0]
                yield key, str(start), 'doorbell', condition, np.pad(audio, (16000,16000))
    # Common controls, shared across profiles; never pooled as independent recordings.
    for _, key, label, condition, audio in blind(folder, fetch):
        if label in ('control','alarm'):
            yield 'negative21', key, label, condition, audio


def compare(rows):
    def emitted(actions):
        return [kind for kind, revision, _ in actions if not revision]

    result = {}
    for row in rows:
        prefix = row['source']+'/' if row['source'] in ('negative22','negative24') else ''
        group = prefix+row['label']+'/'+row['condition']
        counts = result.setdefault(group, {})
        def add(name, value):
            counts[name] = counts.get(name,0) + int(value)
        add('n',1)
        add('matched',row['matched'])
        add('legacy_matched',row['legacy_matched'])
        before, legacy, after = map(emitted,(row['generic'],row['legacy'],row['personal']))
        for version, labels in (('generic',before), ('legacy',legacy), ('personal',after)):
            add(version+'_missed', not labels)
            add(version+'_additional_doorbell',labels.count('doorbell') > before.count('doorbell'))
            for kind in ('doorbell','alarm','knock','uncertain_ring'):
                add(version+'_first_'+kind, labels[:1]==[kind])
        add('first_doorbell_gain',before[:1]!=['doorbell'] and after[:1]==['doorbell'])
        add('first_doorbell_loss',before[:1]==['doorbell'] and after[:1]!=['doorbell'])
        add('legacy_doorbell_loss',legacy[:1]==['doorbell'] and after[:1]!=['doorbell'])
        add('first_alarm_loss',before[:1]==['alarm'] and after[:1]!=['alarm'])
        add('new_request',not before and bool(after))
        add('extra_control_alert',row['label']=='control' and len(after)>len(before))
        for kind in ('alarm','doorbell'):
            add('extra_'+kind+'_including_updates',
                sum(a[0]==kind for a in row['personal']) > sum(a[0]==kind for a in row['generic']))
        add('additional_alarm',after.count('alarm') > before.count('alarm'))
    return result


def regression(name, summary):
    if name.startswith('doorbell/'):
        return any(summary[k] for k in ('first_doorbell_loss','legacy_doorbell_loss','additional_alarm',
                                        'extra_alarm_including_updates'))
    return any(summary[k] for k in ('first_alarm_loss','personal_additional_doorbell',
                                    'first_doorbell_gain','extra_doorbell_including_updates','extra_control_alert'))


def run(binary, records, keys, beta4=False):
    expected = [(key, str(start), 'enroll', 'clean', 64000)
                for key in keys for start in CASES[key][2][:EXAMPLES]]
    if [tuple(record) for record in records[:len(expected)]] != expected:
        raise ValueError('Missing or out-of-order enrollment captures')
    with tempfile.TemporaryDirectory() as classes:
        engine = ROOT/'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac','-encoding','UTF-8','-d',classes,*engine.glob('*.java'),
                        HERE/'HouseholdReplay.java'],check=True)
        with binary.open('rb') as stream:
            command = ['java','-cp',classes,'HouseholdReplay',str(len(keys))]
            if beta4:
                command.append('--beta4')
            output = subprocess.check_output(command,stdin=stream,text=True)
    lines = iter(map(json.loads,output.splitlines()))
    reports = {}
    for key in keys:
        group, duration, starts = CASES[key]
        profile = next(lines)
        reports[key] = dict(group=group,duration_ms=duration,enroll_starts_ms=starts[:EXAMPLES],
                            enrollment=profile,events=[])
    for (source, event, label, condition, _), decisions in zip(records[EXAMPLES*len(keys):],lines,strict=True):
        for key, (old_match, old, matched, actions) in zip(keys,decisions[1:],strict=True):
            if source not in (key,'negative21','negative22','negative24'):
                continue
            if not reports[key]['enrollment']['saved'] and (
                    old_match or matched or actions != decisions[0] or old != decisions[0]):
                raise ValueError('Failed enrollment must keep the generic result')
            reports[key]['events'].append(dict(source=source,event=event,label=label,condition=condition,
                                                generic=decisions[0],legacy=old,legacy_matched=old_match,
                                                personal=actions,matched=matched))
    for report in reports.values():
        report['summary'] = compare(report['events'])
    return reports


def compact(reports, external):
    """Join the two disjoint positive groups and their common external clock challenge."""
    if set(reports) != set(CASES) or set(external) != set(CASES):
        raise ValueError('Incomplete profiles')
    result = {}
    for key, row in reports.items():
        if external[key]['enrollment'] != row['enrollment']:
            raise ValueError('Inconsistent enrollment')
        entry = result[key] = dict(group=row['group'],saved=row['enrollment']['saved'],
                                   first_correct={},extra_doorbell={})
        for condition in ('clean','10dB','0dB'):
            record = row['summary']['doorbell/'+condition]
            entry['first_correct'][condition] = {k:record[k+'_first_doorbell']
                                                 for k in ('generic','legacy','personal')}
            entry['first_correct'][condition]['events'] = record['n']
        for source, prefix, rows in (
                ('controls21','control/',row), ('alarms21','alarm/',row),
                ('alarms22','negative22/alarm/',external[key]),
                ('alarms24','negative24/alarm/',external[key])):
            records = [rows['summary'][prefix+c] for c in ('clean','10dB','0dB')]
            entry['extra_doorbell'][source] = {
                'trials':sum(r['n'] for r in records),
                'legacy':sum(r['legacy_additional_doorbell'] for r in records),
                'personal':sum(r['personal_additional_doorbell'] for r in records),
                'lost_first_alarm':sum(r['first_alarm_loss'] for r in records)}
    return result


if __name__ == '__main__':
    from ring_replay import prepare
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--fetch',action='store_true')
    parser.add_argument('--beta4',action='store_true',help='Use the earlier generic wideband advisor')
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--replay24',action='store_true',help='Run retrospective checks separately')
    mode.add_argument('--external-alarms',action='store_true',help='All profiles against 22 and 24 alarms')
    parser.add_argument('--require-safe',action='store_true',help='Fail on new cross-errors or lost first hits')
    args = parser.parse_args()
    keys = [key for key, (group, _, _) in CASES.items()
            if args.external_alarms or (group=='replay24')==args.replay24]
    with tempfile.TemporaryDirectory() as temp:
        binary = Path(temp)/'tracks.bin'
        records = prepare(args.model,[streams(args.downloads,args.fetch,keys,args.external_alarms)],binary)
        results = run(binary,records,keys,args.beta4)
    args.output.write_text(json.dumps(results,indent=2)+'\n',encoding='utf8')
    regressions = 0
    for key,row in results.items():
        print(key,row['group'],row['enrollment'])
        for name,summary in sorted(row['summary'].items()):
            if name.startswith('doorbell/'):
                print(name,summary['generic_first_doorbell'],summary['legacy_first_doorbell'],
                      summary['personal_first_doorbell'],summary['n'])
            else:
                print(name,'additional doorbells',summary['legacy_additional_doorbell'],
                      summary['personal_additional_doorbell'])
            regressions += regression(name,summary)
    if args.require_safe and regressions:
        raise SystemExit('New cross-errors or lost first hits, inspect the per-track report')
