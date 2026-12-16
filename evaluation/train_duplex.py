"""Train two causal time-delay networks with interval and bag supervision.

Every augmented view follows the fold of its source. The wave branch is
independent at inference: it only sees the previous and current spectral
blocks. The second branch operates on the fixed YAMNet embedding and cues.
A response on a negative recording is penalized even if it occurs only once.
"""
import argparse
from pathlib import Path

import numpy as np

import duplex_audio
import train_residence

WIDTH = 154


def read(folder):
    columns = []
    for row in train_residence.sources():
        label = row.get('audited_label', row['label'])
        home = row['author_group'].startswith('home/')
        views = duplex_audio.HOME if home else duplex_audio.ROOM
        with np.load(folder / (row['id']+'.npz'), allow_pickle=False) as z:
            size = z['size']
            v = z['view']
            x, y, e, valid = z['wave'], z['y'], z['e'], z['active']
            n = sum(size)
            expected = [i for i in views if row['label'] != 'knock' or i < 5]
            if (not np.array_equal(v, expected) or z['sha'] != row['sha256']
                    or e.shape != (n, 1024) or y.shape != (n, 32) or x.shape != (n, WIDTH)
                    or valid.shape != (n,) or not np.isfinite(x).all()
                    or not (y.min() >= 0 and y.max() <= 1) or min(size) < 4):
                raise ValueError('Broken cache for ' + row['id'])
            for j, (a, b) in enumerate(zip(np.cumsum(size)-size, np.cumsum(size))):
                columns.append((row['id'], row['fold'], label, home, v[j],
                                x[a:b], y[a:b], e[a:b], valid[a:b]))
    return columns


def examples(rows, fold):
    """One entry per recording/view. Timing jitter is relative to clean onset."""
    for key, f, label, home, j, x, y, e, active in rows:
        if f == fold:
            continue
        target = np.array([label == k for k in ('doorbell', 'alarm', 'knock')], 'f')
        p = np.sqrt(y)
        hint = p[:, :2].max(1) + .35*p[:, 2:7].max(1) + .24*p[:, [13, 20]].max(1)
        if label == 'alarm':
            hint = p[:, 7] + .35*p[:, [8, 12, 22]].max(1)
        if label == 'knock':
            hint = p[:, 24]
        hint = np.convolve(hint, [.45, .35, .20])[:len(x)]
        if not j:
            clean = np.argmax(np.where(active, hint, -1))/len(x)
        times = np.arange(len(x))
        prior = hint + .35*np.exp(-.16*(times-clean*len(x))**2)
        peak = np.where(active, prior, -100).argmax()
        prior = .5*prior + .35*np.exp(-.35*(times-peak)**2)
        outside = home & (label == 'doorbell') & (times > 3) & ~(
            np.convolve(active, np.ones(7))[:len(x)] > 0)
        # The independent path never receives the event labels or priors as inputs.
        z = e.astype('f')
        z *= 8/np.maximum(1, np.linalg.norm(z, axis=1, keepdims=True))
        weight = (2.8 if not j else 1.) * (1.7 if home else 1.)
        if label == 'alarm':
            weight *= 1.55
        yield (np.column_stack((x, z, 4*p)),
               np.column_stack((active, outside, prior, np.ones(len(x)))).astype('f'),
               np.r_[target, np.float32(weight)])


def train(rows, fold, epochs, out, seed=704):
    import tensorflow as tf
    tf.keras.utils.set_random_seed(seed)
    rng = np.random.default_rng(seed)
    data = sorted(examples(rows, fold), key=lambda r: len(r[0]))
    starts = np.cumsum([len(a[0]) for a in data])
    print(fold, len(data), starts[-1], flush=True)
    sample = np.vstack([a[0][::3, :WIDTH] for a in data])
    mean = sample.mean(0)
    scale = .45/np.maximum(.055, sample.std(0))
    for inp, mask, label in data:
        inp[:, :WIDTH] = np.clip((inp[:, :WIDTH]-mean)*scale, -2.5, 2.5)
    def layer(d, h):
        return [tf.Variable(tf.random.normal([d, h], stddev=(1.6/d)**.5)), tf.Variable(tf.zeros([h]))]
    def branch(d, h):
        return layer(d, h) + layer(h*3, 28) + layer(28*3, 20) + layer(20, 3)
    wave, other = branch(WIDTH, 40), branch(1056, 36)
    parameters = wave + other
    opt = tf.keras.optimizers.AdamW(learning_rate=.0035, weight_decay=.013, clipnorm=2.)
    opt.build(parameters)

    def predict(x, weights):
        def dense(a, index):
            return tf.matmul(a, weights[index]) + weights[index+1]
        def delay(a, gap):
            old = tf.pad(a, [[0, 0], [gap*2, 0], [0, 0]])
            return tf.concat([a, old[:, gap:-gap], old[:, :-2*gap]], -1)
        a = tf.nn.relu(dense(tf.nn.dropout(x, .19), 0))
        b = tf.nn.relu(dense(tf.nn.dropout(delay(a, 1), .17), 2))
        c = tf.nn.relu(dense(tf.nn.dropout(delay(b, 3), .14), 4))
        return dense(c, 6)

    def loss(pred, info, target, anchor):
        active, outside, prior, valid = tf.split(info, 4, -1)
        y = target[:, None, :3]
        prior = tf.where(active > 0, prior, -100.)
        alignment = anchor*(prior-tf.reduce_max(prior, 1, keepdims=True))
        mask = tf.where(y > 0, alignment, (valid-1)*1000.)
        logits = pred+mask
        focus = tf.stop_gradient(tf.nn.softmax(logits*2., 1))
        best = tf.reduce_sum(focus*pred, 1)
        cost = tf.nn.sigmoid_cross_entropy_with_logits(labels=target[:, :3], logits=best)
        # Control isolated peaks elsewhere in the same residential recording.
        extra = tf.reduce_max(pred[:, :, 0]+(outside[:, :, 0]-1)*1000., 1)
        weight = (1.+target[:, :3]*[1.7, 4., 3.])*[1., .42, .32]
        return tf.reduce_mean(target[:, 3]*(tf.reduce_sum(cost*weight, 1)+.45*tf.nn.softplus(extra)))

    @tf.function(input_signature=[tf.TensorSpec([None, None, 1210], tf.float32),
                                  tf.TensorSpec([None, None, 4], tf.float32),
                                  tf.TensorSpec([None, 4], tf.float32),
                                  tf.TensorSpec([], tf.float32)])
    def step(x, info, target, anchor):
        with tf.GradientTape() as tape:
            a = predict(x[:, :, :WIDTH], wave)
            b = predict(x[:, :, WIDTH:], other)
            cost = loss(a, info, target, anchor) + loss(b, info, target, anchor)
            cost += .45*loss(.32*a+.68*b, info, target, anchor)
        opt.apply_gradients(zip(tape.gradient(cost, parameters), parameters))
        return cost

    for epoch in range(1, epochs+1):
        if epoch in (15, 23):
            opt.learning_rate.assign(opt.learning_rate*.42)
        buckets = [rng.permutation(k) for k in np.array_split(np.arange(len(data)), 12)]
        batches = [b[i:i+56] for b in buckets for i in range(0, len(b), 56)]
        costs = []
        for slot in rng.permutation(len(batches)):
            indices = batches[slot]
            limit = len(data[max(indices)][0])
            x = np.zeros((len(indices), limit, 1210), 'f')
            info = np.zeros((len(indices), limit, 4), 'f')
            target = np.zeros((len(indices), 4), 'f')
            for i, ix in enumerate(indices):
                a, b, c = data[ix]
                x[i, :len(a)], info[i, :len(a)], target[i] = a, b, c
            costs.append(step(x, info, target, float(max(1.6, 11-epoch))).numpy())
        print(fold, epoch, round(float(np.mean(costs)), 4), flush=True)
        if epoch in (8, 14, 20, 26, epochs):
            out.mkdir(exist_ok=True, parents=True)
            np.savez(out/f'fit{fold}_{epoch}.npz', mean, scale, *[p.numpy() for p in parameters])


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('cache', type=Path)
    cli.add_argument('output', type=Path)
    cli.add_argument('--fold', type=int, default=-1, choices=range(-1, 4))
    cli.add_argument('--epochs', type=int, default=26)
    args = cli.parse_args()
    train(read(args.cache), args.fold, args.epochs, args.output)
