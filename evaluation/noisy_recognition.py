"""Replay original and noise-mixed recordings through the four shipped policy configurations."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
from urllib.request import Request, urlopen

import numpy as np

from audio_baseline import DEMAND, MODEL_SHA, digest, mix_at_snr
from continuous_background import ROOT, load_model, read_background
from doorbell_probe import load_ogg

MODES = ('standard', 'enhanced', 'standard_temporal', 'enhanced_temporal')
KINDS = ('knock', 'doorbell', 'alarm')
CONDITIONS = ('clean', '10dB', '0dB')


def source_file(downloads, row, fetch):
    path = downloads / row['file']
    if not path.resolve().is_relative_to(downloads.resolve()):
        raise ValueError('Invalid corpus path')
    if not path.exists() and fetch:
        path.parent.mkdir(parents=True, exist_ok=True)
        request = row['url']
        if request.startswith('https://upload.wikimedia.org/'):
            request = Request(request, headers={
                'User-Agent': 'ShengjingAudioEval/1.0 (https://github.com/YiFanSenSei/shengjing; noncommercial academic sound event evaluation)'})
        with urlopen(request, timeout=60) as response:
            data = response.read(32_000_001)
        if hashlib.sha256(data).hexdigest() != row['sha256']:
            raise ValueError('Recording checksum mismatch: ' + row['id'])
        temp = path.with_suffix('.partial')
        temp.write_bytes(data)
        temp.replace(path)
    if digest(path) != row['sha256']:
        raise ValueError('Recording checksum mismatch: ' + row['id'])
    return path


def inputs(downloads, rows, fetch, infer, backgrounds, tracks):
    for r in rows:
        audio = load_ogg(source_file(downloads, r, fetch))[0]
        seed = int(hashlib.sha256(r['id'].encode()).hexdigest()[:12], 16)
        bg = list(backgrounds.values())[seed % len(backgrounds)]
        offset = seed % (len(bg) - len(audio) + 1)
        for cond in CONDITIONS:
            x = audio if cond == 'clean' else mix_at_snr(audio, bg[offset:offset+len(audio)], int(cond[:-2]))[0]
            key = r['id'] + '/' + cond
            tracks[key] = (r['split'], r['label'], cond)
            yield '@' + key
            yield from infer(np.pad(x, (16000, 16000)))
    for name, bg in backgrounds.items():
        key = 'background/' + name
        yield '@' + key
        yield from infer(bg)


def evaluate(downloads, model, fetch):
    rows = json.loads(Path(__file__).with_name('recognition-corpus.json').read_text())
    if len({r['id'] for r in rows}) != len(rows) or len({r['sha256'] for r in rows}) != len(rows):
        raise ValueError('Duplicate recording')
    infer, version = load_model(model)
    backgrounds = {k: read_background(downloads, k) for k in DEMAND}
    tracks = {}
    with tempfile.TemporaryDirectory() as temp:
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', temp,
                        ROOT/'agent/engine/src/main/java/org/shengjing/core/Policy.java',
                        ROOT/'evaluation/RecognitionReplay.java'], check=True)
        scorefile = Path(temp)/'scores.tsv'
        with scorefile.open('w', encoding='ascii') as file:
            for line in inputs(downloads, rows, fetch, infer, backgrounds, tracks):
                print(line, file=file)
        with scorefile.open('r', encoding='ascii') as file:
            replay = subprocess.run(['java','-cp',temp,'RecognitionReplay'],stdin=file,
                                    capture_output=True,text=True,check=True)
    alerts = Counter()
    for line in replay.stdout.splitlines():
        key, mode, kind = line.split('\t')
        alerts[key, MODES[int(mode)], kind.lower()] += 1
    results = {}
    for key, (split, label, cond) in tracks.items():
        for mode in MODES:
            for kind in KINDS:
                if kind == 'alarm' and split != 'independent':
                    continue  # FSD50K's broad Clock class is not a verified alarm control.
                group = results.setdefault(split, {}).setdefault(cond, {}).setdefault(kind, {})
                counts = group.setdefault(mode, dict(positive=0, hits=0, negative=0, false_triggers=0))
                positive = label == kind
                counts['positive' if positive else 'negative'] += 1
                counts['hits' if positive else 'false_triggers'] += int(alerts[key,mode,kind] > 0)
    background = {name:dict(seconds=len(bg)/16000, alerts={mode:{kind:alerts['background/'+name,mode,kind]
                  for kind in KINDS} for mode in MODES}) for name,bg in backgrounds.items()}
    return dict(model_sha256=MODEL_SHA,tensorflow=version, recordings=len(rows), results=results, background=background)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads','model','output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--fetch', action='store_true', help='download missing pinned test recordings')
    args = parser.parse_args()
    result = evaluate(args.downloads, args.model, args.fetch)
    args.output.write_text(json.dumps(result, indent=2)+'\n', encoding='utf-8')
