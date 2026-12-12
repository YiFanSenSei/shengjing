"""New rooms, frozen CC0 sources, York knocks and the pre-2.0 regression corpus."""
import argparse
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import zipfile

import numpy as np

from audio_baseline import mix_at_snr
from continuous_background import ROOT, read_background
from doorbell_probe import load_ogg
from impact_replay import DEMAND, sources
from noisy_recognition import source_file
from transfer_audio import extractor

BUNDLES = {
    'DKITCHEN_16k.zip': ('1227121/DKITCHEN_16k.zip', '9d68e46d2709847c59580770e2f8aa160607ebff7475788174aa1080332cc845'),
    'DLIVING_16k.zip': ('1227121/DLIVING_16k.zip', '2b1726fe06e41551ce2397f2aaf3e4fb692c912d81914b04708df0bbb5252338'),
    'OOFFICE_16k.zip': ('1227121/OOFFICE_16k.zip', '7570c952f621990d0d71b8398107d9a78066254f883a5569abec9c233ffda358'),
    'york-knocking.zip': ('3668503/Knocking%20Sound%20Effects%20With%20Emotional%20Intentions.zip',
                          '5279bee500b5e39ef0ae5a19b60973045923bc33b144344985725c226c16cb84'),
    'OHALLWAY_16k.zip': ('1227121/OHALLWAY_16k.zip', '4d5ef858a05954f03340048131f60a2004b7b28afc65f7bd2301636a7002d6cb'),
    'DWASHING_16k.zip': ('1227121/DWASHING_16k.zip', 'f687c0806b0e9731b71a9c01c6134a21330efc5fa4aa7ee97cf4df276ad1dae1'),
}
HERE = Path(__file__).parent


def bundle(folder, name, fetch):
    from urllib.request import urlopen
    locator, expected = BUNDLES[name]
    path = folder / name
    if fetch and not path.exists():
        folder.mkdir(parents=True, exist_ok=True)
        url = 'https://zenodo.org/records/' + locator.replace('/', '/files/') + '?download=1'
        with urlopen(url, timeout=180) as response:
            data = response.read(115_000_000)
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError('Wrong archive: ' + name)
        path.write_bytes(data)
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError('Bad archive: ' + name)
    return zipfile.ZipFile(path)


def clips(folder, fetch):
    with bundle(folder, 'york-knocking.zip', fetch) as archive:
        for name in sorted(archive.namelist()):
            if name.endswith('.wav'):
                yield 'york', Path(name).stem, 'knock', load_ogg(io.BytesIO(archive.read(name)))[0]
    rows = json.loads((HERE / 'holdout2.json').read_text(encoding='utf8'))
    seen, ids = set(), set()
    for name in ['knock-training-cc0', 'transfer-credits', 'recognition-corpus', 'recognition-015-corpus',
                 'recognition-015-extra', 'recognition-015-frozen']:
        prior = json.loads((HERE / (name + '.json')).read_text(encoding='utf8'))
        seen.update(row['sha256'] for row in prior)
        ids.update(row['id'].removeprefix('fs-') for row in prior)
    for item in rows:
        key = item['id'].removeprefix('fs-')
        if key in ids or item['sha256'] in seen or item['license'] != 'CC0-1.0':
            raise ValueError('Invalid holdout source')
        seen.add(item['sha256'])
        ids.add(key)
        yield 'new', item['id'], item['label'], load_ogg(source_file(folder, item, fetch))[0]


def tracks(folder, fetch):
    rooms = []
    for name in ('OHALLWAY_16k.zip', 'DWASHING_16k.zip'):
        with bundle(folder, name, fetch) as archive:
            channel, = [n for n in archive.namelist() if n.endswith('ch01.wav')]
            noise = load_ogg(io.BytesIO(archive.read(channel)))[0]
            rooms.append(noise)
            yield 'background', name, 'control', 'original', noise
    for group, key, label, audio in clips(folder, fetch):
        seed = int(hashlib.sha256(key.encode()).hexdigest()[:12], 16)
        room = rooms[seed % len(rooms)]
        start = seed % (len(room) - len(audio) + 1)
        pad = 16000
        yield group, key, label, 'clean', np.pad(audio, (pad, pad))
        for level in (10, 0):
            mix, _ = mix_at_snr(audio, room[start:start + len(audio)], level)
            yield group, key, label, str(level) + 'dB', np.pad(mix, (pad, pad))
    rows = []
    for suffix in ('corpus', 'extra', 'frozen'):
        rows.extend(json.loads((HERE / f'recognition-015-{suffix}.json').read_text(encoding='utf8')))
    backgrounds = {}
    for name in DEMAND:
        with bundle(folder, name + '_16k.zip', fetch):
            backgrounds[name] = read_background(folder, name)
    for key, audio, item, condition, onset in sources(folder, rows, backgrounds, fetch):
        if item['split'] == 'paired':
            continue
        group = 'background' if item['split'] == 'background' else 'regression'
        yield group, key, item['label'], condition, audio


def prepare(folder, model, path, fetch):
    infer = extractor(model)
    meta = []
    with path.open('wb') as binary:
        for group, key, label, condition, audio in tracks(folder, fetch):
            scores = infer(audio)
            binary.write(struct.pack('>I', len(audio)))
            binary.write(audio.astype('>f4').tobytes())
            binary.write(scores.astype('>f4').tobytes())
            meta.append([group, key, label, condition, len(audio)])
    path.with_suffix('.json').write_text(json.dumps(meta))


def evaluate(path):
    meta = json.loads(path.with_suffix('.json').read_text(encoding='utf8'))
    reference = json.loads((HERE / 'recognition-015-results.json').read_text(encoding='utf8'))['fresh_by_clip_ms']
    with tempfile.TemporaryDirectory() as build:
        core = ROOT / 'agent/engine/src/main/java/org/shengjing/core'
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', build,
                        *core.glob('*.java'), HERE / 'HomeReplay.java'], check=True)
        with path.open('rb') as stream:
            output = subprocess.check_output(['java', '-cp', build, 'HomeReplay'], stdin=stream, text=True)
    groups = {}
    assert len(meta) == len(output.splitlines())
    for (group, key, label, condition, samples), result in zip(meta, output.splitlines()):
        for version, actions in zip(('0.15', '2.0'), json.loads(result), strict=True):
            emitted = [kind for kind, update in actions if not update]
            row = groups.setdefault(f'{group}/{condition}/{label}', {}).setdefault(version, Counter())
            row.update(clips=1, hits=int(label in emitted), first_correct=int(emitted[:1] == [label]),
                       missed=int(not emitted), mislabel=int(any(k != label for k in emitted)),
                       notifications=len(emitted), revisions=len(actions)-len(emitted),
                       final_label_hits=int(any(kind == label for kind, _ in actions)))
            if group == 'background':
                row['seconds'] += samples / 16000
            if group == 'regression' and version == '0.15':
                old = reference[key]['candidate_enhanced']
                if Counter(emitted) != Counter({k:len(v) for k,v in old.items()}):
                    raise ValueError('Previous baseline mismatch: ' + key)
    return groups


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as cache:
        path = Path(cache) / 'tracks.bin'
        prepare(args.downloads, args.model, path, args.fetch)
        args.output.write_text(json.dumps(evaluate(path), indent=2, sort_keys=True)+'\n', encoding='utf8')
