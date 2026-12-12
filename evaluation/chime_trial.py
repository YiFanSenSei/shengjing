"""Stream aligned PCM through the exported model and three offline policies."""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct
import subprocess
import tempfile

import numpy as np

from chime_mel import features, normalize, windows
from ring_guard import compare_tracks, regression_free
from ring_replay import HERE, ROOT, blind, development, esc, prepare, digest


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def get_streams(downloads, fetch, history):
    if history:
        yield development(downloads, fetch)
        yield esc(downloads)
        for n in (21,22,24,25,26,27):
            yield blind(downloads, fetch, f'holdout{n}')
    yield blind(downloads, fetch, 'holdout28')


def predictor(model):
    import tensorflow as tf
    lite = tf.lite.Interpreter(model_path=str(model), num_threads=1)
    lite.allocate_tensors()
    x, = lite.get_input_details()
    y, = lite.get_output_details()

    def infer(pcm):
        inputs = normalize(windows(features(pcm)))[...,None]
        result = np.empty((len(inputs),2), dtype='>f4')
        for i, sample in enumerate(inputs):
            lite.set_tensor(x['index'], sample[None])
            lite.invoke()
            result[i] = lite.get_tensor(y['index'])[0]
        return result
    return infer


def replay(batches, model, thresholds):
    infer = predictor(model)
    result = []
    with tempfile.TemporaryDirectory() as temp:
        core = ROOT/'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac','-encoding','UTF-8','-d',temp,*core.glob('*.java'),
                        HERE/'RingReplay.java',HERE/'ChimeReplay.java'],check=True)
        logits = Path(temp)/'predictions.bin'
        command = ['java','-cp',temp,'ChimeReplay',str(logits),
                   str(thresholds['cnn/doorbell']),str(thresholds['cnn/alarm'])]
        for binary, rows in batches:
            with binary.open('rb') as stream, logits.open('wb') as file:
                for *_, n in rows:
                    header = stream.read(4)
                    if struct.unpack('>i',header)[0] != n:
                        raise ValueError('Track length mismatch')
                    pcm = np.fromfile(stream,dtype='>f4',count=n).astype(np.float32)
                    values = infer(pcm)
                    stream.seek(len(values)*(6+1024+32)*4,1)
                    file.write(header)
                    file.write(values.tobytes())
                if stream.read() != struct.pack('>i',-1):
                    raise ValueError('Missing or extra frames')
                file.write(struct.pack('>i',-1))
            with binary.open('rb') as stream:
                lines = subprocess.check_output(command,stdin=stream,text=True).splitlines()
            if len(lines)!=len(rows):
                raise ValueError('Missing results')
            result.extend([*r,json.loads(line)] for r,line in zip(rows,lines))
            print(len(result),'tracks replayed',flush=True)
    return result


def counts(rows, index):
    result = {}
    for group, _, label, condition, _, actions in rows:
        start = 1000*(1+int(condition)) if group=='paired' else 0
        kinds = [kind for kind, update, t in actions[index] if not update and t>=start]
        stats = result.setdefault(label,Counter())
        stats['total'] += 1
        stats['first_'+(kinds[0] if kinds else 'silent')] += 1
        stats['extra_alerts'] += max(len(kinds)-1,0)
    return result


def summarize(rows):
    delta = compare_tracks([(*meta,[actions[0],actions[2]]) for *meta,actions in rows])
    for *_,(before,_,after) in rows:
        if sum(not a[1] for a in after)>sum(not a[1] for a in before) and any(not a[1] for a in before):
            delta['extra_followup'] = delta.get('extra_followup',0)+1
    return dict(combined_changes=delta, regression_free=regression_free(delta),
                **{name:counts(rows,i) for i,name in enumerate(('beta7','cnn','combined'))})


def report(rows, model):
    result = dict(sha256=digest(model), bytes=model.stat().st_size)
    old = [r for r in rows if r[0]!='fresh28']
    fresh = [r for r in rows if r[0]=='fresh28']
    if old:
        result['history'] = summarize(old)
    # A fixed reference for the offline demo. Never use this for user-supplied audio.
    first = {}
    for _, key, _, condition, _, actions in fresh:
        cases = first.setdefault(key,{})
        if condition in cases:
            raise ValueError('Duplicate recording and condition')
        cases[condition] = {name:next((kind for kind, update, _ in track if not update),'silent')
                            for name,track in zip(('beta7','cnn','combined'),actions,strict=True)}
    expected = {r['id'] for r in read(HERE/'holdout28.json')}
    if set(first)!=expected or any(set(cases)!={'clean','10dB','0dB'} for cases in first.values()):
        raise ValueError('Incomplete holdout')
    result['first_by_clip'] = first
    result['fresh28'] = summarize(fresh)
    result['conditions'] = {c:summarize([r for r in fresh if r[3]==c])
                            for c in ('clean','10dB','0dB')}
    return result


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','yamnet','cnn','validation','output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--fetch', action='store_true')
    parser.add_argument('--history', action='store_true')
    parser.add_argument('--details',type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        def batches():
            binary = Path(folder)/'pcm.bin'
            for stream in get_streams(args.downloads,args.fetch,args.history):
                yield binary,prepare(args.yamnet,[stream],binary)
        rows = replay(batches(),args.cnn,read(args.validation)['thresholds'])
    if args.details:
        args.details.write_text(json.dumps(rows),encoding='utf8')
    args.output.write_text(json.dumps(report(rows,args.cnn),indent=2,sort_keys=True)+'\n',encoding='utf8')
