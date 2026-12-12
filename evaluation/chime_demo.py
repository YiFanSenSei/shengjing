"""Build a standalone local demo from a trained model and verified holdout28 audio."""
import argparse
import base64
import io
import json
from pathlib import Path

import numpy as np
from scipy.io import wavfile

from ring_replay import HERE, load_ogg, source_file, validation, vorbis_audio
from train_chime_cnn import TARGETS, tf

TITLES = {
    'commons-DoorBell_003': '机械蜂鸣门铃',
    'commons-DoorBell_006': '双音机械门铃',
    'commons-Mechanical_doorbel': '日式机械门铃',
    '72197': '商店门口的挂铃',
    'kr-13254432': '家用对讲门铃 · 13',
    'kr-13254434': '家用对讲门铃 · 15',
    'kr-13254437': '家用对讲门铃 · 18',
    'kr-13254438': '家用对讲门铃 · 19',
    'kr-13254673': '住宅门铃 · E',
    'kr-13254676': '公寓门铃 · H',
    'kr-13242992': '时钟闹铃',
    'kr-13254462': '叮铃声闹钟',
    'kr-13254501': '电子闹钟',
    'kr-13254217': '电梯到达提示音',
    'kr-13254468': '自行车铃',
    'kr-13254499': '微波炉按键声',
    'kr-13254506': '地铁车门开合声',
    'kr-13254513': '电话铃声',
    'kr-13254970': '手机自拍倒计时',
    'kr-13264352': '电风扇定时开关',
    'kr-13264623': '筷子敲击金属',
}
KINDS = {'doorbell': '门铃', 'alarm': '闹钟', 'control': '其他声音'}
LICENSES = {
    'CC0-1.0': 'https://creativecommons.org/publicdomain/zero/1.0/',
    'CC-BY-SA-3.0': 'https://creativecommons.org/licenses/by-sa/3.0/',
    'CC-BY-3.0': 'https://creativecommons.org/licenses/by/3.0/',
    'CC-BY-4.0': 'https://creativecommons.org/licenses/by/4.0/',
}


def parameters(model):
    """Fold inference-time batch normalization into each convolution."""
    layers = tf.keras.layers
    blocks = []
    for i, layer in enumerate(model.layers):
        if not isinstance(layer, layers.Conv2D):
            continue
        bn = model.layers[i+1]
        if (not isinstance(bn, layers.BatchNormalization) or layer.strides != (2, 2)
                or layer.padding != 'same' or layer.kernel_size[0] != layer.kernel_size[1]):
            raise ValueError('Unsupported convolution block')
        kernel, = layer.get_weights()
        gamma, beta, mean, variance = bn.get_weights()
        scale = gamma / np.sqrt(variance + bn.epsilon)
        blocks.append([kernel.shape[0], kernel.shape[-1],
                       (kernel*scale).ravel().tolist(), (beta-mean*scale).tolist()])
    head, bias = model.layers[-1].get_weights()
    if len(blocks) != 4 or head.shape != (blocks[-1][1]*2, 2):
        raise ValueError('Unexpected classifier shape')
    return dict(blocks=blocks, head=head.ravel().tolist(), bias=bias.tolist())


def examples(downloads, trial):
    rows = validation('holdout28')
    outcomes = json.loads(trial.read_text(encoding='utf8'))['first_by_clip']
    if len(rows) != 21 or {row['id'] for row in rows} != set(TITLES):
        raise ValueError('Unexpected holdout28 manifest')
    for row in rows:
        path = source_file(downloads, row, False)
        audio = load_ogg(vorbis_audio(path.read_bytes()) if path.suffix == '.ogv' else path)[0]
        if not 0 < len(audio) <= 75*16000 or not np.isfinite(audio).all():
            raise ValueError('Invalid recording: ' + row['id'])
        buffer = io.BytesIO()
        wavfile.write(buffer, 16000, audio.astype(np.float32))
        yield dict(first=outcomes[row['id']], title=TITLES[row['id']], original=row['title'], kind=KINDS[row['label']],
                   author=row['author'], license=row['license'], licenseUrl=LICENSES[row['license']],
                   url=row['source'], audio='data:audio/wav;base64,' +
                   base64.b64encode(buffer.getvalue()).decode('ascii'))


def inline(value):
    return json.dumps(value, separators=(',', ':'), allow_nan=False).replace('<', r'\u003c')


def build(checkpoint, downloads, destination, validation_file, trial):
    if destination.suffix.lower() != '.html' or destination.resolve() == (HERE/'chime-demo.html').resolve():
        raise ValueError('Use a dedicated HTML output file')
    model = tf.keras.models.load_model(checkpoint, compile=False)
    thresholds = json.loads(validation_file.read_text(encoding='utf8'))['thresholds']
    cutoffs = [thresholds['cnn/'+label] for label in TARGETS]
    script = (HERE/'chime_web.js').read_text(encoding='utf8')
    page = (HERE/'chime-demo.html').read_text(encoding='utf8')
    script = script.replace('__CNN_PARAMETERS__', inline(parameters(model)))
    page = page.replace('/*__INFERENCE__*/', script)
    page = page.replace('/*__CUTOFFS__*/null', inline(cutoffs))
    page = page.replace('/*__SAMPLES__*/null', inline(list(examples(downloads,trial))))
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(page, encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('checkpoint', type=Path)
    parser.add_argument('downloads', type=Path)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--validation',type=Path,default=HERE/'chime-validation.json')
    parser.add_argument('--trial',type=Path,default=HERE/'chime-trial.json')
    args = parser.parse_args()
    build(args.checkpoint, args.downloads, args.destination, args.validation, args.trial)
