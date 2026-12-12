"""Replay five onset offsets against frozen three-example household melodies."""
import argparse
from collections import defaultdict
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile

if __package__:
    from . import melody_replay as replay
else:
    import melody_replay as replay

OFFSETS = (0, 10, 20, 30, 40)


def inputs(cache):
    """Use the official manifest and only pass PCM to the JVM via an anonymous pipe."""
    batches, profiles, _ = replay.plan(replay.BATCHES)
    records = {key: [] for key in profiles}
    for name, spec in batches.items():
        prefix = cache/name
        rows = replay.check_index(prefix, spec)
        with prefix.with_suffix('.bin').open('rb') as stream:
            for key, event, label, condition, n in rows:
                header = stream.read(4)
                if not 16000 <= n <= 16000*600 or header != struct.pack('>i', n):
                    raise ValueError('Bad track length: '+name)
                if key in profiles and label in ('enroll', 'doorbell'):
                    pcm = stream.read(4*n)
                    if len(pcm) != 4*n:
                        raise ValueError('Truncated PCM: '+name)
                    records[key].append((event, label, condition, header+pcm))
                else:
                    stream.seek(4*n, 1)
                stream.seek(4*replay.FRAME_FLOATS*(n//4000-3), 1)
            if stream.read(5) != struct.pack('>i', -1):
                raise ValueError('Bad cache terminator: '+name)
    data = bytearray()
    queries = {}
    for key, items in records.items():
        if len(items) < 4 or any(row[1] != ('enroll' if i < 3 else 'doorbell')
                                 for i, row in enumerate(items)):
            raise ValueError('Invalid lesson for '+key)
        data.extend(struct.pack('>i', len(items)-3))
        for _, _, _, raw in items:
            data.extend(raw)
        queries[key] = [(event, condition) for event, _, condition, _ in items[3:]]
    data.extend(struct.pack('>i', -1))
    return data, queries


def run(data):
    engine = replay.ROOT/'agent/engine/src/main/java/org/shengjing/core'
    jdk = Path(os.environ['JAVA_HOME'])/'bin' if os.environ.get('JAVA_HOME') else None
    with tempfile.TemporaryDirectory() as classes:
        subprocess.run([jdk/'javac' if jdk else 'javac', '-encoding', 'UTF-8', '-d', classes,
                        *engine.glob('*.java'), replay.HERE/'MelodyOffsets.java'], check=True)
        out = subprocess.check_output([jdk/'java' if jdk else 'java', '-cp', classes,
                                       'MelodyOffsets', *map(str, OFFSETS)], input=data)
    return iter(out.decode('ascii').splitlines())


def counts(rows):
    always = rows.count('1'*len(OFFSETS))
    never = rows.count('0'*len(OFFSETS))
    return dict(trials=len(rows), hits=[col.count('1') for col in zip(*rows, strict=True)],
                always=always, sensitive=len(rows)-always-never, never=never)


def evaluate(cache):
    data, queries = inputs(cache)
    lines = run(data)
    profiles, conditions = {}, defaultdict(list)
    for key, cases in queries.items():
        model, results = next(lines), []
        for event, condition in cases:
            hits = next(lines)
            if len(hits) != len(OFFSETS) or set(hits)-set('01') or (model == 'none' and '1' in hits):
                raise ValueError('Invalid offset result: '+key)
            conditions[condition].append(hits)
            results.append(dict(event=event, condition=condition, hits=hits))
        profiles[key] = dict(model=model, events=results, **counts([r['hits'] for r in results]))
    if next(lines, None) is not None:
        raise ValueError('Unexpected replay output')
    return dict(batches=list(replay.BATCHES), offsets_ms=OFFSETS,
                scope='Raw positive-only melody matches. Missing templates count as misses. '
                      'Each bit corresponds to one offset. No YAMNet, gate or reminder policy.',
                input_sha256=hashlib.sha256(data).hexdigest(),
                learned=sum(p['model'] != 'none' for p in profiles.values()),
                total=counts([h for rows in conditions.values() for h in rows]),
                by_condition={k: counts(v) for k, v in conditions.items()}, profiles=profiles)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--cache-root', type=Path, required=True, help='Directory with h29 and t30 caches')
    args = parser.parse_args()
    report = evaluate(args.cache_root)
    args.output.write_text(json.dumps(report, indent=2, sort_keys=True)+'\n', encoding='utf8')
    print(report['total'])
