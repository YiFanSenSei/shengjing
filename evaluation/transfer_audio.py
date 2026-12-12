"""Extract pooled YAMNet features and original scores in one phone-sized pass."""
import hashlib
from itertools import islice
import json
from pathlib import Path
import struct
import zipfile

import numpy as np

from audio_baseline import DEMAND, MODEL_SHA
from continuous_background import read_background
from impact_replay import CONDITIONS, LABELS, sources


FEATURE_SHA = 'fe3165b659377dcf4f8fcf92d526118f259c89ed81f2f09af7572ee7dce98fdf'


def expose_embedding(original: bytes) -> bytes:
    """Add tensor 115 to this pinned TFLite subgraph's outputs, leaving all weights intact."""
    if hashlib.sha256(original).hexdigest() != MODEL_SHA:
        raise ValueError('Unexpected YAMNet revision')
    data = bytearray(original)
    # FlatBuffers use relative offsets. In this exact model the vector pointer is
    # at 3836216. Append an aligned [original scores, pooled features] vector.
    data.extend(bytes(-len(data) % 4))
    pointer = 3836216
    struct.pack_into('<I', data, pointer, len(data) - pointer)
    data.extend(struct.pack('<Iii', 2, 120, 115))
    if hashlib.sha256(data).hexdigest() != FEATURE_SHA:
        raise ValueError('Unexpected feature graph')
    return bytes(data)


def extractor(model):
    import tensorflow as tf
    graph = expose_embedding(model.read_bytes())
    with zipfile.ZipFile(model) as archive:
        labels = archive.read('yamnet_label_list.txt').decode().splitlines()
    indices = [labels.index(name) for name in LABELS]
    interpreter = tf.lite.Interpreter(model_content=graph, num_threads=2)
    interpreter.allocate_tensors()
    input_id = interpreter.get_input_details()[0]['index']
    scores, features = interpreter.get_output_details()
    if (tuple(features['shape']) != (1, 1, 1, 1024)
            or features['dtype'] != np.int8 or features['quantization'][1] != -128):
        raise ValueError('Unexpected feature shape')

    def windows(audio):
        frames = []
        for end in range(16000, len(audio) + 1, 4000):
            interpreter.set_tensor(input_id, audio[end - 15600:end])
            interpreter.invoke()
            base = interpreter.get_tensor(scores['index'])[0, indices]
            # Undo int8 zero point before normalization. The common positive
            # quantization scale cancels in the L2-normalized projection.
            pooled = interpreter.get_tensor(features['index']).ravel().astype(np.float32) + 128
            frames.append(np.concatenate((base, pooled)))
        return np.stack(frames)
    return windows


def manifest(include_attributed=False):
    folder = Path(__file__).parent
    bells = set(json.loads((folder / 'doorbell-training-ids.json').read_text()))
    rows = json.loads((folder / 'knock-training-cc0.json').read_text())
    for row in rows:
        if row['split'] != 'train' or row['license'] != 'CC0-1.0':
            raise ValueError('Unexpected training source')
        if row['id'] in bells:
            row['label'] = 'doorbell'
            bells.remove(row['id'])
    if bells:
        raise ValueError('Missing training doorbell')
    # FSD50K authors of these train sounds also contributed to our val or
    # regression subsets, so omit their recordings from the two new heads.
    excluded = {'88243', '383594', '383599', '383596', '383624', '390155',
                '426736', '369114', '369073', '369086', '369138', '369076', '323783'}
    rows = [row for row in rows if row['id'] not in excluded]
    if include_attributed:
        additions = json.loads((folder / 'transfer-credits.json').read_text(encoding='utf8'))
        if any(r['split'] != 'train' or r['license'] != 'CC-BY-3.0'
               or not r['title'] or not r['author'] or not r['source'] for r in additions):
            raise ValueError('Incomplete attribution')
        rows.extend(additions)
    for name in ('recognition-corpus', 'recognition-015-corpus', 'recognition-015-extra',
                 'recognition-015-frozen'):
        rows.extend(json.loads((folder / (name + '.json')).read_text()))
    if len({row['sha256'] for row in rows}) != len(rows):
        raise ValueError('Duplicate recording')
    return rows


def tracks(downloads, model, rows, fetch):
    backgrounds = {key: read_background(downloads, key) for key in DEMAND}
    infer = extractor(model)
    # Keep the reproducible clip mixes but skip the appended alarm-pair task,
    # which also requires external recordings absent from a training-only run.
    clips = islice(sources(downloads, rows, backgrounds, fetch), len(rows) * len(CONDITIONS))
    for key, audio, row, condition, _ in clips:
        yield key, row, condition, audio, infer(audio)
    if any(row['split'] != 'train' for row in rows):
        for key, audio in backgrounds.items():
            yield key, dict(split='background', label='control'), 'clean', audio, infer(audio)
