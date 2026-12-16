"""Paired desktop stress test. Use only after model selection."""
import hashlib
import zipfile

import numpy as np

from audio_baseline import digest, read_audio
from home33_replay import sources
import rc12_data
from ring_replay import load_ogg, source_file

BACKGROUNDS = {'DWASHING': '7e5ee9437ce9409c5f9a779b6212a240',
               'OHALLWAY': 'fe918bbb0e63e73d09ba7f4843ef33f1'}


def rooms(downloads):
    result = []
    for name, expected in BACKGROUNDS.items():
        path = downloads / (name + '_16k.zip')
        if digest(path, 'md5') != expected:
            raise ValueError('Unexpected background ' + name)
        with zipfile.ZipFile(path) as archive:
            result.append(read_audio(archive.read(next(p for p in archive.namelist() if p.endswith('ch01.wav')))))
    return result


def mix(signal, key, intervals, backgrounds):
    # Keep the same alignment, background and gain reference at both noise levels.
    rng = np.random.default_rng(int.from_bytes(hashlib.sha256(('mix12/' + key).encode()).digest()[:8], 'big'))
    source = np.pad(signal, (16000, 16000)).astype(float)
    room = backgrounds[int(rng.integers(len(backgrounds)))]
    offset = int(rng.integers(len(room)))
    noise = np.take(room, np.arange(offset, offset + len(source)), mode='wrap').astype(float)
    region = np.zeros(len(source), bool)
    for start, end in intervals or [[0, (len(signal)+15)//16]]:
        region[16000+16*start:16000+16*end] = True
    target, background = [np.linalg.norm(x[region]) for x in (source, noise)]
    if not np.isfinite(target + background) or min(target, background) <= 0:
        raise ValueError('Empty or invalid audio for ' + key)
    for snr in (10, 0):
        mixed = source + noise * (target / background) * 10**(-snr / 20)
        yield str(snr), (mixed / max(1., np.max(np.abs(mixed)))).astype(np.float32)


def extra(downloads):
    for row in rc12_data.extra_manifest():
        path = downloads / row['file']
        if digest(path) != row['wav_sha256'] or row['role'] != 'holdout':
            raise ValueError('Invalid extra WAV')
        pcm = read_audio(path.read_bytes())
        yield row['subgroup'], row['id'], row['label'], 'clean', np.pad(pcm, (16000, 16000))


def challenge(downloads, recent=False):
    backgrounds = rooms(downloads)
    if recent:
        selected = rc12_data.manifest()
    else:
        selected = sources()
    for row in selected:
        if recent:
            path = downloads / row['file']
            if digest(path) != row['wav_sha256'] or row['role'] != 'holdout':
                raise ValueError('Invalid source')
            pcm = read_audio(path.read_bytes())
        else:
            pcm = load_ogg(source_file(downloads, row, False))[0]
        intervals = row.get('intervals_ms') or ([row['activity_ms']] if row.get('activity_ms') else [])
        tag = row['subgroup'], row['id'], row['label']
        if recent:
            yield (*tag, 'clean', np.pad(pcm, (16000, 16000)))
        for condition, audio in mix(pcm, row['id'], intervals, backgrounds):
            yield (*tag, condition, audio)
