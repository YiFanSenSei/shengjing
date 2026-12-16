"""Paired PCM replay for short impacts and competing alarm/doorbell evidence."""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

import numpy as np

from audio_baseline import DEMAND, MODEL_SHA, digest, mix_at_snr
from continuous_background import ROOT, read_background
from doorbell_probe import load_ogg
from noisy_recognition import source_file

LABELS = ('Knock', 'Doorbell', 'Alarm clock', 'Door', 'Wood', 'Ding-dong')
MODES = ('previous_standard', 'previous_enhanced', 'candidate_standard', 'candidate_enhanced')
KINDS = ('knock', 'doorbell', 'alarm')
CONDITIONS = ('clean', '10dB', '0dB')


def classifier(model):
    import tensorflow as tf
    if digest(model) != MODEL_SHA:
        raise ValueError('Unexpected model')
    with zipfile.ZipFile(model) as archive:
        labels = archive.read('yamnet_label_list.txt').decode().splitlines()
    selected = [labels.index(name) for name in LABELS]
    interpreter = tf.lite.Interpreter(model_path=str(model), num_threads=2)
    interpreter.allocate_tensors()
    inp = interpreter.get_input_details()[0]['index']
    out = interpreter.get_output_details()[0]['index']

    def score(audio):
        scores = []
        for end in range(16000, len(audio)+1, 4000):
            interpreter.set_tensor(inp, audio[end-15600:end])
            interpreter.invoke()
            scores.append(interpreter.get_tensor(out)[0, selected])
        return np.asarray(scores, dtype='>f4')
    return score


def sources(downloads, rows, backgrounds, fetch):
    rings = {}
    for row in rows:
        audio = load_ogg(source_file(downloads, row, fetch))[0]
        if row['split'] == 'fresh' and row['label'] in ('alarm', 'doorbell'):
            rings.setdefault(row['label'], []).append((row['id'],audio))
        seed = int(hashlib.sha256(row['id'].encode()).hexdigest()[:12], 16)
        bg = list(backgrounds.values())[seed % len(backgrounds)]
        offset = seed % (len(bg)-len(audio)+1)
        for cond in CONDITIONS:
            x = audio if cond == 'clean' else mix_at_snr(audio,bg[offset:offset+len(audio)],int(cond[:-2]))[0]
            yield row['id']+'/'+cond, np.pad(x,(16000,16000)), row, cond, 0
    for name, audio in backgrounds.items():
        yield name, audio, dict(split='background',label='control'), 'clean', 0
    # Each source contributes its loudest one-second segment. The alarm is then
    # presented three ways with the same preceding bell, independent of predictions.
    def tone(audio):
        blocks = np.pad(audio,(0,(-len(audio))%1600)).reshape(-1,1600)
        peak = int(np.argmax(np.sum(blocks**2,axis=1)))*1600
        start = max(0,min(peak-8000,len(audio)-16000))
        signal = np.pad(audio[start:start+16000],(0,max(0,16000-len(audio))))
        return .12*signal/max(.001,float(np.sqrt(np.mean(signal**2))))
    for (aid,alarm),(bid,bell) in zip(sorted(rings['alarm']),sorted(rings['doorbell'])):
        for gap in (0,1,5):
            x = np.zeros((gap+4)*16000,dtype=np.float32)
            x[16000:32000] += tone(bell)
            start = (1+gap)*16000
            x[start:start+16000] += tone(alarm)
            x /= max(1.,float(abs(x).max())/.999)
            yield aid+'+'+bid+'/'+str(gap),x,dict(split='paired',label='alarm'),str(gap),start//16


def run(downloads, model, fetch):
    manifests = ('recognition-corpus.json','recognition-015-corpus.json','recognition-015-extra.json','recognition-015-frozen.json')
    rows = [r for name in manifests for r in json.loads(Path(__file__).with_name(name).read_text())]
    if len({r['sha256'] for r in rows}) != len(rows):
        raise ValueError('Duplicate recording')
    score = classifier(model)
    backgrounds = {k:read_background(downloads,k) for k in DEMAND}
    tracks = {}
    with tempfile.TemporaryDirectory() as temp:
        core = ROOT/'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac','-encoding','UTF-8','-d',temp,core/'Policy.java',core/'KnockImpacts.java',
                        core/'ImpactGuard.java',core/'ImpactGuardWeights.java',
                        ROOT/'evaluation/ImpactReplay.java'],check=True)
        output = Path(temp)/'alerts.tsv'
        with output.open('wb') as log, subprocess.Popen(['java','-cp',temp,'ImpactReplay'],
                stdin=subprocess.PIPE,stdout=log) as proc:
            try:
                for key, audio, row, condition, onset in sources(downloads,rows,backgrounds,fetch):
                    tracks[key] = (row,condition,onset)
                    name = key.encode('ascii')
                    stream = proc.stdin
                    stream.write(struct.pack('>B',len(name))+name+struct.pack('>I',len(audio)))
                    stream.write(audio.astype('>f4').tobytes())
                    stream.write(score(audio).tobytes())
            finally:
                proc.stdin.close()
            if proc.wait():
                raise RuntimeError('Java replay failed')
        events = defaultdict(list)
        for line in output.read_text().splitlines():
            key,mode,kind,at = line.split('\t')
            events[key,MODES[int(mode)],kind.lower()].append(int(at))
    counts = {}
    fresh = {}
    for key,(r,c,onset) in tracks.items():
        split,truth = r['split'],r['label']
        for mode in MODES:
            for kind in KINDS:
                if split in ('eval','val') and kind=='alarm':continue
                if split=='paired' and kind!='alarm':continue
                alerts = [t for t in events[key,mode,kind] if t>=onset]
                group = counts.setdefault(split,{}).setdefault(c,{}).setdefault(kind,{})
                v = group.setdefault(mode,dict(pos=0,hits=0,neg=0,wrong_clips=0,wrong_alerts=0,bell_as_alarm=0))
                positive = kind==truth
                v['pos' if positive else 'neg'] += 1
                v['hits' if positive else 'wrong_clips'] += bool(alerts)
                if not positive:v['wrong_alerts'] += len(alerts)
                if truth=='doorbell' and kind=='alarm':v['bell_as_alarm'] += bool(alerts)
                if kind=='alarm':
                    pending=[t for t in events[key,mode,'uncertain_ring'] if t>=onset]
                    for name,value in (('uncertain_alerts',len(pending)),('true_alarm_uncertain_only',int(positive and bool(pending) and not alerts)),
                                       ('bell_uncertain_only',int(truth=='doorbell' and bool(pending) and not alerts))):
                        v[name]=v.get(name,0)+value
                    if split in ('fresh','additional','frozen') and mode in ('previous_enhanced','candidate_enhanced'):
                        fresh.setdefault(key,dict(subgroup=r['subgroup'],label=truth)).setdefault(mode,{})['uncertain_ring']=pending
                if split in ('fresh','additional','frozen') and mode in ('previous_enhanced','candidate_enhanced'):
                    fresh.setdefault(key,dict(subgroup=r['subgroup'],label=truth)).setdefault(mode,{})[kind]=alerts
    return dict(model_sha256=MODEL_SHA,source_counts={k:sum(r['split']==k for r in rows)
                for k in sorted({r['split'] for r in rows})},results=counts,fresh_by_clip_ms=fresh)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    for name in ('downloads','model','output'):parser.add_argument(name,type=Path)
    parser.add_argument('--fetch',action='store_true')
    args=parser.parse_args()
    args.output.write_text(json.dumps(run(args.downloads,args.model,args.fetch),indent=1)+'\n',encoding='utf8')
