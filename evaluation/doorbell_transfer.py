"""Fit and select a small doorbell head on development clips; report the fixed held-out result."""
import argparse
from collections import Counter
import csv
import io
import json
from pathlib import Path
import zipfile

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

from audio_baseline import DEMAND, ESC_SHA, MODEL_SHA, digest, mix_at_snr, read_audio
from continuous_background import read_background

FEATURES = ('Doorbell','Ding-dong','Ding','Door','Bell','Chime','Telephone','Telephone bell ringing',
            'Alarm clock','Buzzer','Ringtone','Bicycle bell','Church bell','Wind chime','Music',
            'Beep, bleep','Clock','Knock','Alarm','Tap')
RULES = [('baseline',.60)] + [('dingdong',t) for t in (.60,.40,.25)] + [
    ('linear',t) for t in (.95,.90,.85,.75,.65)]


def extractor(model):
    import tensorflow as tf
    if digest(model)!=MODEL_SHA:
        raise ValueError('Unexpected phone model')
    with zipfile.ZipFile(model) as z:
        labels=z.read('yamnet_label_list.txt').decode().splitlines()
    cols=[labels.index(label) for label in FEATURES]
    engine=tf.lite.Interpreter(model_path=str(model),num_threads=2)
    engine.allocate_tensors()
    input_id=engine.get_input_details()[0]['index']
    output_id=engine.get_output_details()[0]['index']
    def extract(signal):
        # Isolated clips are inserted between one second of silence on each side.
        padded=np.pad(signal,(16000,16000))
        rows=[]
        for end in range(16000,len(padded)+1,4000):
            engine.set_tensor(input_id,padded[end-15600:end])
            engine.invoke()
            rows.append(engine.get_tensor(output_id)[0,cols])
        return np.stack(rows)
    return extract


def examples(downloads,model):
    from doorbell_probe import load_ogg
    folder=downloads/'fsd-subset'
    manifest=json.loads((folder/'manifest.json').read_text())['clips']
    backgrounds=[read_background(downloads,k) for k in DEMAND]
    extract=extractor(model)
    bags=[]
    for row in manifest:
        path=folder/(row['id']+'.wav')
        if digest(path)!=row['sha256']:
            raise ValueError('Clip digest mismatch')
        signal=load_ogg(path)[0]
        seed=int(row['id'])
        noise=backgrounds[seed%len(backgrounds)]
        start=seed*79999%(len(noise)-len(signal)+1)
        mixed,_=mix_at_snr(signal,noise[start:start+len(signal)],10)
        for condition,audio in [('clean',signal),('noise',mixed)]:
            bags.append((row['split'],condition,'Doorbell' in row['labels'],extract(audio),row['group']))
    esc=downloads/'ESC-50-33c8ce9.zip'
    if digest(esc)!=ESC_SHA: raise ValueError('Unexpected ESC archive')
    used={r['id'] for r in manifest}
    with zipfile.ZipFile(esc) as z:
        meta=next(n for n in z.namelist() if n.endswith('/meta/esc50.csv'))
        prefix=meta.removesuffix('meta/esc50.csv')
        for row in csv.DictReader(io.StringIO(z.read(meta).decode())):
            if row['fold']=='5' and row['src_file'] not in used:
                bags.append(('esc5','clean',False,extract(read_audio(z.read(prefix+'audio/'+row['filename']))),row['category']))
    for k,audio in zip(DEMAND,backgrounds):
        bags.append(('background',k,False,extract(audio),'background'))
    return bags


def fit(bags):
    train=[(truth,np.sqrt(x)) for split,_,truth,x,_ in bags if split=='train']
    y=np.array([truth for truth,_ in train],dtype=float)
    weights=np.where(y==1,.5/y.sum(),.5/(len(y)-y.sum()))
    params=np.zeros(len(FEATURES)+1)
    params[:2]=1
    # One positive label describes a whole clip. Use its most likely window,
    # and the strongest confusable window from each negative clip.
    for _ in range(6):
        x=np.stack([features[np.argmax(features@params[:-1])] for _,features in train])
        def loss(p):
            logits=x@p[:-1]+p[-1]
            residual=weights*(expit(logits)-y)
            cost=weights@(np.logaddexp(0,logits)-y*logits)+.0015*(p[:-1]@p[:-1])
            return cost,np.r_[x.T@residual+.003*p[:-1],residual.sum()]
        updated=minimize(loss,params,jac=True,method='L-BFGS-B')
        if not updated.success: raise ValueError(updated.message)
        params=updated.x
    return params


def counts(rows,rule):
    metrics=Counter(positive=0,negative=0,hits=0,negative_triggers=0)
    for truth,raw,ding,linear in rows:
        hit=raw>=.60 or (rule[0]=='dingdong' and ding>=rule[1]) or (rule[0]=='linear' and linear>=rule[1])
        metrics['positive' if truth else 'negative']+=1
        metrics['hits' if truth else 'negative_triggers']+=int(hit)
    return dict(metrics)


def evaluate(bags):
    params=fit(bags)
    groups={}
    knocks={}
    for split,condition,truth,x,group in bags:
        raw,ding=x[:,:2].max(axis=0)
        linear=float(expit(np.sqrt(x)@params[:-1]+params[-1]).max())
        groups.setdefault((split,condition),[]).append((truth,float(raw),float(max(raw,ding)),linear))
        if split=='eval' and group=='Knock':
            knocks.setdefault(condition,[]).append(float(x[:,FEATURES.index('Knock')].max()))
    def report(split,rule):
        return {cond:counts(rows,rule) for (part,cond),rows in groups.items() if part==split}
    base=RULES[0]
    ref=report('val',base)
    best=base
    best_hits=sum(c['hits'] for c in ref.values())
    for rule in RULES[1:]:
        values=report('val',rule)
        hits=sum(c['hits'] for c in values.values())
        if hits>best_hits and all(c['negative_triggers']<=ref[k]['negative_triggers'] for k,c in values.items()):
            best,best_hits=rule,hits
    result=dict(features=FEATURES,weights=params.tolist(),selected=best,
                validation={str(rule):report('val',rule) for rule in RULES},splits={},
                knock_eval={k:dict(clips=len(v),standard=sum(x>=.60 for x in v),
                                   enhanced=sum(x>=.40 for x in v)) for k,v in knocks.items()})
    for part in ('train','val','eval','esc5','background'):
        result['splits'][part]=dict(baseline=report(part,base),candidate=report(part,best))
    held=result['splits']['eval']
    safeguards=('eval','esc5','background')
    no_extra=all(
        candidate['negative_triggers']<=result['splits'][part]['baseline'][cond]['negative_triggers']
        for part in safeguards for cond,candidate in result['splits'][part]['candidate'].items())
    result['passes_delivery_gate']=no_extra and any(
        candidate['hits']>held['baseline'][cond]['hits'] for cond,candidate in held['candidate'].items())
    return result


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for key in ('downloads','model','output'): p.add_argument(key,type=Path)
    args=p.parse_args()
    result=evaluate(examples(args.downloads,args.model))
    args.output.write_text(json.dumps(result,indent=2),encoding='utf-8')
    print(result['selected'],result['splits']['eval'],result['splits']['esc5'],flush=True)
