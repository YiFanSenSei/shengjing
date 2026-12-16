"""Compare only the acoustic changes with both original 0.15 experimental modes on."""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct
import subprocess
import tempfile

from continuous_background import ROOT
from impact_replay import KINDS
from transfer_audio import FEATURE_SHA, manifest, tracks


def compare(examples, model):
    here = Path(__file__).parent
    core = ROOT / 'agent/engine/src/main/java/org/shengjing/core'
    reference = json.loads((here / 'recognition-015-results.json').read_text())['results']
    with tempfile.TemporaryDirectory() as build:
        sources = ['AcousticModel.java', 'AcousticWeights.java', 'KnockImpacts.java', 'Policy.java',
                   'ImpactGuard.java', 'ImpactGuardWeights.java']
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', build,
                        *(core / name for name in sources), here / 'TransferReplay.java'], check=True)
        index = []
        result = Path(build) / 'predictions.txt'
        with result.open('wb') as out, subprocess.Popen(
                ['java', '-cp', build, 'TransferReplay', model],
                stdin=subprocess.PIPE, stdout=out) as proc:
            try:
                for key, row, condition, audio, frames in examples:
                    if frames.shape != (1 + (len(audio) - 16000) // 4000, 1030):
                        raise ValueError('Bad inference shape for ' + key)
                    proc.stdin.write(struct.pack('>I', len(audio)))
                    proc.stdin.write(audio.astype('>f4').tobytes())
                    proc.stdin.write(frames.astype('>f4').tobytes())
                    index.append((row['split'], row['label'], condition))
            finally:
                proc.stdin.close()
            if proc.wait():
                raise RuntimeError('Acoustic model replay failed')
        outputs = result.read_text().splitlines()

    counts = {}
    for (split, label, condition), line in zip(index, outputs, strict=True):
        for version, alerts in zip(('baseline', 'transfer'), json.loads(line), strict=True):
            for kind, number in zip(KINDS, alerts[:3], strict=True):
                if kind == 'alarm' and split in ('val', 'eval'):
                    continue
                row = counts.setdefault(f'{split}/{condition}/{kind}', {}).setdefault(version, Counter())
                row.update(positive=int(label == kind), negative=int(label != kind),
                           hits=int(label == kind and number > 0), wrong_clips=int(label != kind and number > 0))
    for key, versions in counts.items():
        split, condition, kind = key.split('/')
        previous = reference[split][condition][kind]['candidate_enhanced']
        expected = [previous[name] for name in ('pos', 'neg', 'hits', 'wrong_clips')]
        if list(versions['baseline'].values()) != expected:
            raise ValueError('0.15 baseline mismatch for ' + key)
    return dict(graph_sha256=FEATURE_SHA, results=counts)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('downloads', 'model', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    rows = [row for row in manifest() if row['split'] != 'train']
    result = compare(tracks(args.downloads, args.model, rows, args.fetch), args.model)
    args.output.write_text(json.dumps(result, indent=1, sort_keys=True) + '\n', encoding='utf8')
