"""Offline short-window CNN comparison, trained on weak CC0 clip labels only."""
import argparse
from collections import Counter
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path

os.environ.setdefault('TF_CPP_MIN_LOG_LEVEL', '2')
os.environ.setdefault('OPENBLAS_NUM_THREADS', '1')
os.environ.setdefault('OMP_NUM_THREADS', '2')

import numpy as np
from scipy.fft import rfft
import tensorflow as tf

from audio_baseline import DEMAND
from continuous_background import read_background
from impact_replay import CONDITIONS, sources
from transfer_audio import manifest

TARGETS = ('knock', 'doorbell')
SEED = 704
BAG_SIZE = 5
CHECKPOINTS = (6, 12, 18, 24)
MAX_FALSE_RATE = 0.02


@dataclass
class Clip:
    split: str
    label: str
    condition: str
    windows: np.ndarray


def features(audio, mel):
    # 25 ms Hann frames, 10 ms hop. 64 frames span 655 ms. Keep the phone's
    # 250 ms decision cadence, using the final 655 ms before each decision.
    frames = np.lib.stride_tricks.sliding_window_view(audio, 400)[::160]
    spectrum = rfft(frames * np.hanning(400).astype(np.float32), n=512)
    power = np.abs(spectrum) ** 2 @ mel
    log_mel = np.log(np.maximum(1e-8, power))
    # First decision is at 1 s. Start at 340 ms so the final sample precedes
    # the decision by 5 ms, keeping a fixed short-time Fourier transform grid.
    windows = np.lib.stride_tricks.sliding_window_view(log_mel, 64, axis=0)
    windows = windows[34::25][:len(audio) // 4000 - 3].transpose(0, 2, 1)
    peak = windows.max(axis=(1, 2), keepdims=True)
    normalized = np.clip((windows - peak) / 6 + 1, -1, 1)
    normalized[peak[:, 0, 0] <= np.log(1e-7)] = -1
    return normalized[..., None], peak.ravel()


def examples(downloads, rows, fetch):
    mel = tf.signal.linear_to_mel_weight_matrix(40, 257, 16000, 60, 7700).numpy()
    backgrounds = {name: read_background(downloads, name) for name in DEMAND}
    for key, audio, row, condition, _ in sources(downloads, rows, backgrounds, fetch):
        if row['split'] == 'paired':
            continue
        windows, energy = features(audio, mel)
        if row['split'] == 'train':
            # Training labels describe whole files. Draw the loudest window from
            # each time partition, allowing any instance to explain a clip label.
            partitions = np.array_split(np.arange(len(windows)), BAG_SIZE)
            indices = [chunk[energy[chunk].argmax()] if len(chunk) else energy.argmax()
                       for chunk in partitions]
            windows = windows[indices]
        yield Clip(row['split'], row['label'], key if row['split'] == 'background' else condition, windows)


def build_models():
    layers = tf.keras.layers
    frame = tf.keras.Sequential([
        layers.Input((64, 40, 1)),
        layers.Conv2D(16, (5, 3), strides=(2, 1), padding='same', activation='relu'),
        layers.MaxPooling2D(),
        layers.Conv2D(24, (3, 3), padding='same', activation='relu'),
        layers.MaxPooling2D(),
        layers.Conv2D(32, (3, 3), padding='same', activation='relu'),
        layers.GlobalMaxPooling2D(),
        layers.Dropout(0.2),
        layers.Dense(len(TARGETS)),
    ])
    bag = tf.keras.Sequential([
        layers.Input((BAG_SIZE, 64, 40, 1)),
        layers.TimeDistributed(frame),
        layers.GlobalMaxPooling1D(),
    ])
    bag.compile(optimizer=tf.keras.optimizers.Adam(0.002),
                loss=tf.keras.losses.BinaryCrossentropy(from_logits=True))
    return frame, bag


def predict(frame, clips):
    flat = np.concatenate([c.windows for c in clips])
    logits = np.concatenate([frame(flat[i:i + 256], training=False).numpy()
                             for i in range(0, len(flat), 256)])
    offsets = np.cumsum([0] + [len(c.windows) for c in clips[:-1]])
    return np.maximum.reduceat(logits, offsets, axis=0)


def tune(scores, truth, conditions):
    # At most 2% negative clips may fire in each validation condition separately.
    # Advance one float above the first disallowed score, including ties.
    cutoffs = []
    for i in range(len(TARGETS)):
        bounds = []
        for condition in CONDITIONS:
            negatives = scores[(conditions == condition) & ~truth[:, i], i]
            ceiling = int(len(negatives) * MAX_FALSE_RATE)
            boundary = np.sort(negatives)[::-1][ceiling]
            bounds.append(np.nextafter(boundary, np.float32(np.inf)))
        cutoffs.append(max(bounds))
    cutoffs = np.asarray(cutoffs)
    recall = ((scores >= cutoffs) & truth).sum(axis=0) / truth.sum(axis=0)
    return cutoffs, float(recall.mean())


def labels(clips):
    return np.array([[c.label == kind for kind in TARGETS] for c in clips])


def fit(train, validation):
    frame, bag = build_models()
    x = np.stack([c.windows for c in train])
    y = labels(train).astype(np.float32)
    truth = labels(validation)
    conditions = np.array([c.condition for c in validation])
    rng = np.random.default_rng(SEED)
    sizes = Counter(c.label for c in train)
    weights = np.array([len(train) / len(sizes) / sizes[c.label] for c in train], np.float32)
    best = -1
    history = {}
    for epoch in range(1, max(CHECKPOINTS) + 1):
        order = rng.permutation(len(train))
        for start in range(0, len(train), 24):
            indices = order[start:start + 24]
            bag.train_on_batch(x[indices], y[indices], sample_weight=weights[indices])
        if epoch in CHECKPOINTS:
            cutoffs, score = tune(predict(frame, validation), truth, conditions)
            history[str(epoch)] = score
            print(f'Epoch {epoch}: validation mean recall {score:.3f}', flush=True)
            if score > best:
                best = score
                epoch_chosen, thresholds, selected_weights = epoch, cutoffs, frame.get_weights()
    frame.set_weights(selected_weights)
    return frame, thresholds, epoch_chosen, history


def summarize(clips, scores, thresholds):
    result = {}
    for clip, predictions in zip(clips, scores >= thresholds):
        group = result.setdefault(clip.split, {}).setdefault(clip.condition, {})
        for target, prediction in zip(TARGETS, predictions):
            metrics = group.setdefault(target, dict(positive=0, hits=0, negative=0, false_clips=0))
            positive = clip.label == target
            metrics['positive' if positive else 'negative'] += 1
            metrics['hits' if positive else 'false_clips'] += int(prediction)
    return result


def run(downloads, model_path, fetch):
    tf.config.threading.set_inter_op_parallelism_threads(1)
    tf.config.threading.set_intra_op_parallelism_threads(2)
    tf.keras.utils.set_random_seed(SEED)
    tf.config.experimental.enable_op_determinism()
    rows = manifest()
    counts = Counter(row['label'] for row in rows if row['split'] == 'train')
    print('Training sources:', counts, flush=True)
    clips = list(examples(downloads, rows, fetch))
    train = [c for c in clips if c.split == 'train']
    validation = [c for c in clips if c.split == 'val']
    frame, thresholds, epoch, history = fit(train, validation)
    model_path.parent.mkdir(parents=True, exist_ok=True)
    frame.save(model_path)
    # Replay the serialized candidate so an incompatible export cannot pass silently.
    frame = tf.keras.models.load_model(model_path, compile=False)
    evaluation = [c for c in clips if c.split != 'train']
    scores = predict(frame, evaluation)
    return dict(seed=SEED, tensorflow=tf.__version__, keras=tf.keras.__version__,
                parameters=frame.count_params(), training_sources=counts,
                manifest_sha256=hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest(),
                max_validation_false_rate=MAX_FALSE_RATE, validation_mean_recall=history,
                selected_epoch=epoch, logit_thresholds=dict(zip(TARGETS, thresholds.tolist())),
                results=summarize(evaluation, scores, thresholds))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ('downloads', 'model_path', 'report'):
        parser.add_argument(key, type=Path)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    report = run(args.downloads, args.model_path, args.fetch)
    args.report.write_text(json.dumps(report, indent=2, allow_nan=False) + '\n', encoding='utf-8')
