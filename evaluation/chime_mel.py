"""Independent 2 s log-mel features computed from 16 kHz PCM, never teacher predictions."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
from pathlib import Path

import numpy as np
from scipy.fft import rfft

from room_audio import VERSION, DEMAND, load_ogg, read_background, records, source_file, views

HOP = 800
BLOCKS = 40
BANDS = 64
HANN = np.hanning(HOP).astype(np.float32)


def filters():
    hz = np.arange(513)*16000/1024
    edges = np.expm1(np.linspace(np.log1p(100/700), np.log1p(7600/700), BANDS+2))*700
    lo = (hz[:, None]-edges[:-2]) / (edges[1:-1]-edges[:-2])
    hi = (edges[2:]-hz[:, None]) / (edges[2:]-edges[1:-1])
    return np.maximum(np.minimum(lo, hi), 0).astype(np.float32)


MEL = filters()


def features(pcm):
    if pcm.ndim != 1 or len(pcm) < 16000 or not np.isfinite(pcm).all():
        raise ValueError('Expected at least one second of finite mono audio')
    # The first decision is at 1 s, then every 250 ms. Align with the last
    # 19 complete 50 ms blocks of the 15,600 sample phone window.
    n = len(pcm)//4000*4000
    blocks = pcm[HOP:n].reshape(-1, HOP)
    power = np.abs(rfft(blocks*HANN, n=1024, axis=1))**2
    logmel = np.log(np.maximum(power @ MEL, 1e-10))
    return np.pad(logmel, ((BLOCKS-19,0),(0,0)), constant_values=np.log(1e-10)).astype(np.float32)


def windows(mel):
    return np.lib.stride_tricks.sliding_window_view(mel, BLOCKS, axis=0)[::5].transpose(0,2,1)


def normalize(x):
    # Local peak over this window only. Floor prevents pure numerical noise
    # becoming a full-scale event. Dynamic range of 60 dB in the power domain.
    top = np.maximum(x.max(axis=(-2,-1), keepdims=True), -8.)
    return np.clip(1 + (x - top) / np.log(1000.).astype(np.float32), -1., 1.).astype(np.float32)


def filename(folder, r):
    token = '/'.join(('mel1', VERSION, r['id'], r['sha256'], r['label']))
    return folder / (hashlib.sha256(token.encode()).hexdigest()+'.npz')


def prepare(downloads, cache, rows, jobs, fetch=False):
    if any(r['split'] != 'train' for r in rows):
        raise ValueError('Refusing evaluation audio')
    rooms = [read_background(downloads, name) for name in DEMAND]
    cache.mkdir(exist_ok=True, parents=True)

    def extract(r):
        path = filename(cache, r)
        x = load_ogg(source_file(downloads, r, fetch))[0]
        data = [features(v) for v in views(x, r['id'], r['label'], rooms)]
        tmp = path.with_suffix('.tmp.npz')
        np.savez(tmp, mel=np.concatenate(data), sizes=np.array([len(v) for v in data]))
        tmp.replace(path)
        return len(data), sum(len(windows(v)) for v in data)

    with ThreadPoolExecutor(jobs) as pool:
        totals = np.zeros(2, dtype=int)
        for count, size in enumerate(pool.map(extract, rows), 1):
            totals += size
            if count % 60 == 0 or count == len(rows):
                print(count, 'recordings, views and windows:', *totals, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('downloads', type=Path)
    parser.add_argument('cache', type=Path)
    parser.add_argument('--jobs', type=int, default=4)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    prepare(args.downloads, args.cache, records(), args.jobs, args.fetch)
