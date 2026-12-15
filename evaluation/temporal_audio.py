"""Causal feature cache for annotated residential development recordings only."""
import argparse
import hashlib
import itertools
from pathlib import Path

import numpy as np

import room_audio
import time30_fetch
from timed_replay import targets


def cache_file(folder, row):
    token = ('temporal-v1', room_audio.VERSION, row['id'], row['sha256'])
    return folder / (hashlib.sha256('/'.join(token).encode()).hexdigest() + '.npz')


def extract(downloads, model, cache, rows):
    """Reuse exactly the production graph and first three room augmentation views.

    Use a dedicated cache. Only the quiet padding precedes the original waveform.
    Leading offsets on noisy examples include the seeded sub-hop timing jitter.
    """
    if any(r.get('role') != 'development' or r.get('split') != 'train' for r in rows):
        raise ValueError('Refusing evaluation sources')
    pending = [r for r in rows if not cache_file(cache, r).exists()]
    if not pending:
        return
    cache.mkdir(exist_ok=True, parents=True)
    rooms = [room_audio.read_background(downloads, name) for name in room_audio.DEMAND]
    infer = room_audio.frame_extractor(model)
    for i, row in enumerate(pending):
        path = cache_file(cache, row)
        signal = room_audio.load_ogg(room_audio.source_file(downloads, row, False))[0]
        if row['label'] != 'control':
            targets(row['label'], row['intervals_ms'], len(signal), padding_ms=0)
        sizes, lead, cues = [], [], []
        for x in itertools.islice(room_audio.views(signal, row['id'], row['label'], rooms), 3):
            lead.append(len(x) - len(signal) - 16000)
            y = [values for _, _, values in infer(x)]
            sizes.append(len(y))
            cues.extend(y)
        if lead[0] != 16000 or not all(16000 <= n < 20000 for n in lead):
            raise ValueError('Unexpected timing offsets')
        temp = path.with_suffix('.tmp.npz')
        np.savez(temp, sizes=sizes, lead=lead, y=np.stack(cues))
        temp.replace(path)
        print(i+1, '/', len(pending), row['id'], sum(sizes), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('downloads', 'model', 'cache'):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    extract(args.downloads, args.model, args.cache, time30_fetch.manifest('home32-dev'))
