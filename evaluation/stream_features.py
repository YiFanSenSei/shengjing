"""Extract unquantized causal spectral features for stream distillation."""

from pathlib import Path
import numpy as np
from scipy.signal import lfilter
import train_residence, room_audio, train_spectrum, duplex_audio
from concurrent.futures import ThreadPoolExecutor


EDGES = np.maximum(np.rint(np.geomspace(15, 320, 65)), 15 + np.arange(65)).astype(int)


def spec(x):
    """Five new 50 ms spectra per step, after warming the causal background."""
    power = train_spectrum.spectrum(x)
    bands = np.add.reduceat(power, EDGES[:-1] - 15, axis=1)
    energy = np.sqrt(np.maximum(power.sum(axis=1, keepdims=True), 1e-12))
    level = np.sqrt(bands)
    amp = lfilter([0.05], [1.0, -0.95], level, axis=0, zi=0.95 * level[:1])[0]
    rel = np.sqrt(1 + level / (amp + 0.0003)) - 1
    mel = np.log1p(16 * level / energy)
    z = np.stack([mel, rel], axis=2)
    return z[14:].reshape(-1, 5, 64, 2).astype('f')


def build(root, folder, njobs):
    folder.mkdir(parents=True, exist_ok=True)
    rows = train_residence.sources()
    rooms = [room_audio.read_background(root, k) for k in room_audio.DEMAND]

    def one(row):
        o = folder / (row['id'] + '.npz')
        if o.exists():
            with np.load(o, allow_pickle=False) as existing:
                if str(existing['sha']) != row['sha256']:
                    raise ValueError('Frequency cache mismatch')
            return
        x = room_audio.load_ogg(room_audio.source_file(root, row, False))[0]
        views = duplex_audio.HOME if row['author_group'].startswith('home/') else duplex_audio.ROOM
        zs = [
            spec(a) for v, a in enumerate(room_audio.views(x, row['id'], row['label'], rooms)) if v in views
        ]
        np.savez(
            o, bands=np.vstack(zs).astype(np.float16), sizes=np.array(list(map(len, zs))), sha=row['sha256']
        )

    with ThreadPoolExecutor(njobs) as pool:
        for i, _ in enumerate(pool.map(one, rows)):
            if i % 50 == 0:
                print(i, flush=True)
    print('completed', len(rows))
