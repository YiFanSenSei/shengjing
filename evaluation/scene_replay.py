"""Offline scene comparison on a local household-replay cache, JDK 17 required."""
import argparse
import json
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'


def replay(index, binary):
    skip = 0
    labels = []
    for row in json.loads(index.read_text(encoding='utf-8')):
        label, samples = row[2], row[4]
        if type(samples) is not int or not 16000 <= samples <= 16000 * 600:
            raise ValueError('Bad sample count')
        if label == 'enroll' and not labels:
            skip += 4 + 4*samples + 4*1062*(samples//4000-3)
        elif label in ('knock', 'doorbell', 'alarm', 'control'):
            labels.append(f'{label} {samples}')
        else:
            raise ValueError('Use household labels. Any enrollment rows must precede all queries.')
    if not labels:
        raise ValueError('Empty query set')
    with tempfile.TemporaryDirectory() as tmp:
        meta = Path(tmp) / 'durations.txt'
        meta.write_text('\n'.join(labels), encoding='ascii')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, *CORE.glob('*.java'),
                        HERE/'AdvisorReplay.java'], check=True)
        with binary.open('rb') as stream:
            stream.seek(skip)
            subprocess.run(['java', '-Xmx512m', '-cp', tmp, 'AdvisorReplay', meta], stdin=stream, check=True)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('index', type=Path, help='Local JSON sidecar')
    cli.add_argument('binary', type=Path, help='Matching household feature cache')
    opts = cli.parse_args()
    replay(opts.index, opts.binary)
