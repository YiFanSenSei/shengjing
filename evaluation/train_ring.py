"""Train the causal five-window ring classifier. Only explicit training records are permitted."""
import argparse
import json
import zipfile
from itertools import islice
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import expit
from scipy.ndimage import maximum_filter1d

from audio_baseline import DEMAND, MODEL_SHA, digest, mix_at_snr
from continuous_background import read_background
from transfer_audio import manifest, sources

HERE = Path(__file__).resolve().parent
NAMES = ['Doorbell','Ding-dong','Ding','Glockenspiel','Mallet percussion','Chime','Tubular bells','Alarm clock','Alarm','Telephone','Bicycle bell','Ringtone','Beep, bleep','Buzzer','Telephone bell ringing','Clang','Cowbell','Church bell','Wind chime','Music','Bell','Marimba, xylophone','Clock','Speech','Door','Glass','Jingle, tinkle','Keyboard (musical)','Mechanisms','Silence','Bicycle','Sidetone']


def training_sources():
    extra = json.loads((HERE / 'ring-training.json').read_text(encoding='utf8'))
    training = [r for r in manifest(True) if r['split'] == 'train'] + extra
    for r in extra:
        if (r['split'] != 'train' or r['license'] not in ('CC0-1.0', 'CC-BY-3.0', 'CC-BY-4.0')
                or not all(r[k] for k in ('source', 'title', 'author'))):
            raise ValueError('Incomplete ring training record')
    if len({r['sha256'] for r in training}) != len(training):
        raise ValueError('Duplicate training recording')
    return training


def classifier(model):
    import tensorflow as tf
    if digest(model) != MODEL_SHA:
        raise ValueError('Wrong YAMNet graph')
    with zipfile.ZipFile(model) as archive:
        labels = archive.read('yamnet_label_list.txt').decode().splitlines()
    idx = [labels.index(name) for name in NAMES]
    engine = tf.lite.Interpreter(model_path=str(model), num_threads=2)
    engine.allocate_tensors()
    inp = engine.get_input_details()[0]['index']
    out = engine.get_output_details()[0]['index']

    def run(audio):
        result = []
        for end in range(16000, len(audio)+1, 4000):
            engine.set_tensor(inp, audio[end-15600:end])
            engine.invoke()
            result.append(engine.get_tensor(out)[0, idx])
        return np.stack(result)
    return run


def chime_library(backgrounds):
    """Synthetic descending pairs and matched non-paired notes for training only."""
    rng=np.random.default_rng(2107)
    for i in range(80):
        f0=rng.uniform(380,1150)
        gap=rng.uniform(.22,.83)
        pitch=2**(-rng.uniform(2,7)/12)
        ratios=rng.choice([[1,2,3,4],[1,2.756,5.405,8.93],[1,2.04,3.1,4.2],[1,1.003,2.67,5.16]])
        amps=np.r_[1,rng.uniform(0,.42,3)]
        decay=rng.uniform(.13,.68)
        gain=rng.uniform(.09,.5)
        def note(hz, offset):
            t=np.arange(64000)/16000-offset
            z=np.maximum(t,0)
            sound=sum(a*np.sin(2*np.pi*hz*k*z)*np.exp(-z*k**.5/decay)
                      for k,a in zip(ratios,amps) if k*hz<7500)
            return sound*gain*(1-np.exp(-z*300))
        start=rng.uniform(.8,1.05)
        first=note(f0,start)
        second=note(f0*pitch,start+gap)*rng.uniform(.62,1.18)
        room=backgrounds[i%len(backgrounds)]
        at=rng.integers(len(room)-len(first))
        for label,signal in [('doorbell',first+second),('control',first)]:
            # Only one copy per pair at the same preassigned level.
            x=signal.astype(np.float32)
            if i%3:x=mix_at_snr(x,room[at:at+len(x)],10 if i%3==1 else 0)[0]
            yield 'train','synth-'+str(i)+'-'+label,label,'pair',x


def record(label, y):
    # Causal maxima and means of each score. Early windows are padded with zeros.
    peak = maximum_filter1d(y, size=5, axis=0, origin=2, mode='constant')
    total = np.cumsum(y, axis=0)
    total[5:] -= total[:-5]
    x = np.c_[np.sqrt(peak), np.sqrt(total/5)]
    chime = np.max(y[:, :2], axis=1)
    seed = maximum_filter1d(chime, size=5, origin=2, mode='constant')
    moving = np.cumsum(chime)
    moving[5:] -= moving[:-5]
    ranking = seed + moving/5 + np.max(peak[:, 2:7], axis=1)*.08
    return label == 'doorbell', x, ranking


def fit(items):
    # Clip-level labels. Mine two strongest windows per source/mix for five rounds.
    theta = np.zeros(2*len(NAMES)+1)
    for iteration in range(5):
        xs, ys, weights = [], [], []
        for positive, x, seed in items:
            ranking = seed if iteration == 0 else x @ theta[:-1]
            chosen = np.argsort(-ranking, kind='stable')[:2]
            xs.append(x[chosen])
            ys.extend([positive]*len(chosen))
            weights.extend([1/len(chosen)]*len(chosen))
        x = np.concatenate(xs).astype(float)
        y, w = np.array(ys, dtype=float), np.array(weights)
        w /= np.where(y > 0, 2*(y @ w), 2*((1-y) @ w))

        def loss(params):
            logits = x @ params[:-1] + params[-1]
            delta = w * (expit(logits) - y)
            reg = .001
            penalty = reg/2 * (params[:-1] @ params[:-1])
            return w @ (np.logaddexp(0, logits) - y*logits) + penalty, np.r_[x.T @ delta + reg*params[:-1], delta.sum()]

        result = minimize(loss, theta, method='L-BFGS-B', jac=True, options={'maxiter':250})
        if not result.success:
            raise ValueError(result.message)
        theta = result.x
    return np.rint(theta*10000).astype(int)


def export(weights):
    code = ['package org.shengjing.core;', '', '/** Generated by evaluation/train_ring.py. */',
            'final class RingWeights {', '    private RingWeights() {}', '    static final String[] LABELS = {']
    for i in range(0,len(NAMES),4):
        code.append('        ' + ', '.join(json.dumps(n) for n in NAMES[i:i+4])+',')
    code += ['    };', '    static final int BIAS = '+str(weights[-1])+';', '    static final int[] VALUES = {']
    for i in range(0,len(weights)-1,8):
        code.append('        '+', '.join(str(v) for v in weights[i:i+8])+',')
    return '\n'.join(code+['    };','}', ''])


def train(folder, model, fetch=False):
    infer = classifier(model)
    rooms = {key:read_background(folder,key) for key in DEMAND}
    rows = training_sources()
    audio = islice(sources(folder, rows, rooms, fetch), 3*len(rows))
    samples = [record(r['label'], infer(a)) for _, a, r, _, _ in audio]
    samples.extend(record(label, infer(a)) for _, _, label, _, a in chime_library(list(rooms.values())))
    return export(fit(samples))


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg,type=Path)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    args.output.write_text(train(args.downloads, args.model, args.fetch), encoding='utf8')
