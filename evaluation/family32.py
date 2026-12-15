"""Paired household replay, including a separate exercise of the Android save gate.

No enrollment examples appear in the positive queries. Fixed historical inputs
may be regenerated with melody_replay.py. The held-out sources are *only*
queried, never used to learn an example or to adjust the decision threshold.
"""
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
    from . import melody_replay as replay
else:
    import melody_replay as replay

HERE, ROOT = replay.HERE, replay.ROOT
BATCHES = replay.BATCHES + (replay.EXTRA,)
ADAPTER = """
package android.content;
public interface SharedPreferences {
    boolean contains(String key);
    String getString(String key, String fallback);
    Editor edit();
    interface Editor {
        Editor remove(String key);
        Editor putString(String key, String value);
        void apply();
    }
}
"""


def first(trace):
    return next((kind for kind, update, _ in trace if not update), 'none')


def summarize_pair(before, after):
    if (before.get('learner'), after.get('learner')) != ('legacy','room'):
        raise ValueError('Expected paired learners')
    if (not before['replay_sha256'] or before['replay_sha256'] != after['replay_sha256']
            or before['profiles'].keys() != after['profiles'].keys()):
        raise ValueError('Audio or enrollment not aligned')
    added = []
    groups = {}
    changes = []
    for home, left in before['profiles'].items():
        right = after['profiles'][home]
        if (left['captures_ms'] != right['captures_ms']
                or left['enrollment']['base'] != right['enrollment']['base']
                or left['group'] != right['group']):
            raise ValueError('Non-melody condition changed')
        if left['enrollment']['melody'] != right['enrollment']['melody']:
            if left['enrollment']['melody'] or not right['enrollment']['melody'].startswith(('rise1,','fade1,')):
                raise ValueError('Previous melody was changed')
            added.append(home)
        training = {r[0] for r in left['captures_ms']}
        for a,b in zip(left['events'],right['events'],strict=True):
            if any(a[k] != b[k] for k in ('source','condition','range_ms','base','generic')):
                raise ValueError('Query mismatch')
            cross = a['source'] not in training
            old, new = first(a['melody']), first(b['melody'])
            for group in ('all', 'other_file' if cross else 'same_file', a['condition']):
                groups.setdefault(group,Counter()).update(
                    trials=1, before=int(old=='doorbell'), after=int(new=='doorbell'),
                    gain=int(old!='doorbell' and new=='doorbell'),
                    loss=int(old=='doorbell' and new!='doorbell'))
            if old != new:
                changes.append(dict(home=home,query=a['source'],span_ms=a['range_ms'],
                                    condition=a['condition'],other_file=cross,before=old,after=new))
    out = dict(replay_sha256=after['replay_sha256'],added=sorted(added),groups=groups,changes=changes)
    for key, report in (('before',before),('after',after)):
        out[key] = {section:report[section]['total'] for section in ('enrollment','negative','unfamiliar')}
    return out


def samples(binary, batches, profiles):
    """Get three four-second PCM examples and the first untouched clean query."""
    import numpy as np
    lessons = {key:[] for key in profiles}
    with binary.open('rb') as data:
        for col in (0,1):
            for batch in batches.values():
                for home, key, label, condition, n in batch[col]:
                    size, = struct.unpack('>i',data.read(4))
                    if n is not None and size!=n:
                        raise ValueError('Wrong query length')
                    take = home in profiles and (not col or (len(lessons[home])==3
                            and condition not in ('10dB','0dB')))
                    if take:
                        raw = np.frombuffer(data.read(size*4),dtype='>f4').astype(np.float32)
                        if col:
                            raw = raw[16000:-16000]
                        if not 0 < len(raw) <= 64000 or not np.isfinite(raw).all():
                            raise ValueError('Invalid gate PCM')
                        pad = 64000-len(raw)
                        lessons[home].append(np.pad(raw,(pad//2,pad-pad//2)))
                    else:
                        data.seek(size*4,1)
                    data.seek(4*replay.FRAME_FLOATS*(size//4000-3),1)
        if data.read(5)!=struct.pack('>i',-1) or any(len(x)!=4 for x in lessons.values()):
            raise ValueError('Incomplete lessons')
    return [(home,str(n),'capture','clean',pcm) for home,tracks in lessons.items()
            for n,pcm in enumerate(tracks)]


def clocks(downloads, rows):
    import numpy as np
    tools = replay.audio_tools()
    for row in rows:
        if row['label']!='alarm':
            continue
        pcm = tools.load_ogg(tools.source_file(downloads,row,False))[0]
        # RealDESED: the first annotated phone ring. Freesound: the clip start.
        start = row.get('intervals_ms',[[0]])[0][0]*16
        section = np.pad(pcm,(16000,128000))[start:start+128000]
        if not section.any() or not np.isfinite(section).all():
            raise ValueError('Empty clock sample')
        yield row['subgroup'],row['id'],'alarm','clean',section


def check_gate(folder, model, lessons, probes, profiles):
    binary = folder/'checks.bin'
    replay.prepare(model,[lessons,probes],binary)
    adapter = folder/'SharedPreferences.java'
    adapter.write_text(ADAPTER,encoding='utf8')
    core = ROOT/'agent/engine/src/main/java/org/shengjing/core'
    phone = ROOT/'apps/phone/src/main/java/org/shengjing/phone/PersonalMelody.java'
    jdk = Path(os.environ['JAVA_HOME'])/'bin' if os.environ.get('JAVA_HOME') else None
    subprocess.run([jdk/'javac' if jdk else 'javac','-encoding','UTF-8','-d',folder,
                    *core.glob('*.java'),adapter,phone,phone.with_name('ToneEvidence.java'),
                    HERE/'FamilyCheckReplay.java'],check=True)
    with binary.open('rb') as stream:
        data = subprocess.check_output([jdk/'java' if jdk else 'java','-cp',folder,
                                       'org.shengjing.phone.FamilyCheckReplay',str(len(profiles)),str(len(probes))],
                                       stdin=stream,text=True).splitlines()
    if not probes or len(data)!=len(profiles)*len(probes) or 'unexpected_lock' in data:
        raise ValueError('Incomplete Android replay')
    results = iter(data)
    homes = {h:{} for h in profiles}
    encoded = {}
    for kind,key,*_ in probes:
        for home in homes:
            status, sep, saved = next(results).partition('\t')
            if status == 'standard':
                if not saved or encoded.setdefault(home, saved) != saved:
                    raise ValueError('Saved lesson depends on the test clock')
            elif sep or status not in ('no_candidate','rejected_capture','review_blocked','clock_unconfirmed',
                                       'preview_verified','preview_simulated_confirmation'):
                raise ValueError('Unexpected save status')
            homes[home].setdefault(kind,Counter())[status] += 1
    return homes, encoded


def challenge(folder, cache, model, downloads, batches, profiles, catalog):
    if str(HERE) not in sys.path:
        sys.path.insert(0,str(HERE))
    import fs32_replay
    import temporal_replay
    real = temporal_replay.home32_sources()
    fs = fs32_replay.manifest()
    for row in real+fs:
        if row['id'] in catalog:
            raise ValueError('Repeated source')
        catalog[row['id']] = ('home32-holdout' if row in real else 'fs32-sources',row['license'])
    cache2 = folder/'sets'
    cache2.mkdir()
    enrollment = {}
    # Keep just the enrollment portion of each historical batch. merge() also
    # checks the complete source index before it discards any old queries.
    for name,(learn,queries) in batches.items():
        enrollment[name] = (learn,queries)
    name = 'sets/extra32'
    indices = replay.prepare(model,[temporal_replay.home32(downloads,real),
                                   fs32_replay.prepare(downloads,False)],cache2/'extra32.bin')
    (cache2/'extra32.json').write_text(json.dumps(indices),encoding='utf8')
    if len(indices)!=len(real)+len(fs):
        raise ValueError('Incomplete household challenge')
    queries = ([],indices)
    head = folder/'head.bin'
    replay.merge(cache,enrollment,head)
    n = sum(len(learn) for learn,_ in batches.values())
    if n!=3*len(profiles):
        raise ValueError('Wrong enrollment count')
    length = n*(4+4*(64000+13*replay.FRAME_FLOATS))
    with head.open('r+b') as out:
        out.seek(length)
        out.truncate()
        with (cache2/'extra32.bin').open('rb') as src:
            import shutil
            shutil.copyfileobj(src,out)
    report = replay.summarize({name:queries},profiles,catalog,replay.java_replay(head,len(profiles)))
    return {k:report[k] for k in ('negative','unfamiliar','negative_changes','unfamiliar_changes')},real+fs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--cache-root',type=Path,help='Use verified features from melody_replay --extra')
    parser.add_argument('--development',action='store_true',help='Exercise save gates with development clocks only')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        folder = Path(tmp)
        cache = args.cache_root or folder
        batches,profiles,catalog = replay.plan(BATCHES)
        if not args.cache_root:
            replay.build(args.downloads,args.model,cache,batches)
        binary = folder/'merged.bin'
        replay.merge(cache,batches,binary)
        inputs = samples(binary,batches,profiles)
        if args.development:
            probes = replay.read(HERE/'home32-dev.json')
            result = {'mode':'development gate only'}
        else:
            with binary.open('rb') as f:
                sha = hashlib.file_digest(f,'sha256').hexdigest()
            def one(legacy):
                out = replay.summarize(batches,profiles,catalog,
                        replay.java_replay(binary,len(profiles),legacy_melody=legacy))
                out.update(learner='legacy' if legacy else 'room',replay_sha256=sha)
                return out
            result = summarize_pair(one(True),one(False))
            challenge_report,probes = challenge(folder,cache,args.model,args.downloads,batches,profiles,catalog)
            result['unseen'] = challenge_report
        tests = list(clocks(args.downloads,probes))
        result['gate'], encoded = check_gate(folder,args.model,inputs,tests,profiles)
        result['gate_clock_files'] = [k for _,k,*_ in tests]
        result['gate_unit'] = 'One clean review per weak lesson set and one 8 s clock. Preview never saved.'
        result['pair_unit'] = 'Pre-screening simulations, all candidates enabled even if a later check blocks saving'
        if not args.development:
            import family_recheck
            result['followup'] = family_recheck.run(
                    folder, args.downloads, args.model, inputs, profiles, result['gate'], encoded)
        args.output.write_text(json.dumps(result,sort_keys=True,indent=2)+'\n',encoding='utf8')
        print('Checked',len(profiles),'lesson sets and',len(tests),'separate alarm recordings')


if __name__=='__main__':
    main()
