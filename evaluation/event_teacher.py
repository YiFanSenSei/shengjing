"""Optional offline teacher check. Never touches holdouts or exports phone weights.

For a cheap transfer sanity check we pool each clip and compare the same
kernel student with/without a frozen teacher's clip-level soft target.
A recording (including all of its views) has exactly one creator fold.
These metrics have no event times and do not measure phone alerts.
"""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.special import expit

import room_audio
import train_residence

MODEL_SHA = '65116d63d3a34eae4dbb9c403e0f2dd48ef5c576aa38eb4e298e15c5c3d5f741'


def endpoints(n):
    stops = list(range(160000, n, 80000)) + [n]
    if len(stops) > 1 and stops[-1] - stops[-2] < 4000:
        stops.pop(-2)
    return stops


def infer(downloads, model, folder):
    import kaldi_native_fbank as kaldi
    import onnxruntime as ort
    if hashlib.sha256(model.read_bytes()).hexdigest() != MODEL_SHA:
        raise ValueError('Wrong AST graph')
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    options.inter_op_num_threads = 1
    options.add_session_config_entry('session.intra_op.allow_spinning', '0')
    engine = ort.InferenceSession(str(model), options, providers=['CPUExecutionProvider'])
    key = engine.get_inputs()[0].name
    folder.mkdir(exist_ok=True, parents=True)

    def predict(pcm):
        spec = kaldi.FbankOptions()
        spec.frame_opts.window_type = 'hanning'
        spec.frame_opts.dither = 0
        spec.frame_opts.snip_edges = True
        spec.mel_opts.num_bins = 128
        features = kaldi.OnlineFbank(spec)
        features.accept_waveform(16000, pcm.tolist())
        x = np.stack([features.get_frame(i) for i in range(min(1024, features.num_frames_ready))])
        x = np.pad(x, ((0, 1024-len(x)), (0, 0)))
        tensor = ((x+4.2677393)/(2*4.5689974)).astype('f')[None]
        return engine.run(None, {key: tensor})[0][0]

    for r in train_residence.sources():
        pcm = room_audio.load_ogg(room_audio.source_file(downloads, r, False))[0]
        logits = np.stack([predict(pcm[max(0, end-160000):end]) for end in endpoints(len(pcm))])
        np.save(folder / (r['id']+'.npy'), logits)


def vector(z):
    emb = z.astype('f')
    emb /= np.maximum(1, np.linalg.norm(emb, axis=1, keepdims=True))
    return np.concatenate([emb.mean(axis=0), .35*emb.max(axis=0)])


def similarity(left, right):
    return np.exp(-2.0*np.maximum(0., (left**2).sum(1)[:, None] +
                                 (right**2).sum(1)[None, :] - 2*left@right.T))


def comparison(cache, teacher, room_only=False):
    rows = train_residence.sources()
    if room_only:
        rows = [r for r in rows if not r['author_group'].startswith('home/')]
    x, t = [], []
    for row in rows:
        logits = np.load(teacher/(row['id']+'.npy'), allow_pickle=False)
        if logits.ndim != 2 or logits.shape[1] != 527 or not np.isfinite(logits).all():
            raise ValueError('Invalid AST scores')
        t.append(float(expit(logits[:, 355:357].max()/1.65)))
        with np.load(cache/(row['id']+'.npz'), allow_pickle=False) as z:
            if z['sha'] != row['sha256'] or list(z['view'][:3]) != [0, 1, 2]:
                raise ValueError('Training input mismatch')
            x.append([vector(v) for v in np.split(z['e'], np.cumsum(z['size'])[:3])[:3]])
    x, t = np.array(x, dtype=float), np.array(t)
    y = np.array([r.get('audited_label', r['label']) == 'doorbell' for r in rows])
    f = np.array([r['fold'] for r in rows])
    output = {'model_sha256': MODEL_SHA, 'recordings': len(rows), 'doorbells': int(y.sum())}
    for i, name in enumerate(['clean', '10dB', '0dB']):
        scores = np.zeros((len(y), 2))
        for fold in range(4):
            learn = f != fold
            a = x[learn, 0]
            target = np.column_stack((y[learn], .7*y[learn]+.3*t[learn]))
            weights = np.linalg.solve(similarity(a, a)+.13*np.eye(len(a)), target)
            scores[~learn] = similarity(x[~learn, i], a)@weights
        output[name] = {}
        for tag, column in zip(['labels', 'distilled'], scores.T, strict=True):
            positives = y[np.argsort(-column, kind='stable')]
            precision = np.cumsum(positives)/np.arange(1, len(y)+1)
            output[name][tag] = dict(mean_precision=round(float(precision[positives].mean()), 5),
                                     correct_at_prevalence=int(positives[:y.sum()].sum()))
    return output


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('cache', type=Path)
    cli.add_argument('teacher', type=Path)
    cli.add_argument('--generate', type=Path, nargs=2, metavar=('DOWNLOADS', 'ONNX'))
    cli.add_argument('--room-only', action='store_true')
    args = cli.parse_args()
    if args.generate:
        infer(*args.generate, args.teacher)
    print(json.dumps(comparison(args.cache, args.teacher, args.room_only), indent=2))
