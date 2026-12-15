"""One recording per credited or pseudonymous original creator.

Each class of controls is scored separately. Entry-bell proxies also remain
separate from explicit doorbells, even though both share one app event kind.
"""
from collections import Counter
import argparse
import json
from pathlib import Path
import tempfile
import sys

if __package__:
    from . import split_audit
else:
    import split_audit


def sources():
    cohorts=split_audit.pools()
    flat=[r for k,v in cohorts.items() if k!='second' for r in v]
    prior={r['group'] for r in flat if r.get('group')}
    rows=cohorts['second']
    if prior & {r['group'] for r in rows}:
        raise ValueError('Repeated public group')
    if (Counter(x['split'] for x in rows)!={'train':87,'test':19}
            or split_audit.read('split33-audit')['second']!=dict(
                recordings=len(rows),creators=len(rows),without_unique_creator=0)):
        raise ValueError('Unexpected cohort or incomplete annotation audit')
    return rows


def summarize(rows, manifest):
    import contrast_replay
    import timed_replay
    if len(rows)!=len(manifest):
        raise ValueError('Missing sources')
    refs={}
    for (group,key,label,condition,_,tracks),r in zip(rows,manifest,strict=True):
        if ((group,key,label,condition)!=(r['subgroup'],r['id'],r['label'],'clean')
                or len(tracks)!=2):
            raise ValueError('Output does not match the released order')
        if label!='control':
            refs[(group,key)]=(label,r['intervals_ms'])
    result=contrast_replay.summarize_recovery(rows)
    result['timed']=timed_replay.compare(rows,refs)
    result['passed'] &= result['timed']['passed']
    result['strata']={group:contrast_replay.summarize([r for r in rows if r[0]==group])['by_label']
                      for group in sorted({x[0] for x in rows})}
    result['traces']=[dict(id=k,samples=n,before=t[0],after=t[1]) for _,k,_,_,n,t in rows]
    result['selection_sha256']=split_audit.LOCK33
    return result


def main():
    cli=argparse.ArgumentParser(description=__doc__)
    for key in ('downloads','model','output'):
        cli.add_argument(key,type=Path)
    args=cli.parse_args()
    if str(split_audit.HERE) not in sys.path:
        sys.path.insert(0,str(split_audit.HERE))
    import ring_replay as replay
    import numpy as np
    manifest=sources()

    def audio():
        for r in manifest:
            pcm=replay.load_ogg(replay.source_file(args.downloads,r,False))[0]
            yield r['subgroup'],r['id'],r['label'],'clean',np.pad(pcm,(16000,16000))

    with tempfile.TemporaryDirectory() as folder:
        binary=Path(folder)/'home33.bin'
        index=replay.prepare(args.model,[audio()],binary)
        result=summarize(replay.run(binary,index,temporal=True),manifest)
    args.output.write_text(json.dumps(result,indent=2,sort_keys=True)+'\n',encoding='utf8')
    if not result['passed']:
        raise SystemExit('Unexpected change in held-out challenge. Keep the original trace.')


if __name__=='__main__':
    main()
