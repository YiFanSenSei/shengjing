"""Replay the actual tone learner and reminder policy, with fixed chronological lessons."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile

if __package__:
    from .household_replay import CASES, HERE, ROOT
else:
    from household_replay import CASES, HERE, ROOT

BATCHES = ('h29/repeat','h29/all','t30/train','t30/test')
EXTRA = 't30/extra'
NOISE = ('clean','10dB','0dB')
FRAME_FLOATS = 6 + 1024 + 32


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def audio_tools():
    """Load optional scientific dependencies only for fresh audio preparation."""
    # The legacy audio tools import siblings by filename when run as command-line scripts.
    sys.path.insert(0,str(HERE))
    try:
        import lesson_replay
        return lesson_replay
    finally:
        sys.path.pop(0)


def prepare(model, streams, binary):
    return audio_tools().prepare(model,streams,binary)


def examples(audio, intervals):
    """No audio from adjacent rings is allowed in the zero padding."""
    import numpy as np
    previous = {}
    parts = []
    for key, start, stop in intervals:
        if not 0 <= previous.get(key,0) <= start < stop <= len(audio[key])//16 or stop-start > 4000:
            raise ValueError(f'Invalid or overlapping interval {key} {start} {stop}')
        previous[key] = stop
        x = audio[key][16*start:16*stop]
        if not np.all(np.isfinite(x)) or not x.any():
            raise ValueError('Empty or invalid sound')
        left = (64000-len(x))//2
        parts.append(np.pad(x,(left,64000-len(x)-left)))
    if len(parts) < 4:
        raise ValueError('Need at least one independent query')
    return parts


def extra_groups(rows):
    """Additional cross-file profiles are disjoint from all original replay sources."""
    ids = {r['id'] for r in rows}
    if len(ids)!=len(rows) or any(r['label']!='doorbell' or r['segments_ms'] for r in rows):
        raise ValueError('Expected new doorbell recordings without single-file lessons')
    groups = read(HERE/'time31-extra.json')
    used = set()
    for row in groups:
        events = row['events']
        sources = {key for key,_,_ in events}
        if len(events)!=4 or events[3][0] in {e[0] for e in events[:3]} or used & sources:
            raise ValueError('Extra query must be from a different recording: '+row['id'])
        used.update(sources)
    if not groups or used!=ids:
        raise ValueError('Missing or unused extra sources')
    return groups


def collection(downloads, split):
    import numpy as np
    tools = audio_tools()
    rows = read(HERE/('time31-sources.json' if split=='extra' else f'time30-{split}.json'))
    audio = {r['id']:tools.load_ogg(tools.source_file(downloads,r,False))[0] for r in rows}
    lessons, queries = [], []
    def group(key, events):
        for i,pcm in enumerate(examples(audio,events)):
            if i < 3:
                lessons.append((key,str(i),'enroll',split,pcm))
            else:
                queries.append((key,str(i),'doorbell',split,np.pad(pcm,(16000,16000))))
    for r in rows:
        key = r['id']
        if r['label']=='doorbell' and r['segments_ms']:
            group(key,[(key,lo,hi) for lo,hi in r['segments_ms']])
        elif r['label'] in ('control','alarm','knock'):
            queries.append((split,key,r['label'],r['subgroup'],np.pad(audio[key],(16000,16000))))
    if split in ('test','extra'):
        for r in extra_groups(rows) if split=='extra' else read(HERE/'time30-cross.json'):
            group(r['id'],r['events'])
    return lessons,queries


def plan(batch_names):
    """Derive expected enrollment, raw source ranges and query order independently of the binary."""
    batches = {name:([],[]) for name in batch_names}
    profiles, catalog = {}, {}

    def sources(stem):
        rows = read(HERE/(stem+'.json'))
        for row in rows:
            if row['id'] in catalog:
                raise ValueError('Reused source ID: '+row['id'])
            catalog[row['id']] = (stem,row['license'])
        return rows

    def profile(batch, key, group, spans, conditions, numbered=False):
        if key in profiles or len(spans)<4:
            raise ValueError('Duplicate or incomplete lesson: '+key)
        last = {}
        for i,(source,start,stop) in enumerate(spans):
            if source not in catalog or not last.get(source,0)<=start<stop<=start+4000:
                raise ValueError('Invalid raw event for '+key)
            last[source] = stop
            event = str(i if numbered else start)
            if i<3:
                batches[batch][0].append((key,event,'enroll',conditions[0],64000))
            else:
                samples = 96000 if numbered else 32000 + (stop-start)*16
                for condition in conditions:
                    batches[batch][1].append((key,event,'doorbell',condition,samples))
        profiles[key] = dict(group=group,spans_ms=spans,numbered=numbered)

    real = sources('home29-realdesed')
    # These are the exact four-second windows from residential(), including the EOF clamp.
    for key,starts in (('realdesed-002309',(0,4937,10164,14688)),
                       ('realdesed-005384',(441,5254,9544,15491))):
        profile(BATCHES[0],key,'residential',[(key,x,x+4000) for x in starts],('clean',))

    negatives = []
    for suffix in (21,22,24,25,26,27,28):
        name = ('negative' if suffix<25 else 'fresh')+str(suffix)
        for r in sources('holdout'+str(suffix)):
            if r['label']=='alarm' or (r['label']=='control' and suffix not in (22,24)):
                for condition in NOISE:
                    negatives.append((name,r['id'],r['label'],condition,None))
    for key,(group,duration,starts) in CASES.items():
        profile(BATCHES[1],key,group,[(key,x,x+duration) for x in starts],NOISE)
    all_queries = batches[BATCHES[1]][1]
    all_queries.extend(negatives)
    for source,items in (('realdesed',real),('kr',sources('home29-kr'))):
        all_queries.extend((source,r['id'],r['label'],r['subgroup'],None) for r in items
                           if r['label']!='unspecified')

    for batch in batch_names[2:]:
        split = batch.split('/')[1]
        if batch==EXTRA:
            for row in extra_groups(sources('time31-sources')):
                profile(batch,row['id'],split,row['events'],(split,),True)
            continue
        for row in sources('time30-'+split):
            key = row['id']
            if row['label']=='doorbell' and row['segments_ms']:
                profile(batch,key,split,[(key,x,y) for x,y in row['segments_ms']],(split,),True)
            elif row['label'] in ('control','alarm','knock'):
                batches[batch][1].append((split,key,row['label'],row['subgroup'],None))
        if split=='test':
            for row in read(HERE/'time30-cross.json'):
                profile(batch,row['id'],'cross',row['events'],(split,),True)
    return batches,profiles,catalog


def build(downloads, model, cache, batches):
    """Regenerate every frame with ring_replay.prepare. No precomputed decisions are used."""
    tools = audio_tools()
    for name in batches:
        prefix = cache/name
        prefix.parent.mkdir(parents=True,exist_ok=True)
        if name==BATCHES[0]:
            _,events = tools.residential(downloads)
            streams = [(r for r in events if r[2] in ('enroll','doorbell'))]
        elif name==BATCHES[1]:
            streams = [tools.tracks(downloads)]
        else:
            streams = collection(downloads,name.split('/')[1])
        rows = prepare(model,streams,prefix.with_suffix('.bin'))
        prefix.with_suffix('.json').write_text(json.dumps(rows),encoding='utf8')


def check_index(prefix, expected):
    rows = read(prefix.with_suffix('.json'))
    if prefix.name=='repeat':
        selected = [r for r in rows if r[2] in ('enroll','doorbell')]
    else:
        selected = rows
    for row,spec in zip(selected,expected[0]+expected[1],strict=True):
        if tuple(row[:4])!=spec[:4] or (spec[4] is not None and row[4]!=spec[4]):
            raise ValueError(f'Unexpected track in {prefix.name}: {row} expected {spec}')
    return rows


def merge(cache, batches, binary):
    """Keep all enrollment first, then all queries in the same batch order."""
    indices = {name:check_index(cache/name,spec) for name,spec in batches.items()}
    with binary.open('wb') as out:
        for enroll in (True,False):
            for name,rows in indices.items():
                with (cache/name).with_suffix('.bin').open('rb') as src:
                    for _,_,label,_,n in rows:
                        if not 16000<=n<=16000*600 or src.read(4)!=struct.pack('>i',n):
                            raise ValueError('Bad track length: '+name)
                        count = 4*(n + FRAME_FLOATS*(n//4000-3))
                        if (label=='enroll')!=enroll or (
                                name==BATCHES[0] and label not in ('enroll','doorbell')):
                            src.seek(count,1)
                            continue
                        frame = src.read(count)
                        if len(frame)!=count:
                            raise ValueError('Truncated track: '+name)
                        out.write(struct.pack('>i',n))
                        out.write(frame)
                    if src.read(5)!=struct.pack('>i',-1):
                        raise ValueError('Bad cache terminator: '+name)
        out.write(struct.pack('>i',-1))


def java_replay(binary, profile_count, sustained_only=False, legacy_melody=False,
                historical_detector=False, melody_only=False):
    engine = ROOT/'agent/engine/src/main/java/org/shengjing/core'
    jdk = Path(os.environ['JAVA_HOME'])/'bin' if os.environ.get('JAVA_HOME') else None
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run([jdk/'javac' if jdk else 'javac','-encoding','UTF-8','-d',classes,
                        *engine.glob('*.java'),HERE/'HouseholdReplay.java'],check=True)
        flags = ['-Dshengjing.sustainedOnly=true'] if sustained_only else []
        if melody_only:
            flags.append('-Dshengjing.melodyOnly=true')
        if legacy_melody:
            flags.append('-Dshengjing.legacyMelody=true')
        if historical_detector:
            flags.append('-Dshengjing.historicalDetector=true')
        with binary.open('rb') as stream:
            raw = subprocess.check_output([jdk/'java' if jdk else 'java',*flags,'-cp',classes,
                                           'HouseholdReplay',str(profile_count),'--melody'],
                                          stdin=stream,text=True)
    return map(json.loads,raw.splitlines())


def metrics(label, hit_ms, generic, base, melody):
    """One comparison. First requests and subsequent silent revisions are distinct."""
    def first(actions):
        return next(((kind,t) for kind,update,t in actions if not update),(None,None))

    def count(actions, include_updates=False):
        return sum(kind=='doorbell' and (include_updates or not update) for kind,update,_ in actions)

    before,t0 = first(base)
    after,t1 = first(melody)
    negative = label!='doorbell'
    values = Counter(trials=1,matched=int(hit_ms>0))
    for name,actions in (('generic',generic),('base',base),('melody',melody)):
        kind,_ = first(actions)
        values[name+'_first_bell'] += kind=='doorbell'
        values[name+'_first_alarm'] += kind=='alarm'
        values[name+'_silent'] += kind is None
    values['first_changed'] += before!=after
    values['first_bell_gain'] += before!='doorbell' and after=='doorbell'
    values['first_bell_loss'] += before=='doorbell' and after!='doorbell'
    values['first_bell_earlier'] += before==after=='doorbell' and t1<t0
    values['first_bell_later'] += before==after=='doorbell' and t1>t0
    values['lost_correct_alarm'] += label=='alarm' and before=='alarm' and after!='alarm'
    values['more_requests'] += sum(not u for _,u,_ in melody)>sum(not u for _,u,_ in base)
    values['extra_wrong_bell'] += negative and count(melody)>count(base)
    values['extra_wrong_bell_with_updates'] += negative and count(melody,True)>count(base,True)
    values['new_control_alert'] += label=='control' and before is None and after is not None
    return values


def summarize(batches, profiles, catalog, lines):
    learned = {key:next(lines) for key in profiles}
    usable = {key for key,r in learned.items() if r['melody'] is not None}
    report = dict(
        batches=list(batches),
        units=dict(time='ms from start of padded replay, including one second of leading silence',
                   actions=['kind','is_update','at_ms'],hit='First eligible match, null if absent',
                   comparison='base plus melody vs base, for the same profile',
                   negatives='One track paired with each successful melody, count affected trials',
                   unfamiliar='Other source recordings only, not a negative sound class'),
        enrollment={},positive={},by_condition={},negative={},unfamiliar={},profiles={},
        negative_changes=[],unfamiliar_changes=[])
    usage = set()

    def add(section, group, values):
        for key in (group,'total'):
            report[section].setdefault(key,Counter()).update(values)

    for key,info in profiles.items():
        usage.update(source for source,_,_ in info['spans_ms'])
        record = learned[key]
        add('enrollment',info['group'],dict(attempts=1,
            base_saved=int(record['base']['saved']),melody_saved=int(key in usable)))
        report['profiles'][key] = dict(group=info['group'],captures_ms=info['spans_ms'][:3],
                                      enrollment=record,totals=Counter(),events=[])

    queries = [row for _,test in batches.values() for row in test]
    for (source,key,label,condition,_),result in zip(queries,lines,strict=True):
        generic = result[0]
        known = source in profiles
        if known:
            info = profiles[source]
            checked = info['spans_ms'][3:]
            if info['numbered']:
                audio,start,stop = checked[int(key)-3]
                condition = 'clean'
            else:
                audio,start,stop = next(span for span in checked if span[1]==int(key))
            batch = info['group']
        else:
            audio,batch = key,source
        usage.add(audio)
        section = 'unfamiliar' if label=='doorbell' else 'negative'
        group = batch+'/'+label
        add(section,group,dict(tracks=1))
        for home,(hit,base,melody) in zip(profiles,result[1:],strict=True):
            if home not in usable and (hit or base!=melody):
                raise ValueError('Unenrolled melody changed behavior')
            if not hit and base!=melody:
                raise ValueError('Actions changed without an eligible match')
            if not learned[home]['base']['saved'] and base!=generic:
                raise ValueError('Failed base enrollment changed generic behavior')
            own = known and source==home
            if not own and (home not in usable or any(audio==k for k,_,_ in profiles[home]['spans_ms'])):
                continue
            values = metrics(label,hit,generic,base,melody)
            event = dict(source=audio,condition=condition,hit_ms=hit or None,
                         generic=generic,base=base,melody=melody)
            if known:
                event['range_ms'] = [start,stop]
            if own:
                profile = report['profiles'][home]
                profile['events'].append(event)
                profile['totals'].update(values)
                add('positive',batch,values)
                add('by_condition',batch+'/'+condition,values)
            else:
                add(section,group,values)
                if hit or base!=melody:
                    report[section+'_changes'].append(dict(profile=home,batch=batch,label=label,**event))

    negatives = report['negative'].get('total',Counter())
    if negatives['trials']!=negatives['tracks']*len(usable):
        raise ValueError('Incomplete negative matrix')
    report['licenses'] = {
        'manifests':dict(Counter(catalog[key][0]+'.json' for key in usage)),
        'recordings':dict(Counter(catalog[key][1] for key in usage)),
        'annotations':'RealDESED, CC BY 4.0, https://doi.org/10.5281/zenodo.20056072',
        'noise':'DEMAND, Thiemann, Ito and Vincent, CC BY-SA 3.0, https://zenodo.org/records/1227121'}
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output',type=Path,nargs='?')
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--cache-root',type=Path,help='Local root with h29 and t30 inputs')
    mode.add_argument('--downloads',type=Path,help='Recompute all features from verified source audio')
    parser.add_argument('--model',type=Path,help='Pinned YAMNet model, required with --downloads')
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument('--development',action='store_true',help='Never open the held-out t30/test batch')
    selection.add_argument('--extra',action='store_true',help='Append the time31 cross-file evaluation')
    selection.add_argument('--prepare-extra',type=Path,metavar='CACHE_ROOT',
                           help='Only extract features for t30/extra, with no replay or report')
    algorithm = parser.add_mutually_exclusive_group()
    algorithm.add_argument('--sustained-only',action='store_true',help='Reproduce the frozen sustained-tone baseline')
    algorithm.add_argument('--legacy-melody',action='store_true',help='Disable the weak companion tone extension only')
    parser.add_argument('--historical-detector',action='store_true',
                        help='Reproduce the older room-only front end without RC9 knock and ring checks')
    args = parser.parse_args()
    if bool(args.model)!=bool(args.downloads):
        parser.error('Pass --model only together with --downloads')
    if args.prepare_extra:
        if not args.downloads or args.output or args.sustained_only or args.legacy_melody:
            parser.error('--prepare-extra requires --downloads and --model only')
        build(args.downloads,args.model,args.prepare_extra,[EXTRA])
        print('Prepared',args.prepare_extra/EXTRA)
        return
    if not args.output:
        parser.error('An output file is required for replay')
    names = BATCHES[:-1] if args.development else BATCHES
    batches,profiles,catalog = plan(names+(EXTRA,) if args.extra else names)
    with tempfile.TemporaryDirectory() as directory:
        folder = Path(directory)
        cache = args.cache_root or folder
        if args.downloads:
            build(args.downloads,args.model,cache,batches)
        binary = folder/'events.bin'
        merge(cache,batches,binary)
        report = summarize(batches,profiles,catalog,java_replay(binary,len(profiles),
                           args.sustained_only,args.legacy_melody,args.historical_detector))
        report['detector'] = 'historical' if args.historical_detector else 'phone-rc9'
        report['learner'] = 'sustained' if args.sustained_only else 'legacy' if args.legacy_melody else 'room'
        with binary.open('rb') as stream:
            report['replay_sha256'] = hashlib.file_digest(stream,'sha256').hexdigest()
    args.output.write_text(json.dumps(report,indent=2,sort_keys=True)+'\n',encoding='utf8')
    for section in ('enrollment','positive','negative','unfamiliar'):
        print(section,dict(report[section]['total']))


if __name__=='__main__':
    main()
