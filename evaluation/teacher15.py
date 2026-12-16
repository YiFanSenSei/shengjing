"""Cache offline PretrainedSED outputs for the 708 RC12 training sources only."""
import argparse
import contextlib
import hashlib
import io
import itertools
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import numpy as np

import room_audio
import train_residence

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / 'tmp' / 'rc15-teacher'
UPSTREAM = CACHE / 'PretrainedSED'
REVISION = '1aa47e482f7e89904cba2338999345025d8b4e36'
WEIGHTS = {
    'frame_mn06': '5b8be0664ee194c0413010ae0c6886560f4fd98a9ca1a0c2825e409dfdf33472',
    'frame_mn10': '4a0fe320d5369987b772394c51881fb20a602967e6842f72f3e5c8181065ece7',
    'BEATs': 'db13a79ae90a0cfd0f9911a6a1d8cdb89324322bee642dcfe32de022123b8b54',
    'ATST-F': 'fbf2577958e3648d55ee8cea7e0e5260c4505fb0c13964e1ec81bc367cee5eda',
}
CHUNK = 160000
FRAME = 640
STEP = 4000


def aggregate(features, samples):
    """Average 40 ms frames in 250 ms bins, excluding all padding by duration."""
    starts = np.arange(0, samples, STEP)[:, None]
    ends = np.minimum(starts + STEP, samples)
    # 4000/640 = 6.25. Starts always align to a multiple of 1/4 frame.
    index = starts // FRAME + np.arange(7)
    left = np.maximum(index * FRAME, starts)
    right = np.minimum((index + 1) * FRAME, ends)
    overlap = np.maximum(0, right - left)
    if samples <= 0 or len(features) * FRAME < samples or np.any(overlap.sum(1) != (ends-starts)[:, 0]):
        raise ValueError('Unexpected prediction length')
    weights = (overlap / (ends - starts)).astype(np.float32)
    return np.einsum('ij,ijd->id', weights, features[np.minimum(index, len(features)-1)])


def load_model(name):
    from models import prediction_wrapper
    checkpoint = name + '_strong_1'
    with (CACHE / (checkpoint + '.pt')).open('rb') as file:
        if hashlib.file_digest(file, 'sha256').hexdigest() != WEIGHTS[name]:
            raise ValueError('Checkpoint SHA-256 mismatch for ' + name)
    prediction_wrapper.RESOURCES_FOLDER = str(CACHE)
    dim = 768
    if name.startswith('frame_mn'):
        from models.frame_mn.Frame_MN_wrapper import FrameMNWrapper
        from models.frame_mn.utils import NAME_TO_WIDTH
        with contextlib.redirect_stdout(io.StringIO()):
            base = FrameMNWrapper(NAME_TO_WIDTH(name))
        dim = base.frame_mn.lastconv_output_channels
    elif name == 'BEATs':
        from models.beats.BEATs_wrapper import BEATsWrapper
        base = BEATsWrapper()
    elif name == 'ATST-F':
        from models.atstframe.ATSTF_wrapper import ATSTWrapper
        base = ATSTWrapper()
    else:
        raise ValueError(name)
    # Pinned upstream loader uses torch.load(..., weights_only=True).
    return prediction_wrapper.PredictionsWrapper(base, checkpoint=checkpoint, embed_dim=dim).eval()


def segments(rows, downloads):
    def read(row):
        if row.get('split') != 'train':
            raise ValueError('Refusing non-training audio')
        audio = room_audio.load_ogg(room_audio.source_file(downloads, row, False))[0]
        if not len(audio) or not np.isfinite(audio).all():
            raise ValueError('Invalid waveform ' + row['id'])
        return row, audio

    # Bound read-ahead memory and preserve the manifest order across workers.
    with ThreadPoolExecutor(max_workers=3) as pool:
        for block in itertools.batched(rows, 24):
            for row, audio in pool.map(read, block):
                for start in range(0, len(audio), CHUNK):
                    part = audio[start:start+CHUNK]
                    yield row, len(audio), start, np.pad(part, (0, CHUNK-len(part)))


def extract(name, rows, downloads, batch_size, device):
    import torch
    from data_util.audioset_classes import as_strong_train_classes as classes
    if len(classes) != 447 or classes[135] != 'Doorbell' or classes[127] != 'Ding-dong':
        raise ValueError('Unexpected AudioSet Strong label order')
    folder = CACHE / name
    folder.mkdir(exist_ok=True)
    start_time = time.monotonic()
    model = load_model(name).to(device)
    # Capture the aligned representation immediately before the official strong head.
    embeddings = []
    model.strong_head.register_forward_pre_hook(lambda _, args: embeddings.append(args[0]))
    total = 0
    parts = []
    with torch.inference_mode():
        for batch in itertools.batched(segments(rows, downloads), batch_size):
            waveforms = torch.from_numpy(np.stack([x[-1] for x in batch])).to(device)
            if name == 'ATST-F':
                # AmplitudeToDB would treat a batch of 3-D spectra as a single clip.
                mel = torch.cat([model.mel_forward(x[None]) for x in waveforms])
            else:
                mel = model.mel_forward(waveforms)
            strong, _ = model(mel)
            p = strong.transpose(1, 2).sigmoid()
            vectors = torch.cat((p, embeddings.pop()), dim=2).cpu().numpy()
            if vectors.shape != (len(batch), CHUNK//FRAME, len(classes)+model.embed_dim):
                raise ValueError('Unexpected model outputs')
            for (row, samples, start, _), vector in zip(batch, vectors, strict=True):
                if start != len(parts) * CHUNK:
                    raise ValueError('Non-contiguous audio segments')
                parts.append(vector)
                if start + CHUNK < samples:
                    continue
                averaged = aggregate(np.concatenate(parts), samples)
                parts.clear()
                p, e = averaged[:, :len(classes)], averaged[:, len(classes):].astype(np.float16)
                if not np.isfinite(e).all() or not np.isfinite(p).all() or p.min() < 0 or p.max() > 1:
                    raise ValueError('Invalid teacher scores for ' + row['id'])
                path = folder / (row['id'] + '.npz')
                temporary = path.with_suffix('.tmp.npz')
                np.savez(temporary, p=p, e=e, classes=classes, n_samples=samples,
                         audio_sha256=row['sha256'], weights_sha256=WEIGHTS[name])
                temporary.replace(path)
                total += 1
                if total == 1 or total % 100 == 0 or total == len(rows):
                    print(name, total, '/', len(rows), row['id'], e.shape,
                          round(time.monotonic()-start_time, 1), 's', flush=True)
        if total != len(rows) or parts:
            raise ValueError('Incomplete teacher cache')


def check_cache(names, rows, downloads):
    """Check saved arrays and time axes without rerunning neural inference."""
    import soundfile
    from data_util.audioset_classes import as_strong_train_classes as classes
    dims = {'frame_mn06': 576, 'frame_mn10': 960, 'BEATs': 768, 'ATST-F': 768}
    total = 0
    for row in rows:
        audio = soundfile.info(room_audio.source_file(downloads, row, False))
        n = (audio.frames * 16000 + audio.samplerate - 1) // audio.samplerate
        steps = (n + STEP - 1) // STEP
        total += steps
        for name in names:
            path = CACHE / name / (row['id'] + '.npz')
            with np.load(path, allow_pickle=False) as data:
                p, e = data['p'], data['e']
                if (str(data['audio_sha256']) != row['sha256']
                        or str(data['weights_sha256']) != WEIGHTS[name]
                        or int(data['n_samples']) != n or not np.array_equal(data['classes'], classes)
                        or p.shape != (steps, 447) or p.dtype != np.float32
                        or e.shape != (steps, dims[name]) or e.dtype != np.float16
                        or not np.isfinite(p).all() or not np.isfinite(e).all()
                        or p.min() < 0 or p.max() > 1):
                    raise ValueError('Invalid teacher cache ' + str(path))
    print('Verified', names, len(rows), 'recordings,', total, 'steps per teacher')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('models', choices=WEIGHTS, nargs='+')
    parser.add_argument('--downloads', type=Path, default=ROOT.parent / '数据集资料' / 'audio-downloads')
    parser.add_argument('--batch', type=int, default=8)
    parser.add_argument('--threads', type=int, default=4)
    parser.add_argument('--device', choices=('cpu', 'cuda'), default='cpu')
    parser.add_argument('--check', action='store_true', help='Verify existing caches without inference')
    args = parser.parse_args()
    rows = train_residence.sources()
    if len(rows) != 708 or any(row.get('split') != 'train' for row in rows):
        raise ValueError('Refusing non-training sources')
    git = ['git', '-C', str(UPSTREAM)]
    if (subprocess.check_output(git+['rev-parse', 'HEAD'], text=True).strip() != REVISION
            or subprocess.check_output(git+['status', '--porcelain'])):
        raise ValueError('Check PretrainedSED checkout, expected clean ' + REVISION)
    runtime = ROOT / 'tmp' / 'rc15'
    sys.path[:0] = [str(runtime / ('ptcpu' if args.device == 'cpu' else 'torch')),
                    str(runtime / 'ptdeps'), str(UPSTREAM)]
    if args.check:
        check_cache(args.models, rows, args.downloads)
        return
    import torch
    torch.set_num_threads(args.threads)
    print(torch.__version__, args.device, flush=True)
    for name in args.models:
        extract(name, rows, args.downloads, args.batch, args.device)


if __name__ == '__main__':
    main()
