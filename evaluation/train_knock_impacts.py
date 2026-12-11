"""Fit the small paired-impact classifier from the pinned CC0 training recordings."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit

from audio_baseline import DEMAND, mix_at_snr
from continuous_background import read_background
from doorbell_probe import load_ogg
from noisy_recognition import source_file


def pair_features(audio):
    blocks = audio[:len(audio)//160*160].reshape(-1,160)
    energy = np.mean(blocks*blocks,axis=1,dtype=np.float64)+1e-10
    windows = np.lib.stride_tricks.sliding_window_view(np.pad(energy,(6,6),mode='edge'),13)
    center = windows[:,6]
    flanks = np.maximum(windows[:,:4].mean(1),windows[:,9:].mean(1))
    peaks = np.flatnonzero((center>=windows[:,5]) & (center>windows[:,7]) & (center>2.5*flanks))
    peaks = peaks[(peaks>=6) & (peaks<len(blocks)-6)]
    pulses = blocks[peaks]
    descriptors = [
        np.log(.002+np.mean((pulses[:,lag:]-pulses[:,:-lag])**2,axis=1)/energy[peaks])
        for lag in (1,2,4,8,16,32,64)
    ]
    descriptors.extend(np.clip(np.log(energy[peaks+i]/energy[peaks]),-6,3) for i in (-4,-2,-1,1,2,4))
    shapes = np.stack(descriptors,axis=1)
    pairs = []
    for j, at in enumerate(peaks):
        first,last = np.searchsorted(peaks,at-60),np.searchsorted(peaks,at-8,side='right')
        for i in range(first,last):
            left,right = energy[peaks[i]],energy[at]
            if min(left,right)>=.12*max(left,right):
                pairs.append(np.r_[.5*(shapes[i]+shapes[j]),np.abs(shapes[i]-shapes[j])])
    return np.asarray(pairs,dtype=np.float32).reshape(-1,26)


def train(downloads,fetch):
    rows = json.loads(Path(__file__).with_name('knock-training-cc0.json').read_text())
    backgrounds = [read_background(downloads,k) for k in DEMAND]
    bags, labels = [], []
    for row in rows:
        if row['license']!='CC0-1.0' or row['split']!='train':
            raise ValueError('Unexpected training record')
        audio = load_ogg(source_file(downloads,row,fetch))[0]
        seed = int(hashlib.sha256(row['id'].encode()).hexdigest()[:12],16)
        bg = backgrounds[seed%len(backgrounds)]
        offset = seed%(len(bg)-len(audio)+1)
        for snr in (None,10,0):
            x = audio if snr is None else mix_at_snr(audio,bg[offset:offset+len(audio)],snr)[0]
            bag = pair_features(np.pad(x,(16000,16000)))
            if len(bag):
                bags.append(bag)
                labels.append(row['label']=='knock')
    y = np.array(labels,dtype=float)
    weight = np.where(y,.5/y.sum(),.5/(1-y).sum())
    coefficients = np.zeros(27)
    for step in range(10):
        # File labels identify a bag, not the exact impacts. Mine one
        # representative pair per bag, including hard pairs in negative clips.
        x = np.stack([b.mean(0) if step==0 else b[np.argmax(b@coefficients[:-1])] for b in bags])
        def loss(params):
            slopes = params[:-1]
            logits = x@slopes+params[-1]
            residual = (expit(logits)-y)*weight
            value = weight@(np.logaddexp(0,logits)-y*logits)+.025*(slopes@slopes)
            return value,np.r_[x.T@residual+.05*slopes,residual.sum()]
        result = minimize(loss,coefficients,jac=True,method='L-BFGS-B')
        if not result.success:raise RuntimeError(result.message)
        coefficients = result.x
    return coefficients


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('downloads',type=Path)
    parser.add_argument('--fetch',action='store_true')
    args=parser.parse_args()
    print(json.dumps(train(args.downloads,args.fetch).tolist()))
