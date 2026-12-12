"""Deterministic, recording-level training views. Validation audio never enters this pipeline."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.signal import butter, fftconvolve, resample_poly, sosfilt

from audio_baseline import DEMAND
from continuous_background import read_background
from doorbell_probe import load_ogg
from noisy_recognition import source_file
from ring_replay import frame_extractor, validation
from train_ring import HERE
from train_spectrum import additional_training, training
from transfer_audio import manifest

VERSION = 'room1'
# Each entry specifies signal-to-noise ratio, time scale, low-pass cutoff,
# and the simulated reverberation decay time (seconds). First view is unmodified.
VIEWS = (
    (None, 100, 0, 0), (10, 100, 0, 0), (0, 100, 0, 0),
    (5, 90, 0, 0), (5, 112, 0, 0), (None, 100, 2600, .38),
    (15, 94, 4600, .21), (8, 106, 3300, .55), (3, 100, 2200, .32),
    (0, 96, 5500, .47), (-3, 104, 3400, .20), (12, 87, 6800, .29),
    (6, 115, 4200, .41), (2, 92, 3100, .18), (10, 100, 1800, .53),
    (0, 108, 0, .36),
)


def records():
    base = training()
    previous = base + additional_training(base)
    extra = json.loads((HERE / 'room-training.json').read_text(encoding='utf8'))
    existing = previous + manifest(True) + json.loads((HERE / 'holdout2.json').read_text(encoding='utf8'))
    for name in ('holdout21', 'holdout22', 'holdout24', 'holdout25', 'holdout26', 'holdout27'):
        existing.extend(validation(name))
    ids = {r['id'].removeprefix('fs-') for r in existing}
    hashes = {r['sha256'] for r in existing}
    authors = {r.get('author', '').casefold() for r in existing if r.get('split') != 'train'}
    for r in extra:
        key = r['id'].removeprefix('fs-')
        if (r['label'] not in ('doorbell', 'alarm', 'control') or key in ids
                or r['sha256'] in hashes or r['author'].casefold() in authors
                or not all(r.get(k) for k in ('author', 'title', 'source'))
                or r['license'] not in ('CC0-1.0', 'CC-BY-3.0', 'CC-BY-4.0')):
            raise ValueError('Invalid room training source: ' + key)
        ids.add(key)
        hashes.add(r['sha256'])
    if any(r['split'] != 'train' for r in previous + extra):
        raise ValueError('Refusing non-training sources')
    return previous + extra


def reflections(x, rng, decay):
    # Direct sound, discrete early reflections and diffuse exponential tail.
    # This simple augmentation is not a measurement of any particular room.
    t = np.arange(int(16000 * decay)) / 16000
    tail = rng.normal(size=len(t)) * np.exp(-6.91 * t / decay)
    tail[:160] = 0
    impulse = tail * rng.uniform(.18, .62) / np.linalg.norm(tail)
    for delay in rng.integers(60, 960, size=7):
        impulse[delay] += rng.uniform(-.32, .32)
    impulse[0] = 1
    return fftconvolve(x, impulse)


def views(signal, key, label, rooms):
    for idx, (snr, speed, cutoff, decay) in enumerate(VIEWS[:5] if label == 'knock' else VIEWS):
        seed = hashlib.sha256(f'{VERSION}/{key}/{idx}'.encode()).digest()
        rng = np.random.default_rng(int.from_bytes(seed[:8], 'big'))
        x = signal if speed == 100 else resample_poly(signal, speed, 100)
        if cutoff:
            x = sosfilt(butter(3, cutoff, fs=16000, output='sos'), x)
        if decay:
            x = reflections(x, rng, decay)
        lead = 16000 if not idx else 16000 + int(rng.integers(0, 4000))
        x = np.pad(x, (lead, 16000))
        if snr is not None:
            room = rooms[int(rng.integers(len(rooms)))]
            start = int(rng.integers(len(room)))
            noise = np.take(room, np.arange(start, start+len(x)), mode='wrap')
            # Measure signal energy on the event, not the padded silence.
            rms = np.sqrt(np.mean(x[lead:-16000].astype(float)**2))
            if rms < 1e-9:
                raise ValueError('Silent source: ' + key)
            noise_rms = np.sqrt(np.mean(noise.astype(float)**2))
            if noise_rms < 1e-9:
                raise ValueError('Silent training background')
            x = x + noise * (rms / noise_rms) * 10**(-snr / 20)
        if idx:
            x *= rng.uniform(.15, .96) / max(1e-7, np.max(np.abs(x)))
        yield x.astype(np.float32)


def cache_file(folder, row):
    token = VERSION + '/' + row['id'] + '/' + row['sha256'] + '/' + row['label']
    return folder / (hashlib.sha256(token.encode()).hexdigest() + '.npz')


def extract(downloads, model, rows, cache, fetch=False):
    if any(r['split'] != 'train' for r in rows):
        raise ValueError('Refusing evaluation audio')
    rooms = [read_background(downloads, name) for name in DEMAND]
    infer = frame_extractor(model)
    cache.mkdir(exist_ok=True, parents=True)
    for i, row in enumerate(rows):
        path = cache_file(cache, row)
        signal = load_ogg(source_file(downloads, row, fetch))[0]
        sizes, vectors, cues = [], [], []
        for audio in views(signal, row['id'], row['label'], rooms):
            _, e, y = zip(*infer(audio))
            sizes.append(len(e))
            vectors.extend(e)
            cues.extend(y)
        temporary = path.with_suffix('.tmp.npz')
        np.savez(temporary, sizes=sizes, e=np.asarray(vectors, dtype=np.uint8), y=np.stack(cues))
        temporary.replace(path)
        if i % 10 == 0:
            print(i+1, '/', len(rows), row['id'], sum(sizes), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'cache'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--shards', type=int, default=1)
    parser.add_argument('--index', type=int, default=0)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    if not 0 <= args.index < args.shards:
        parser.error('Expected 0 <= index < shards')
    extract(args.downloads, args.model, records()[args.index::args.shards], args.cache, args.fetch)
