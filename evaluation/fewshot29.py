"""Domestic open-set feasibility study. No fitting to held-out or unwanted examples."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile

import numpy as np
from scipy.io import wavfile

from audio_baseline import MODEL_SHA, digest
from ring_replay import frame_extractor
from room_validation import metrics

ARCHIVE_MD5 = 'ab96bea15df664f44d00cb10f8ff5d2d'
PATTERNS = tuple(f'pattern_{i:02d}' for i in range(1, 25))
UNWANTED = ('car_horn', 'clapping', 'cough', 'door_slam', 'engine', 'keyboard_tap',
            'music', 'pots_and_pans', 'steps', 'water')
LABELS = PATTERNS+UNWANTED


def extract(archive, model, cache):
    if digest(archive, 'md5') != ARCHIVE_MD5 or digest(model) != MODEL_SHA:
        raise ValueError('Unexpected archive or feature extractor')
    infer = frame_extractor(model)
    with zipfile.ZipFile(archive) as z:
        names = sorted(n for n in z.namelist() if n.lower().endswith('.wav'))
        expected = []
        for label in LABELS:
            folder = 'pattern_sounds' if label in PATTERNS else 'unwanted_sounds'
            for i in range(1, 41):
                expected.append(f'few_shot_vfy_zenodo/{folder}/{label}/{label}_{i:02d}.wav')
        if names != expected:
            raise ValueError('Archive filenames or class sizes changed')
        vectors, recordings = [], set()
        for i, name in enumerate(names):
            sample_rate, audio = wavfile.read(io.BytesIO(z.read(name)))
            if sample_rate != 16000 or audio.shape != (64000,) or audio.dtype != np.int16:
                raise ValueError('Expected a four-second mono 16-bit 16 kHz clip')
            recordings.add(hashlib.sha256(audio.tobytes()).digest())
            pcm = audio.astype(np.float32)/32768
            vectors.append(np.stack([e for _, e, _ in infer(pcm)]).astype(np.uint8))
            if (i+1) % 80 == 0:
                print(i+1, 'of', len(names), flush=True)
    if len(recordings) != len(names):
        raise ValueError('Duplicate PCM recording')
    np.savez_compressed(cache, embeddings=np.stack(vectors).reshape(34, 40, 13, 1024),
                        md5=ARCHIVE_MD5, model=MODEL_SHA)


def unit(x):
    return x / np.maximum(np.linalg.norm(x, axis=-1, keepdims=True), 1e-7)


def descriptors(e, multiview):
    # A fixed offline descriptor per 4 s recording. No across-recording normalization.
    z = unit(np.sqrt(e.astype(np.float32)))
    views = [unit(z.mean(axis=-2))]
    if multiview:
        views.extend([unit(z.max(axis=-2)), unit(np.abs(np.diff(z, axis=-2)).mean(axis=-2))])
    return np.stack(views, axis=-2)


def similarity(x, prototypes):
    # Each view has unit norm. The dot product averages the view-wise cosines.
    a = x.reshape(len(x), -1)
    b = prototypes.reshape(len(prototypes), -1)
    return a @ b.T / prototypes.shape[-2]


def enroll(support, robust):
    classes, n, views, features = support.shape
    if classes != len(PATTERNS) or n not in (1, 3):
        raise ValueError('Expected one or three enrollment clips per pattern')
    if robust:
        # Down-weight enrollment outliers by their mean agreement with the other shots.
        flat = support.reshape(classes, n, -1)
        cosines = (flat @ flat.transpose(0, 2, 1))/views
        for i in range(n):
            cosines[:, i, i] = 0
        agreement = cosines.sum(axis=2)/(n-1)
        support_weights = .01 + agreement**2
    else:
        support_weights = np.ones((classes, n), dtype=np.float32)
    prototypes = unit((support * support_weights[:, :, None, None]).sum(axis=1))
    # A support clip may only play the role of an impostor to other classes.
    impostors = similarity(support.reshape(classes*n, views, features), prototypes)
    impostors[np.arange(classes*n), np.repeat(np.arange(classes), n)] = -np.inf
    peak = np.sort(impostors.max(axis=1))[::-1]
    threshold = float(np.nextafter(peak[int(.05*len(peak))], np.float32(np.inf)))
    return prototypes, threshold


def evaluate(model, queries):
    prototypes, threshold = model
    scores = similarity(queries, prototypes)
    if scores.shape != (1288, 24) or not np.isfinite(scores).all():
        raise ValueError('Expected the fixed 888 known and 400 unknown queries')
    truth = np.r_[np.repeat(np.arange(24), 37), np.full(400, -1)]
    wanted = truth >= 0
    best = scores.argmax(axis=1)
    peak = scores.max(axis=1)
    accept = peak >= threshold
    correct = best == truth
    count = int((correct & accept).sum())
    rejected = int((~wanted & ~accept).sum())
    # Competing high scores remain relevant even when the top-1 label is correct.
    competing = (scores >= threshold) & (np.arange(24)[None, :] != truth[:, None])
    competing_known = int(competing[wanted].any(axis=1).sum())
    ambiguous_correct = int((competing.any(axis=1) & correct & accept).sum())
    per_class = {}
    for j, label in enumerate(PATTERNS):
        own = truth == j
        per_class[label] = dict(closed=int((correct & own).sum()),
                                accepted_correct=int((correct & own & accept).sum()),
                                average_precision=metrics(own, scores[:, j])['average_precision'])
    unknown = dict(zip(UNWANTED, accept[~wanted].reshape(10, 40).sum(axis=1).tolist()))
    return dict(support_cutoff=threshold, closed_correct=int(correct.sum()),
                accepted_correct=count, accepted_wrong=int((wanted & ~correct & accept).sum()),
                known_with_competing_hit=competing_known, accepted_correct_with_competing_hit=ambiguous_correct,
                known_rejected=int((wanted & ~accept).sum()), unknown_rejected=rejected,
                balanced_rate=round(.5*(count/wanted.sum()+rejected/(~wanted).sum()), 5),
                known_vs_unknown_auc=metrics(wanted, peak)['roc_auc'],
                mean_ap=round(float(np.mean([r['average_precision'] for r in per_class.values()])), 5),
                unknown_false_accepts=unknown, patterns=per_class)


def run(cache, report):
    with np.load(cache, allow_pickle=False) as data:
        e = data['embeddings']
        if (str(data['md5']) != ARCHIVE_MD5 or str(data['model']) != MODEL_SHA
                or e.shape != (34, 40, 13, 1024) or e.dtype != np.uint8):
            raise ValueError('Unexpected feature cache')
    # Reserve the same support pool and test set for all methods. Shots 02 and 03
    # do not participate in the one-shot baseline, even as calibration examples.
    methods = [('one', 1, False, False), ('three', 3, False, False),
               ('three_views', 3, True, False), ('stable_views', 3, True, True)]
    models = {}
    for name, n, multi, robust in methods:
        models[name] = enroll(descriptors(e[:24, :n], multi), robust)
    test = np.concatenate([e[:24, 3:].reshape(-1, 13, 1024), e[24:].reshape(-1, 13, 1024)])
    results = {}
    for name, _, multi, _ in methods:
        result = evaluate(models[name], descriptors(test, multi))
        results[name] = result
        print(name, {k: v for k, v in result.items() if k not in ('patterns', 'unknown_false_accepts')})
    output = dict(archive_md5=ARCHIVE_MD5, model_sha256=MODEL_SHA, enrollment_pool=72,
                  known_queries=888, unknown_queries=400, results=results)
    report.write_text(json.dumps(output, indent=2, allow_nan=False, sort_keys=True)+'\n', encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('report', type=Path)
    parser.add_argument('--extract', nargs=2, type=Path, metavar=('ARCHIVE', 'YAMNET'))
    args = parser.parse_args()
    if args.extract:
        extract(*args.extract, args.cache)
    run(args.cache, args.report)
