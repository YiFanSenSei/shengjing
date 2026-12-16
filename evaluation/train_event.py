"""CPU training of a causal event reviewer from RC13's frozen feature cache.

Every augmented recording belongs to the same creator fold as the original.
Teacher logits, when provided, are soft labels for an auxiliary objective on
training clips only. Neither the teacher nor its auxiliary head is deployed.
"""
import argparse
from pathlib import Path

import numpy as np
from scipy.special import expit

import export_duplex
import train_duplex

# AudioSet indices for bells, music, mechanisms, telephones and household cues.
TEACH = [0, 92, 137, 152, 178, 180, 200, 201, 202, 203, 205, 206, 207,
         354, 355, 356, 357, 358, 359, 360, 361, 382, 383, 384, 385, 386,
         387, 388, 389, 390, 391, 392]


def teacher_target(folder, key):
    if folder is None:
        return np.zeros(len(TEACH), 'f')
    scores = np.load(folder / (key + '.npy'), allow_pickle=False)
    if scores.ndim != 2 or scores.shape[1] != 527 or not np.isfinite(scores).all():
        raise ValueError('Invalid teacher predictions')
    return expit(scores.max(axis=0)[TEACH] / 1.65).astype('f')


def inputs(e, y):
    z = e.astype('f')
    z *= 10 / np.maximum(1, np.linalg.norm(z, axis=1, keepdims=True))
    return np.column_stack((z, 2*np.sqrt(y))).astype('f')


def bags(rows, teacher=None):
    targets = {}
    result = []
    for key, fold, label, home, view, _, y, e, active in rows:
        if key not in targets:
            targets[key] = teacher_target(teacher, key)
        # One ambiguous frame should not define the target of an entire clip.
        t = np.arange(len(y))
        hints = np.sqrt(y[:, :7].max(1)) + .35*np.sqrt(y[:, [13, 20]].max(1))
        if label == 'alarm':
            hints = np.sqrt(y[:, 7]) + .4*np.sqrt(y[:, [8, 12, 22]].max(1))
        if label == 'knock':
            hints = np.sqrt(y[:, 24])
        hints = np.convolve(hints, [.46, .34, .20])[:len(y)]
        outside = home & (label == 'doorbell') & (t > 3) & ~(
            np.convolve(active, np.ones(7))[:len(y)] > 0)
        mask = np.column_stack((active, outside, hints, np.ones(len(y)))).astype('f')
        weight = (2.5 if not view else 1.) * (1.6 if home else 1.)
        target = [float(label == k) for k in ('doorbell', 'alarm', 'knock')]
        result.append((fold, inputs(e, y), mask, np.array([*target, weight, *targets[key]], 'f')))
    return sorted(result, key=lambda row: len(row[1]))


def train(records, fold, epochs, output, distill):
    import tensorflow as tf
    tf.keras.utils.set_random_seed(1437)
    rng = np.random.default_rng(1437)
    examples = [r[1:] for r in records if r[0] != fold]

    def layer(width, hidden):
        return [tf.Variable(tf.random.normal([width, hidden], stddev=(1.75/width)**.5)),
                tf.Variable(tf.zeros([hidden]))]

    weights = layer(1056, 40) + layer(160, 32) + layer(32, 3)
    auxiliary = layer(32, len(TEACH))
    params = weights + (auxiliary if distill else [])
    opt = tf.keras.optimizers.AdamW(learning_rate=.004, weight_decay=.02, clipnorm=2.)
    opt.build(params)

    @tf.function(input_signature=[tf.TensorSpec([None, None, 1056], tf.float32),
                                  tf.TensorSpec([None, None, 4], tf.float32),
                                  tf.TensorSpec([None, 4+len(TEACH)], tf.float32),
                                  tf.TensorSpec([], tf.float32)])
    def step(x, info, truth, anchor):
        active, outside, hint, valid = tf.split(info, 4, -1)
        with tf.GradientTape() as tape:
            a = tf.nn.relu(tf.matmul(tf.nn.dropout(x, .24), weights[0]) + weights[1])
            a = tf.nn.dropout(a, .14)
            # Compare the last second to the preceding second, retaining the peak.
            h = tf.pad(a, [[0, 0], [7, 0], [0, 0]])
            current = tf.nn.avg_pool1d(h[:, 4:], 4, 1, 'VALID')
            old = tf.nn.avg_pool1d(h[:, :-4], 4, 1, 'VALID')
            peak = tf.nn.max_pool1d(h[:, 4:], 4, 1, 'VALID')
            context = tf.concat([a, current, peak, current-old], 2)
            hidden = tf.nn.relu(tf.matmul(context, weights[2]) + weights[3])
            logits = tf.matmul(tf.nn.dropout(hidden, .12), weights[4]) + weights[5]
            smoothed = .6*logits + .4*tf.pad(logits[:, :-1], [[0, 0], [1, 0], [0, 0]])
            target = truth[:, :3]
            mask = tf.where(target[:, None, :] > 0, (active-1)*1000+hint*anchor, (valid-1)*1000)
            attention = tf.stop_gradient(tf.nn.softmax((smoothed+mask)*2.5, 1))
            pred = tf.reduce_sum(attention*smoothed, 1)
            loss = tf.nn.sigmoid_cross_entropy_with_logits(labels=target, logits=pred)
            loss = tf.reduce_sum(loss*(1.+target*[1.7, 5., 2.])*[1., .68, .4], 1)
            worst = tf.reduce_max(smoothed[:, :, 0]+(outside[:, :, 0]-1)*1000., 1)
            loss += .5*tf.nn.softplus(worst)
            if distill:
                teacher = tf.matmul(hidden, auxiliary[0])+auxiliary[1]
                predicted = tf.reduce_max(teacher+(valid-1)*1000, 1)
                aux = tf.nn.sigmoid_cross_entropy_with_logits(labels=truth[:, 4:], logits=predicted)
                loss += .38*tf.reduce_sum(aux, 1)
            cost = tf.reduce_mean(loss*truth[:, 3])
        opt.apply_gradients(zip(tape.gradient(cost, params), params))
        return cost

    output.mkdir(exist_ok=True, parents=True)
    for epoch in range(1, epochs+1):
        if epoch in (12, 19):
            opt.learning_rate.assign(opt.learning_rate*.48)
        batches = []
        for ix in np.array_split(np.arange(len(examples)), 15):
            order = rng.permutation(ix)
            batches.extend(order[i:i+60] for i in range(0, len(ix), 60))
        losses = []
        for slot in rng.permutation(len(batches)):
            batch = batches[slot]
            n = len(examples[max(batch)][0])
            x = np.zeros((len(batch), n, 1056), 'f')
            info = np.zeros((len(batch), n, 4), 'f')
            target = np.zeros((len(batch), 4+len(TEACH)), 'f')
            for i, ix in enumerate(batch):
                a, b, c = examples[ix]
                x[i, :len(a)], info[i, :len(a)], target[i] = a, b, c
            losses.append(step(x, info, target, float(max(1., 7-epoch))).numpy())
        print(fold, epoch, round(float(np.mean(losses)), 4), flush=True)
        if epoch in (8, 14, epochs):
            np.savez(output/f'event{fold}_{epoch}.npz', *[v.numpy() for v in weights])


def export(path):
    w = export_duplex.load(path)
    if [m.shape for m in w] != [(1056, 40), (40,), (160, 32), (32,), (32, 3), (3,)]:
        raise ValueError('Incorrect event model')
    return export_duplex.export(w).replace('DuplexWeights', 'EventWeights').replace(
        'evaluation/export_duplex.py', 'evaluation/train_event.py')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('cache', type=Path)
    cli.add_argument('output', type=Path)
    cli.add_argument('--teacher', type=Path)
    cli.add_argument('--folds', type=int, nargs='+', default=[0, 1, 2, 3, -1])
    cli.add_argument('--epochs', type=int, default=22)
    args = cli.parse_args()
    records = bags(train_duplex.read(args.cache), args.teacher)
    for fold in args.folds:
        train(records, fold, args.epochs, args.output, args.teacher is not None)
        name = 'full' if fold == -1 else f'fold{fold}'
        folder = args.output / name
        folder.mkdir(exist_ok=True)
        (folder/'EventWeights.java').write_text(export(args.output/f'event{fold}_{args.epochs}.npz'),
                                                encoding='utf8', newline='\n')
