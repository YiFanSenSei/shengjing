"""Causal descriptors for the independent and pretrained RC13 streams.

Build from pinned public training sources only. Home32 creator folds are
shared with train_residence. No device examples, RC12 field clips, Home33,
historical test streams or new challenge clips are included.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import itertools
from pathlib import Path
import threading

import numpy as np
from scipy.signal import lfilter

import room_audio
import train_residence
from train_spectrum import spectrum

EDGES = np.rint(np.geomspace(15, 320, 33)).astype(int)
ROOM = (0, 1, 2, 3, 4, 5, 7, 8, 9, 10, 13, 15)
HOME = (0, 1, 2, 3, 4, 5, 8, 10)


def features(power):
    """Process five new 50 ms blocks at each step after 14 warmup blocks."""
    if power.shape[1:] != (305,) or len(power) < 19 or (len(power)-14) % 5:
        raise ValueError('Expected 19 + 5n blocks from the 16 kHz stream')
    bands = np.add.reduceat(power, EDGES[:-1]-15, axis=1)
    total = np.maximum(1e-10, power.sum(axis=1))
    colour = np.sqrt(bands / total[:, None])
    # Causal per-band gain control. The first observation seeds the smoother.
    level = np.sqrt(bands)
    memory = lfilter([.083], [1., -.917], level, axis=0, zi=.917*level[:1])[0]
    gain = np.sqrt(level / (memory + .0003) + 1.) - 1.
    peak = power.max(axis=1) / total
    pitch = power.argmax(axis=1) + 15
    value = [peak, np.sqrt(peak), pitch/320, colour.sum(1)/6,
             np.sqrt(power / total[:, None]).sum(1)/16]
    for lag in (1, 4, 10, 16, 25):
        index = np.maximum(0, np.arange(len(power))-lag)
        delta = np.log(total / total[index])
        distance = np.log(pitch / pitch[index])
        weight = np.sqrt(peak * peak[index])
        diff = colour * colour[index]
        value.extend([diff.sum(1), np.clip(delta/6, -1, 1),
                      weight*(abs(distance) < .04), weight*(distance < -.10),
                      weight*(distance > .10)])
    x = np.column_stack((colour*3, gain, *value))[14:].reshape(-1, 5, 94)
    return np.hstack((x.mean(1), x[:, :, 64:].max(1), x[:, :, 64:].min(1))).astype('f')


def active(row, view, count):
    snr, speed, cutoff, decay = room_audio.VIEWS[view]
    seed = hashlib.sha256(f"{room_audio.VERSION}/{row['id']}/{view}".encode()).digest()
    rng = np.random.default_rng(int.from_bytes(seed[:8], 'big'))
    if decay:
        # Reverberation consumes random draws before selecting the offset.
        room_audio.reflections(np.zeros(1), rng, decay)
    lead = 16000 if not view else 16000 + int(rng.integers(0, 4000))
    times = 1000 + np.arange(count)*250 - lead/16
    if not row.get('intervals_ms'):
        return times >= 100
    result = np.zeros(count, dtype=bool)
    for start, end in row['intervals_ms']:
        result |= (times >= start*speed/100+100) & (times <= end*speed/100+850)
    if not result.any():
        raise ValueError('Missing supervised span')
    return result


def prepare(downloads, model, cache, output, workers):
    rows = train_residence.sources()
    rooms = [room_audio.read_background(downloads, name) for name in room_audio.DEMAND]
    local = threading.local()
    output.mkdir(exist_ok=True, parents=True)

    def process(row):
        home = row['author_group'].startswith('home/')
        views = HOME if home else ROOM
        target = output / (row['id'] + '.npz')
        if target.exists():
            return
        signal = room_audio.load_ogg(room_audio.source_file(downloads, row, False))[0]
        if not home:
            with np.load(room_audio.cache_file(cache, row), allow_pickle=False) as old:
                sizes = old['sizes']
                vectors = np.split(old['e'], np.cumsum(sizes)[:-1])
                cues = np.split(old['y'], np.cumsum(sizes)[:-1])
        elif not hasattr(local, 'infer'):
            local.infer = room_audio.frame_extractor(model)
        result = []
        audio = room_audio.views(signal, row['id'], row['label'], rooms)
        for j, pcm in enumerate(itertools.islice(audio, max(views)+1)):
            if j not in views:
                continue
            x = features(spectrum(pcm))
            if home:
                _, e, y = zip(*local.infer(pcm))
            else:
                e, y = vectors[j], cues[j]
            if len(x) != len(e) or len(e) != len(y):
                raise ValueError('Window mismatch')
            result.append((j, len(x), x, np.asarray(e, dtype='uint8'), y, active(row, j, len(x))))
        view, length, wave, embedding, cues, mask = zip(*result)
        temp = target.with_suffix('.tmp.npz')
        np.savez(temp, view=view, size=length, wave=np.vstack(wave), e=np.vstack(embedding),
                 y=np.vstack(cues), active=np.hstack(mask), sha=row['sha256'])
        temp.replace(target)

    with ThreadPoolExecutor(workers) as pool:
        for n, _ in enumerate(pool.map(process, rows), 1):
            if n % 25 == 0 or n == len(rows):
                print(n, '/', len(rows), flush=True)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'room_cache', 'output'):
        cli.add_argument(arg, type=Path)
    cli.add_argument('--workers', type=int, default=3)
    args = cli.parse_args()
    prepare(args.downloads, args.model, args.room_cache, args.output, args.workers)
