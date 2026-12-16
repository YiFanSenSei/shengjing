"""Compare 3 s trailing contexts to 10 s offline MobileNet on Home32 training clips."""
import argparse
import itertools
import json
import math
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import numpy as np
import soundfile as sf
from scipy.signal import resample_poly

import room_audio
import teacher15
import train_residence
from teacher15_features import logistic

MODELS = ('frame_mn06', 'frame_mn10')


def windows(row, downloads):
    """Slice the original sample stream first. No resampler can see the next window."""
    if row['split'] != 'train' or not row['author_group'].startswith('home/'):
        raise ValueError('Expected Home32 training audio')
    source = room_audio.source_file(downloads, row, False)
    audio, rate = sf.read(source, dtype='float32')
    if audio.ndim != 1 or rate % 2 or not np.isfinite(audio).all():
        raise ValueError('Unexpected audio format')
    step = rate // 2
    size = 3 * rate
    count = len(audio) // step
    padded = np.pad(audio[:count*step], (size-step, 0))
    chunks = np.lib.stride_tricks.sliding_window_view(padded, size)[::step]
    if len(chunks) != count or not np.array_equal(chunks[:, -step:], audio[:count*step].reshape(count, step)):
        raise ValueError('Misaligned trailing windows')
    gcd = math.gcd(rate, 16000)
    return np.clip(resample_poly(chunks, 16000//gcd, rate//gcd, axis=-1), -1, 1)


def extract(rows, downloads, device):
    import torch
    models = {name: teacher15.load_model(name).to(device) for name in MODELS}
    output = {name: [] for name in MODELS}
    with torch.inference_mode(), ThreadPoolExecutor(max_workers=2) as pool:
        for group in itertools.batched(rows, 6):
            blocks = list(pool.map(lambda r: windows(r, downloads), group))
            splits = np.cumsum(list(map(len, blocks)))[:-1]
            batches = {name: [] for name in MODELS}
            for chunk in torch.from_numpy(np.concatenate(blocks)).split(32):
                # Both official models have the same mel frontend. Their backbones
                # already emit 75 frames. Avoid the 10 s wrapper's 250-frame resize.
                mel = models[MODELS[0]].mel_forward(chunk.to(device))
                for name, model in models.items():
                    sequence = model.model(mel)
                    if sequence.shape[1:] != (75, model.embed_dim):
                        raise ValueError('Unexpected MobileNet frame rate')
                    last = sequence[:, -25:]
                    p = model.strong_head(last)[:, :, [135, 127]].sigmoid().mean(1)
                    pooled = torch.cat((p, last.mean(1)), dim=1)
                    batches[name].append(pooled.cpu().numpy())
            for name in MODELS:
                output[name].extend(np.split(np.concatenate(batches[name]), splits))
    return output


def offline(row, name, count):
    with np.load(teacher15.CACHE / name / (row['id']+'.npz'), allow_pickle=False) as data:
        if (str(data['audio_sha256']) != row['sha256']
                or str(data['weights_sha256']) != teacher15.WEIGHTS[name]
                or data['classes'][[135, 127]].tolist() != ['Doorbell', 'Ding-dong']):
            raise ValueError('Teacher cache mismatch')
        sequence = np.c_[data['p'][:, [135, 127]], data['e'].astype(np.float32)]
    if len(sequence) < 2*count:
        raise ValueError('Incomplete offline audio')
    return np.stack([sequence[max(0, j-4):j].mean(0) for j in range(2, 2*count+1, 2)])


def overlap(row, count, margin=0):
    end = 500*np.arange(1, count+1)
    valid = np.zeros(count, dtype=bool)
    for start, stop in row['intervals_ms']:
        valid |= (end > start-margin) & (end-1000 < stop+margin)
    return valid


def examples(row, cue):
    index = np.arange(len(cue))
    if row['label'] == 'doorbell':
        active = overlap(row, len(cue))
        if not active.any():
            raise ValueError('Missing positive interval')
        peak = np.where(active, cue, -1).argmax()
        yield index[active & (np.abs(index-peak) <= 1)], True
        index = index[~overlap(row, len(cue), margin=750)]
    if len(index):
        peak = index[cue[index].argmax()]
        background = index[np.linspace(0, len(index)-1, 4, dtype=int)]
        yield np.union1d(background, index[np.abs(index-peak) <= 1]), False


def probe(rows, blocks):
    folds = np.asarray([r['fold'] for r in rows])
    predicted = [None] * len(rows)
    features = [b[:, 2:] / np.maximum(np.linalg.norm(b[:, 2:], axis=1, keepdims=True), 1e-8)
                for b in blocks]
    for fold in range(4):
        x, y, weights = [], [], []
        for i in np.flatnonzero(folds != fold):
            for index, label in examples(rows[i], blocks[i][:, :2].max(1)):
                x.append(features[i][index])
                y.extend([label]*len(index))
                weights.extend([1/len(index)]*len(index))
        theta = logistic(np.vstack(x), y, weights)
        for i in np.flatnonzero(folds == fold):
            predicted[i] = features[i] @ theta[:-1] + theta[-1]
    return predicted


def report(rows, features):
    target = np.asarray([r['label'] == 'doorbell' for r in rows])
    scores = {name: probe(rows, blocks) for name, blocks in features.items()}
    scores['mean'] = [(a+b)/2 for a, b in zip(*scores.values(), strict=True)]
    results, hits = {}, {}
    for name, values in scores.items():
        peak = np.asarray([v.max() for v in values])
        if not np.isfinite(peak).all():
            raise ValueError('Invalid predictions')
        order = np.argsort(-peak, kind='stable')
        correct = target[order]
        ap = (np.cumsum(correct) / np.arange(1, len(rows)+1))[correct].mean()
        hits[name] = set(order[:100][correct[:100]])
        aligned = sum(overlap(rows[i], len(values[i]))[values[i].argmax()] for i in hits[name])
        results[name] = dict(ap=round(float(ap), 6), top100=len(hits[name]), aligned=int(aligned))
    a, b = (hits[name] for name in MODELS)
    results['top100_overlap'] = dict(both=len(a & b), only06=len(a-b), only10=len(b-a),
                                     neither=int(target.sum())-len(a | b))
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--downloads', type=Path, default=teacher15.ROOT.parent / '数据集资料' / 'audio-downloads')
    parser.add_argument('--device', choices=('cpu', 'cuda'), default='cpu')
    args = parser.parse_args()
    rows = [r for r in train_residence.sources() if r['author_group'].startswith('home/')]
    if len(rows) != 240 or sum(r['label'] == 'doorbell' for r in rows) != 100:
        raise ValueError('Home32 cohort changed')
    git = ['git', '-C', str(teacher15.UPSTREAM)]
    if (subprocess.check_output(git+['rev-parse', 'HEAD'], text=True).strip() != teacher15.REVISION
            or subprocess.check_output(git+['status', '--porcelain'])):
        raise ValueError('Unexpected PretrainedSED checkout')
    base = teacher15.ROOT / 'tmp' / 'rc15'
    sys.path[:0] = [str(base / ('ptcpu' if args.device == 'cpu' else 'torch')),
                    str(base / 'ptdeps'), str(teacher15.UPSTREAM)]
    import torch
    torch.set_num_threads(1)
    torch.set_num_interop_threads(1)
    torch.backends.cudnn.allow_tf32 = False
    torch.backends.cuda.matmul.allow_tf32 = False
    stream = extract(rows, args.downloads, args.device)
    reference = {name: [offline(row, name, len(x)) for row, x in zip(rows, blocks, strict=True)]
                 for name, blocks in stream.items()}
    print(json.dumps(dict(steps=sum(map(len, stream[MODELS[0]])),
                          trailing=report(rows, stream), offline=report(rows, reference)), indent=2))


if __name__ == '__main__':
    main()
