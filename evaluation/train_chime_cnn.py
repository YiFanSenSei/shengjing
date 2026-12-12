"""Train a small multiple-instance CNN directly on causal log-mel frames."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import time

os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
os.environ.setdefault('OPENBLAS_NUM_THREADS', '1')
os.environ.setdefault('TF_NUM_INTRAOP_THREADS', '5')
os.environ.setdefault('TF_NUM_INTEROP_THREADS', '1')
import numpy as np
import tensorflow as tf

from chime_mel import BLOCKS, BANDS, filename, normalize, windows
from room_audio import HERE, records
from room_validation import metrics

SEED = 70428
TARGETS = ('doorbell', 'alarm')
BAG = 4
BATCH = 64
CHECKPOINTS = (6, 12, 18, 24)


def source_rows(audit):
    rows = records()
    folds = json.loads((HERE/'room-folds.json').read_text(encoding='utf8'))
    changes = json.loads(audit.read_text(encoding='utf8'))
    corrections = {r['id']: r['action'] for r in changes}
    if (len(corrections) != len(changes) or not set(corrections) <= {r['id'] for r in rows}
            or not set(corrections.values()) <= {'control', 'exclude'}):
        raise ValueError('Invalid audit')
    for r in rows:
        if r['split'] != 'train':
            raise ValueError('Unexpected split')
        change = corrections.get(r['id'])
        if change != 'exclude':
            yield r, change or r['label'], folds[r['id']]


def cached(folder, r):
    with np.load(filename(folder, r), allow_pickle=False) as f:
        sizes, mel = f['sizes'], f['mel']
    if (len(sizes) != (5 if r['label']=='knock' else 16) or sizes.min()<BLOCKS
            or mel.shape != (sum(sizes), BANDS) or not np.isfinite(mel).all()):
        raise ValueError('Bad cache for ' + r['id'])
    return np.split(mel, np.cumsum(sizes)[:-1])


def anchors(m):
    # Whole-file tags do not tell us when the sound occurred. Cover the
    # entire clip in thirds. The fourth slot is randomized by the sampler.
    band = m.max(axis=1)
    contrast = band - m.mean(axis=1)
    novelty = np.maximum(0, band - np.roll(band, 1))
    energy = band + .45*contrast + .25*novelty
    starts = np.arange(0, len(m)-BLOCKS+1, 5)
    focus = starts + BLOCKS - 14
    strength = np.maximum.reduce([energy[(focus+i).clip(0,len(m)-1)] for i in range(-2,3)])
    result = [starts[p[np.argmax(strength[p])]] for p in np.array_split(np.arange(len(starts)), 3)]
    result.append(0)  # overwritten by the uniformly sampled window on every step
    return result


def data(folder, rows):
    sizes = Counter()
    blocks, offsets, truth = [], [], []
    at = 0
    for r, label in rows:
        sizes[label] += 1
        for m in cached(folder,r):
            blocks.append(m)
            index = np.array(anchors(m)) + at
            offsets.append([index, np.full(BAG, at), np.full(BAG, at+len(m)-BLOCKS)])
            at += len(m)
            truth.append([label==target for target in TARGETS])
    print('Sources', dict(sizes), 'bags', len(offsets), 'windows', sum((len(m)-BLOCKS)//5+1 for m in blocks), flush=True)
    return np.concatenate(blocks), np.asarray(offsets), np.array(truth, dtype=np.float32)


def build():
    layers = tf.keras.layers
    x = inputs = layers.Input((BLOCKS, BANDS, 1), name='logmel')
    for i, count in enumerate((12, 20, 32, 48)):
        x = layers.Conv2D(count, (5,5) if not i else (3,3), strides=2,
                          padding='same', use_bias=False, kernel_initializer='he_normal')(x)
        x = layers.BatchNormalization(momentum=.92)(x)
        x = layers.ReLU()(x)
    x = layers.Concatenate()([layers.GlobalAveragePooling2D()(x),layers.GlobalMaxPooling2D()(x)])
    x = layers.Dropout(.22)(x)
    outputs = layers.Dense(2, name='bell_clock')(x)
    return tf.keras.Model(inputs, outputs)


def predict(model, mel):
    all_windows = np.concatenate([windows(m) for m in mel])
    logits = np.concatenate([model(normalize(all_windows[i:i+256])[...,None], training=False).numpy()
                             for i in range(0,len(all_windows),256)])
    return np.split(logits, np.cumsum([len(windows(m)) for m in mel])[:-1])


def validate(model, folder, rows):
    mel, labels, conditions = [], [], []
    for r, label in rows:
        for i, m in enumerate(cached(folder,r)):
            if i in (0,2,5):
                mel.append(m)
                labels.append(label)
                conditions.append({0:'clean', 2:'0dB', 5:'filtered'}[i])
    logits = np.stack([s.max(0) for s in predict(model,mel)])
    return [[l,c,*map(float,s)] for l,c,s in zip(labels, conditions, logits)]


def report(rows):
    result = {}
    for c in ('clean','0dB','filtered'):
        group = [r for r in rows if r[1]==c]
        for i, target in enumerate(TARGETS):
            result[target+'/'+c] = metrics([r[0]==target for r in group], [r[2+i] for r in group])
    return result


def train(folder, rows, val, out, epochs):
    tf.keras.utils.set_random_seed(SEED)
    rng = np.random.default_rng(SEED)
    mels, offsets, truth = data(folder, rows)
    model = build()
    weight = tf.constant(np.sqrt((len(truth)-truth.sum(0))/truth.sum(0)), dtype=tf.float32)
    opt = tf.keras.optimizers.AdamW(learning_rate=.002, weight_decay=.001, clipnorm=5)
    print('Parameters',model.count_params(), flush=True)

    @tf.function(reduce_retracing=True)
    def step(x, y):
        with tf.GradientTape() as tape:
            logits = model(x, training=True)
            seq = tf.reshape(logits, [-1, BAG, 2])
            pooled = tf.reduce_logsumexp(seq*2., axis=1)*.5 - .5*tf.math.log(float(BAG))
            loss = tf.reduce_mean(tf.nn.weighted_cross_entropy_with_logits(y, pooled, weight))
        opt.apply_gradients(zip(tape.gradient(loss, model.trainable_weights),model.trainable_weights))
        return loss

    for epoch in range(1,epochs+1):
        start = time.time()
        if epoch in (13,19):
            opt.learning_rate.assign(opt.learning_rate*.35)
        order = rng.permutation(len(truth))
        losses = []
        for lo in range(0, len(order), BATCH):
            idx = order[lo:lo+BATCH]
            at, low, high = offsets[idx].transpose(1,0,2)
            jitter = rng.integers(-9, 10, size=at.shape)
            ix = np.clip(at+jitter,low,high)
            # Vary one of the four instances to expose less salient negatives.
            ix[:, -1] = rng.integers(low[:,-1], high[:,-1]+1)
            x = normalize(mels[ix.reshape(-1,1)+np.arange(BLOCKS)])
            losses.append(float(step(x[...,None],truth[idx])))
        print('Epoch',epoch, 'loss',round(float(np.mean(losses)),5),'seconds',round(time.time()-start,1),flush=True)
        if not val and epoch in CHECKPOINTS and epoch != epochs:
            model.save(out.with_name(out.stem+f'-{epoch}.keras'))
        if val and epoch in CHECKPOINTS:
            scores = validate(model,folder,val)
            print('AP',epoch,[round(r['average_precision'],3) for r in report(scores).values()],flush=True)
            out.with_name(out.stem+f'-{epoch}.json').write_text(json.dumps(scores),encoding='utf8')
    model.save(out)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache',type=Path)
    parser.add_argument('output',type=Path)
    parser.add_argument('--audit',type=Path, default=HERE/'chime-audit.json')
    parser.add_argument('--fold',type=int,choices=range(4))
    parser.add_argument('--epochs',type=int,default=max(CHECKPOINTS))
    args = parser.parse_args()
    rows = list(source_rows(args.audit))
    train(args.cache, [(r,l) for r,l,f in rows if f!=args.fold],
          [(r,l) for r,l,f in rows if f==args.fold], args.output, args.epochs)
