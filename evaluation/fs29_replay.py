"""Earlier and current three-capture knock lessons, followed by later, disjoint events."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ENGINE = HERE.parent/'agent/engine/src/main/java/org/shengjing/core'
EXAMPLES = 3
VERSIONS = ('examples', 'lesson')


def read(name):
    return json.loads((HERE/name).read_text(encoding='utf8'))


def manifest():
    sources = read('fs29-sources.json')
    intervals = read('fs29-intervals.json')
    ids, hashes, authors = set(), set(), set()
    for group in ('knock-training-cc0', 'transfer-credits', 'ring-training', 'specialist-training',
                  'spectrum-training', 'room-training', 'holdout2', 'holdout21', 'holdout22',
                  'holdout24', 'holdout25', 'holdout26', 'holdout27', 'holdout28'):
        for row in read(group+'.json'):
            ids.add(row['id'].removeprefix('fs-'))
            hashes.add(row['sha256'])
            authors.add(row.get('author','').strip().casefold())
    for r in sources:
        key = r['id'].removeprefix('fs-')
        if (key in ids or r['sha256'] in hashes or r['author'].strip().casefold() in authors or
                r['license'] not in ('CC0-1.0','CC-BY-3.0','CC-BY-4.0') or r['label'] not in ('knock','alarm')):
            raise ValueError('Source overlap or unsupported metadata for '+key)
        ids.add(key)
        hashes.add(r['sha256'])
        previous = -1
        for start, end in intervals[r['id']]:
            if not previous < start < end:
                raise ValueError('Unordered or overlapping events in '+key)
            previous = end
    if set(intervals) != {r['id'] for r in sources} or not all(intervals.values()):
        raise ValueError('Incomplete event times')
    profiles = [r['id'] for r in sources if r['label']=='knock' and len(intervals[r['id']]) > EXAMPLES]
    return sources, intervals, profiles


def cut(audio, intervals):
    import numpy as np
    from scipy.signal import correlate
    previous = []
    for start, end in intervals:
        # Source times were rounded to milliseconds. Permit half a millisecond at EOF.
        if end*16 > len(audio)+9:
            raise ValueError('Interval outside recording')
        part = audio[start*16:end*16]
        offset = max(0, (len(part)-64000)//2)
        part = part[offset:offset+64000]
        centered = part.astype('float64') - part.mean()
        norm = np.linalg.norm(centered)
        if not np.isfinite(norm) or norm <= 1e-8:
            raise ValueError('Empty or invalid event')
        unit = centered/norm
        if any(np.max(abs(correlate(unit, other, method='fft'))) > .95 for other in previous):
            raise ValueError('Repeated waveform in an event group')
        previous.append(unit)
        left = (64000-len(part))//2
        yield start, np.pad(part, (left,64000-len(part)-left))


def tracks(folder, fetch, sources, intervals, profiles):
    import numpy as np
    from ring_replay import source_file, load_ogg, validation
    tests = []
    for row in sources:
        key = row['id']
        audio = load_ogg(source_file(folder,row,fetch))[0]
        for i, (start, part) in enumerate(cut(audio, intervals[key])):
            if key in profiles and i < EXAMPLES:
                yield key,start,'enroll','clean',part
            else:
                group = 'later' if key in profiles else 'other_knock' if row['label']=='knock' else 'alarm'
                tests.append((key,start,group,'clean',part))
    yield from tests
    for row in validation():
        audio = load_ogg(source_file(folder,row,fetch))[0]
        yield row['id'],0,'archive21_'+row['label'],'clean',np.pad(audio,(16000,16000))


def replay(binary, profiles, strict=False):
    # On Windows the Oracle javapath shim can block in a non-interactive shell.
    jdk = Path(os.environ['JAVA_HOME'])/'bin' if os.environ.get('JAVA_HOME') else None
    with tempfile.TemporaryDirectory() as dest:
        subprocess.run([jdk/'javac' if jdk else 'javac','-encoding','UTF-8','-d',dest,*ENGINE.glob('*.java'),
                        HERE/'FsLessonReplay.java'],check=True)
        command = [jdk/'java' if jdk else 'java','-cp',dest,'FsLessonReplay',str(len(profiles))]
        if strict:
            command.append('--strict')
        with binary.open('rb') as stream:
            raw = subprocess.check_output(command,stdin=stream,text=True)
    return map(json.loads,raw.splitlines())


def summarize(sources, intervals, profiles, rows, output):
    authors = {r['id']:r['author'].casefold().strip() for r in sources}
    captures = [(key,start,'enroll','clean',64000) for key in profiles
                for start,_ in intervals[key][:EXAMPLES]]
    if [tuple(row) for row in rows[:len(captures)]] != captures:
        raise ValueError('Unexpected order or number of enrollment events')
    lessons = {key:next(output) for key in profiles}
    for entry in lessons.values():
        entry['later'] = []
    overall = {'profiles':len(profiles), 'authors':len({authors[key] for key in profiles})}
    for i,version in enumerate(VERSIONS):
        overall[version] = {
            'saved':sum(row[version] for row in lessons.values()),
            'attempts':dict(Counter(pair[i] for row in lessons.values() for pair in row['attempts']))
        }
    totals = {}
    cross_errors = []
    for (source,start,group,_,_),result in zip(rows[len(captures):],output,strict=True):
        if len(result) != 1+2*len(profiles):
            raise ValueError('Incomplete replay')
        generic, before, before_count = result[0]
        if generic:
            raise ValueError('Unexpected generic match')
        counts = totals.setdefault(group, Counter())
        counts['events'] += 1
        counts['generic_first_knock'] += before=='knock'
        for i,key in enumerate(profiles):
            if group=='later' and key!=source:
                continue
            if group=='other_knock' and authors[key]==authors[source]:
                continue
            counts['profile_trials'] += 1
            counts['generic_first_knock_trials'] += before=='knock'
            lesson = lessons[key]
            item = {'ms':start,'generic':before}
            for j,version in enumerate(VERSIONS):
                matched, first, knocks = result[1+2*i+j]
                if not lesson[version] and (matched or first!=before or knocks!=before_count):
                    raise ValueError('Failed enrollment changed a decision')
                item[version] = [matched,first]
                counts[version+'_saved_trials'] += lesson[version]
                counts[version+'_matched'] += matched
                counts[version+'_first_knock'] += first=='knock'
                counts[version+'_gain'] += before!='knock' and first=='knock'
                counts[version+'_loss'] += before=='knock' and first!='knock'
                counts[version+'_extra_knock'] += knocks>before_count
                if group not in ('later','other_knock') and (matched or knocks>before_count):
                    cross_errors.append(dict(profile=key,source=source,version=version,
                                             matched=matched,first=first,generic=before,
                                             additional_knocks=knocks-before_count))
            if group=='later':
                lesson['later'].append(item)
    for key,entry in lessons.items():
        if [r['ms'] for r in entry['later']] != [x for x,_ in intervals[key][EXAMPLES:]]:
            raise ValueError('Missing later event in '+key)
    for version in VERSIONS:
        overall[version]['profiles_with_match'] = sum(
            any(r[version][0] for r in row['later']) for row in lessons.values())
    return {'enrollment':overall,'results':totals,'negative_matches':cross_errors,'profiles':lessons}


def main():
    from ring_replay import prepare
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--fetch',action='store_true')
    parser.add_argument('--strict',action='store_true',help='Use strict matching for SoundLesson only')
    args = parser.parse_args()
    data = manifest()
    with tempfile.TemporaryDirectory() as dest:
        binary = Path(dest)/'tracks.bin'
        records = prepare(args.model,[tracks(args.downloads,args.fetch,*data)],binary)
        report = summarize(*data,records,replay(binary,data[-1],args.strict))
        report['strict_knock'] = args.strict
    args.output.write_text(json.dumps(report,indent=2)+'\n',encoding='utf8')
    print(report['enrollment'])
    print(report['results']['later'])


if __name__ == '__main__':
    main()
