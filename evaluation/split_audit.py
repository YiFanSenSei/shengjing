"""Check RealDESED cohorts without exporting creator or annotator identifiers."""
import argparse
from collections import Counter, defaultdict
import csv
import hashlib
import json
from pathlib import Path

if __package__:
    from . import time30_fetch
else:
    import time30_fetch

HERE = Path(__file__).resolve().parent
LOCK32 = '6bf336bb97c56f32bd53042b9c3602c406ded0d5c1dc4e97050e78c6e3b2e76e'
LOCK33 = '23efee03a91ec0c099523edc928a6aebf6ff4add6d49e5c7cc7a8b622040dedc'
STRATA = {
    'development': dict(door=55, wake=16, call=23, oven=16, clatter=16),
    'first': dict(door=45, wake=15, call=22, oven=16, clatter=16),
    'second': dict(door=12, entry=18, wake=3, call=18, oven=10, clatter=45),
}


def read(name):
    return json.loads((HERE/(name+'.json')).read_text(encoding='utf8'))


def check_lock(rows, sha, omit):
    # The hashes of the input WAV files were added after freezing the lists.
    content = [{k:v for k,v in r.items() if k not in omit} for r in rows]
    payload = (json.dumps(content,ensure_ascii=False,indent=2)+'\n').encode()
    if hashlib.sha256(payload).hexdigest()!=sha:
        raise ValueError('Selection changed after freeze')


def pools(*, second=True):
    original = []
    for name in ('home29-realdesed','time30-train','time30-test','time31-sources'):
        original.extend(read(name))
    data = {'previous':original, 'development':time30_fetch.manifest('home32-dev'),
            'first':time30_fetch.manifest('home32-holdout')}
    check_lock(data['development']+data['first'],LOCK32,{'sha256','group'})
    if second:
        data['second']=time30_fetch.manifest('home33')
        check_lock(data['second'],LOCK33,{'sha256'})
    seen,hashes = set(),set()
    for key,items in data.items():
        if key!='previous' and Counter(x['subgroup'] for x in items)!=STRATA[key]:
            raise ValueError('Missing or changed stratum')
        for r in items:
            if r['id'] in seen or r['sha256'] in hashes:
                raise ValueError('Repeated file')
            seen.add(r['id'])
            hashes.add(r['sha256'])
    return data


def creators(files, allowed):
    result=defaultdict(set)
    for path in files:
        with path.open(encoding='utf-8-sig',newline='') as stream:
            for row in csv.DictReader(stream):
                if row['annotator_is_creator']!='True':
                    continue
                name='realdesed-'+Path(row['filename']).stem
                cid=row['annotator_id'].strip()
                if name in allowed and cid:
                    result[name].add(cid)
    return result


def audit(files, *, second=True):
    inputs=pools(second=second)
    groups={name:{r['id'] for r in rows} for name,rows in inputs.items()}
    coded=creators(files,set().union(*groups.values()))
    # Missing creator metadata cannot establish independence. A prior source
    # without a creator therefore remains an explicit limitation.
    ids={k:set().union(*(coded[i] for i in g)) for k,g in groups.items()}
    result={}
    for key,names in groups.items():
        result[key]=dict(recordings=len(names),creators=len(ids[key]),
                         without_unique_creator=sum(len(coded[i])!=1 for i in names))
    result['first_seen_in_development']=len(ids['development'] & ids['first'])
    result['first_seen_in_previous']=len(ids['previous'] & ids['first'])
    result['development_seen_in_previous']=len(ids['previous'] & ids['development'])
    dev=groups['development']
    mapping={i:min((j for j in dev if coded[i] & coded[j]),default=i) for i in dev}
    if (mapping!=read('home32-groups') or result['previous']['creators']!=170
            or result['development']['creators']!=116 or result['first']['creators']!=104
            or result['first_seen_in_development']!=6):
        raise ValueError('Use the original raw annotation tables of all three archives')
    if second:
        overlap=ids['second'] & (ids['development'] | ids['first'] | ids['previous'])
        if (overlap or result['second']['without_unique_creator'] or
                len(ids['second'])!=len(groups['second'])):
            raise ValueError('Unverified or overlapping creator in second test')
        result['second_seen_in_previous_or_first_or_development']=len(overlap)
    return result


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('files',type=Path,nargs=3,help='annotations_raw.csv from train, val and test')
    parser.add_argument('--first-only',action='store_true')
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    result=audit(args.files,second=not args.first_only)
    text=json.dumps(result,indent=2,sort_keys=True)
    if args.output:
        args.output.write_text(text+'\n',encoding='utf8')
    print(text)
