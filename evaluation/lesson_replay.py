"""Compare generic, legacy and newly enrolled phones on identical audio and time axes."""
import argparse
from collections import Counter
from itertools import islice
import json
from pathlib import Path
import subprocess
import tempfile

import numpy as np

from household_replay import CASES, EXAMPLES, HERE, ROOT, streams, cut
from ring_replay import blind, load_ogg, prepare, source_file

MODES = ('generic','beta7','lesson')


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def new_audio(folder):
    for batch in ('realdesed','kr'):
        for row in read(HERE/f'home29-{batch}.json'):
            if row['label']=='unspecified':
                continue
            x = load_ogg(source_file(folder,row,False))[0]
            yield batch,row['id'],row['label'],row['subgroup'],np.pad(x,(16000,16000))


def tracks(folder):
    yield from streams(folder,False,list(CASES))
    cohort = streams(folder,False,list(CASES),external_alarms=True)
    yield from islice(cohort,EXAMPLES*len(CASES),None)
    for suffix in (25,26,27,28):
        for row in blind(folder,False,'holdout'+str(suffix)):
            if row[2] in ('alarm','control'):
                yield row
    yield from new_audio(folder)


def residential(folder):
    """Use every confirmed doorbell with four non-overlapping annotated occurrences."""
    clips, cases = {}, {}
    for row in read(HERE/'home29-realdesed.json'):
        if row['label']!='doorbell' or len(row['bell_ms']) < 4:
            continue
        key = row['id']
        pcm = load_ogg(source_file(folder,row,False))[0]
        starts = [max(0,min((lo+hi)//2-2000,len(pcm)//16-4000)) for lo,hi in row['bell_ms']]
        clips[key] = cut(pcm,4000,starts)
        cases[key] = ('real-home',4000,starts)

    def events():
        for key,parts in clips.items():
            for i,x in enumerate(parts[:EXAMPLES]):
                yield key,str(cases[key][2][i]),'enroll','clean',x
        for key,parts in clips.items():
            for i,x in enumerate(parts[EXAMPLES:],EXAMPLES):
                yield key,str(cases[key][2][i]),'doorbell','clean',np.pad(x,(16000,16000))
        for row in new_audio(folder):
            if row[2] in ('control','alarm'):
                yield row
    return cases,events()


def run(binary, records, cases=CASES):
    enroll = [[key,str(start),'enroll','clean',64000] for key in cases
              for start in cases[key][2][:EXAMPLES]]
    if [list(r) for r in records[:len(enroll)]] != enroll:
        raise ValueError('Mismatched training order')
    with tempfile.TemporaryDirectory() as classes:
        engine = ROOT/'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac','-encoding','UTF-8','-d',classes,*engine.glob('*.java'),
                        HERE/'HouseholdReplay.java'],check=True)
        with binary.open('rb') as stream:
            result = subprocess.check_output(['java','-cp',classes,'HouseholdReplay',
                                              str(len(cases)),'--lessons'],stdin=stream,text=True)
    lines = iter(map(json.loads,result.splitlines()))
    profiles = {key:next(lines) for key in cases}
    changes = []
    groups = {}
    spans = {r['id']:r['bell_ms'] for r in read(HERE/'home29-realdesed.json')}
    for (source,key,label,c,n), row in zip(records[len(enroll):],lines,strict=True):
        # An unfamiliar bell is a generic benchmark only. It is not a test of a known home.
        if source in ('kr','realdesed') and label=='doorbell':
            stats = groups.setdefault(source+'/unfamiliar',Counter())
            events = [kind for kind,u,t in row[0] if not u]
            stats['clips'] += 1
            stats['first_correct'] += events[:1]==['doorbell']
            stats['first_alarm'] += events[:1]==['alarm']
            stats['silent'] += not events
            if source=='realdesed':
                stats['bell_during_event'] += any(kind=='doorbell' and not u and
                        any(lo<=t-1000<=hi+1000 for lo,hi in spans[key]) for kind,u,t in row[0])
            continue
        for home, (was_match,old,is_match,new) in zip(cases,row[1:],strict=True):
            if source in cases and source!=home:
                continue
            if not profiles[home]['saved'] and (is_match or row[0]!=new):
                raise ValueError('Failed enrollment changed behavior')
            batch = cases[home][0] if source in cases else source
            stats = groups.setdefault(batch+'/'+label,Counter())
            stats['trials'] += 1
            alerts = [[kind for kind,u,t in a if not u] for a in (row[0],old,new)]
            for version,values in zip(MODES,alerts):
                if label!='control':
                    stats[version+'_correct'] += values[:1]==[label]
                if label!='doorbell':
                    stats[version+'_extra_bell'] += values.count('doorbell')>alerts[0].count('doorbell')
            for version,items in zip(MODES,(row[0],old,new)):
                if label=='control':
                    stats[version+'_alerted_controls'] += any(not u for _,u,_ in items)
                if label!='doorbell':
                    stats[version+'_extra_bell_with_updates'] += (
                        sum(k=='doorbell' for k,_,_ in items)>sum(k=='doorbell' for k,_,_ in row[0]))
            stats['lost_first_correct'] += alerts[1][:1]==[label] and alerts[2][:1]!=[label]
            stats['new_wrong_bell'] += label!='doorbell' and alerts[2].count('doorbell')>alerts[1].count('doorbell')
            stats['more_requests'] += len(alerts[2])>len(alerts[1])
            if alerts[1]!=alerts[2]:
                changes.append(dict(profile=home,source=source,key=key,condition=c,
                                    label=label,alerts=dict(zip(MODES,alerts))))
    return dict(profiles=profiles,groups=groups,changes=changes)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ('downloads','model','out'):
        parser.add_argument(name,type=Path)
    parser.add_argument('--residential',action='store_true')
    parser.add_argument('--cache',type=Path,help='optional local output prefix for frozen transfer replay')
    args=parser.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        if args.cache:
            args.cache.parent.mkdir(exist_ok=True,parents=True)
        binary=args.cache.with_suffix('.bin') if args.cache else Path(folder)/'events.bin'
        cases,events = residential(args.downloads) if args.residential else (CASES,tracks(args.downloads))
        rows=prepare(args.model,[events],binary)
        if args.cache:
            args.cache.with_suffix('.json').write_text(json.dumps(rows),encoding='utf8')
        report=run(binary,rows,cases)
    args.out.write_text(json.dumps(report,indent=2,sort_keys=True)+'\n',encoding='utf8')
