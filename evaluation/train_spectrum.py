"""Train the 1.5 second causal spectrum model. Only training clips generate features."""
import argparse
from itertools import islice
import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

from audio_baseline import DEMAND
from continuous_background import read_background
from ring_replay import frame_extractor, validation
from train_ring import HERE, chime_library
from train_specialist import training, shifted
from transfer_audio import manifest, sources


EDGES = np.array([15,19,23,27,31,35,40,45,50,56,63,71,80,90,101,113,127,
                  143,160,180,202,227,255,286,320])


def additional_training(original):
    rows = json.loads((HERE/'spectrum-training.json').read_text(encoding='utf8'))
    previous = original + manifest(True) + json.loads((HERE/'holdout2.json').read_text(encoding='utf8'))
    for name in ('holdout21','holdout22','holdout24','holdout25','holdout26'):
        previous.extend(validation(name))
    authors = {r.get('author','').casefold() for r in previous if r.get('split') != 'train'}
    ids = {r['id'].removeprefix('fs-') for r in previous}
    hashes = {r['sha256'] for r in previous}
    for r in rows:
        key = r['id'].removeprefix('fs-')
        if (r['split'] != 'train' or r['label'] not in ('doorbell','control','alarm')
                or r['license'] not in ('CC0-1.0','CC-BY-3.0','CC-BY-4.0')
                or not all(r.get(k) for k in ('author','title','source'))
                or r['author'].casefold() in authors or key in ids or r['sha256'] in hashes):
            raise ValueError('Invalid spectrum training example: '+key)
        ids.add(key)
        hashes.add(r['sha256'])
    return rows


def spectrum(audio):
    # Same alignment as ChimeContour: first frame contains 19 complete 50 ms
    # blocks. Each new frame adds the five most recent, non-overlapping blocks.
    blocks = audio[800:len(audio)//4000*4000].reshape(-1,800)
    fft = np.fft.rfft(blocks*np.hanning(800),1024,axis=1)[:,15:320]
    return (fft.real**2 + fft.imag**2).astype(np.float32).astype(float)


def features(power):
    def window(a):
        return np.lib.stride_tricks.sliding_window_view(
            np.pad(a,((11,0),(0,0))),30,axis=0)[::5]

    energy = np.maximum(1e-12,power.sum(axis=1))
    bands = np.add.reduceat(power,EDGES[:-1]-15,axis=1)
    concentration = power.max(axis=1)/energy
    bins = power.argmax(axis=1)+15
    pitch = np.sqrt(bins/320)
    raw = np.c_[np.sqrt(bands/energy[:,None]),concentration,pitch,concentration*pitch]
    level = window(np.sqrt(power.max(axis=1))[:,None])[:,0]
    level = level/np.maximum(1e-6,level.max(axis=1,keepdims=True))
    frames = window(raw)*np.sqrt(level)[:,None,:]
    groups = frames.reshape(len(frames),27,6,5).mean(axis=3)
    envelope = level.reshape(len(level),6,5).mean(axis=2)
    delta = np.diff(level,axis=1)
    stats = np.c_[groups.max(axis=2),groups.mean(axis=2),groups.std(axis=2),
                  level.mean(axis=1),level.std(axis=1),delta.max(axis=1),
                  -delta.min(axis=1),np.abs(delta).mean(axis=1),envelope]

    tone = window(bins[:,None])[:,0]
    weight = np.sqrt(level)*np.minimum(1,window(concentration[:,None])[:,0]/.15)
    motion = []
    for lag in (1,4,8,12,16):
        ratio = tone[:,lag:]/np.maximum(tone[:,:-lag],1)
        pair = weight[:,lag:]*weight[:,:-lag]
        for mask in (abs(ratio-1)<.05, (ratio>=.55)&(ratio<.94), (ratio>1.07)&(ratio<1.85)):
            motion.append((pair*mask).mean(axis=1))
        motion.extend([pair.mean(axis=1),np.abs(level[:,lag:]-level[:,:-lag]).mean(axis=1)])
    for mask in (tone<30,(tone>=30)&(tone<85),(tone>=85)&(tone<135),tone>=135):
        motion.extend([(weight*mask).mean(axis=1),(weight*mask).max(axis=1)])
    return np.c_[stats,2*np.stack(motion,axis=1)]


def sample(label, x, cues):
    # Weak labels locate training events only. The spectrum projection uses
    # no YAMNet scores. Its combination with other evidence lives in RingAdvisor.
    seed = np.sqrt(cues[:,:2].max(axis=1)) + .2*np.sqrt(cues[:,2:7].max(axis=1)) + .06*np.sqrt(cues[:,20])
    total = np.cumsum(seed,dtype=float)
    total[4:] -= total[:-4]
    return label == 'doorbell', x, total


def fit(items):
    theta = np.zeros(126)
    for iteration in range(4):
        xs, ys, weights = [], [], []
        for positive, x, seed in items:
            rank = seed if not iteration else x @ theta[:-1]
            if positive and iteration:
                rank = rank + np.minimum(seed,1.5)
            chosen = np.argsort(-rank,kind='stable')[:3 if positive else 5]
            xs.append(x[chosen])
            ys.extend([positive]*len(chosen))
            weights.extend([1/len(chosen)]*len(chosen))
        x = np.concatenate(xs)
        y, w = np.array(ys,dtype=float), np.array(weights)
        w /= np.where(y>0,2*(y@w),2*((1-y)@w))

        def loss(params):
            z = x @ params[:-1] + params[-1]
            d = w*(expit(z)-y)
            reg = .0005
            penalty = reg/2*(params[:-1] @ params[:-1])
            return w@(np.logaddexp(0,z)-y*z)+penalty, np.r_[x.T@d+reg*params[:-1],d.sum()]

        result = minimize(loss,theta,method='L-BFGS-B',jac=True,options={'maxiter':220})
        if not result.success:
            raise ValueError(result.message)
        theta = result.x
    return np.rint(theta*10000).astype(int)


def export(w):
    lines = ['package org.shengjing.core;', '', '/** Generated by evaluation/train_spectrum.py. */',
             'final class SpectrumWeights {', '    private SpectrumWeights() {}',
             '    static final int BIAS = '+str(w[-1])+';', '    static final int[] VALUES = {']
    for i in range(0,125,10):
        lines.append('        '+', '.join(str(v) for v in w[:-1][i:i+10])+',')
    return '\n'.join(lines+['    };','}', ''])


def examples(folder, fetch):
    previous = training()
    extra = additional_training(previous)
    if any(r['split'] != 'train' for r in previous+extra):
        raise ValueError('Only use the training split')
    rooms = {key:read_background(folder,key) for key in DEMAND}
    for rows in (previous,extra):
        for _, audio, r, _, _ in islice(sources(folder,rows,rooms,fetch),3*len(rows)):
            yield r['label'],audio
        yield from shifted(folder,rows,list(rooms.values()),fetch)
    for _, _, label, _, audio in chime_library(list(rooms.values())):
        yield label,audio


def train(folder, model, fetch):
    frames = frame_extractor(model)
    items = []
    for label, audio in examples(folder,fetch):
        cues = np.stack([cue for _,_,cue in frames(audio)])
        items.append(sample(label,features(spectrum(audio)),cues))
    print('Training inputs:',len(items),'positive:',sum(item[0] for item in items))
    return export(fit(items))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--fetch',action='store_true')
    args = parser.parse_args()
    args.output.write_text(train(args.downloads,args.model,args.fetch),encoding='utf8')
