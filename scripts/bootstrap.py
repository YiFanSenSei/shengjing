"""Download pinned development assets outside version control; stdlib only."""
import argparse
import hashlib
import json
from pathlib import Path
import urllib.request
import zipfile

ROOT=Path(__file__).resolve().parents[1]
GRADLE_SHA='f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6'
MODEL_SHA='10c95ea3eb9a7bb4cb8bddf6feb023250381008177ac162ce169694d05c317de'

def download(url,path,digest):
    path.parent.mkdir(parents=True,exist_ok=True)
    if path.exists() and hashlib.sha256(path.read_bytes()).hexdigest()==digest:
        return
    partial=path.with_suffix(path.suffix+'.download')
    with urllib.request.urlopen(url,timeout=120) as response, partial.open('wb') as output:
        while block:=response.read(1024*1024): output.write(block)
    if hashlib.sha256(partial.read_bytes()).hexdigest()!=digest:
        raise RuntimeError('Checksum mismatch; refusing to use downloaded asset')
    partial.replace(path)

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--model',action='store_true');parser.add_argument('--gradle',action='store_true')
    args=parser.parse_args()
    if args.model:
        download('https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite',ROOT/'apps/phone/src/main/assets/yamnet.tflite',MODEL_SHA)
        print('YAMNet ready (SHA-256 verified).')
        assets=ROOT/'apps/phone/src/main/assets'
        with zipfile.ZipFile(assets/'yamnet.tflite') as model:
            (assets/'yamnet_label_list.txt').write_bytes(model.read('yamnet_label_list.txt'))
        credits = json.loads((ROOT / 'evaluation/transfer-credits.json').read_text(encoding='utf8'))
        lines = ['端侧特征来自 Google YAMNet（Apache 2.0）。',
                 '声境使用 FSD50K 中的 CC0 和以下 CC BY 3.0 素材训练分类器。原音经过重采样和混音，应用内只包含模型。',
                 'https://creativecommons.org/licenses/by/3.0/']
        for item in credits:
            lines.append(f"{item['title']} · {item['author']}\n{item['source']}")
        rings = json.loads((ROOT / 'evaluation/ring-training.json').read_text(encoding='utf8'))
        rings.extend(json.loads((ROOT / 'evaluation/specialist-training.json').read_text(encoding='utf8')))
        rings.extend(json.loads((ROOT / 'evaluation/spectrum-training.json').read_text(encoding='utf8')))
        rings.extend(json.loads((ROOT / 'evaluation/room-training.json').read_text(encoding='utf8')))
        lines.append('门铃和闹钟分类器使用 FSD50K 和 Freesound 录音，经单声道重采样、背景混音，部分另作变速变调、滤波和混响处理。以下列出需署名的新增录音。')
        for item in rings:
            if item['license'] == 'CC0-1.0':
                continue
            if item['license'] not in ('CC-BY-3.0', 'CC-BY-4.0'):
                raise ValueError('Unknown training license')
            version = item['license'].split('-')[-1]
            lines.append(f"{item['title']} · {item['author']}\n{item['source']}\nhttps://creativecommons.org/licenses/by/{version}/")
        home = json.loads((ROOT / 'evaluation/home32-dev.json').read_text(encoding='utf8'))
        if (len(home) != 126 or len({r['id'] for r in home}) != len(home)
                or any(r['role'] != 'development' or r['split'] != 'train' or
                       not r['author'] or r['license'] not in ('CC0-1.0', 'CC-BY-4.0') for r in home)):
            raise ValueError('Unexpected RealDESED training credits')
        lines.append('门铃时序模型还使用 RealDESED 住宅录音，经单声道重采样和背景混音提取声音特征。'
                     '应用仅包含训练后的权重。以下按原始录音编号列出来源、署名及许可。')
        for item in home:
            license_url = ('https://creativecommons.org/licenses/by/4.0/' if item['license'] == 'CC-BY-4.0'
                           else 'https://creativecommons.org/publicdomain/zero/1.0/')
            lines.append(f"RealDESED · {item['member']} · {item['author']}\n{item['source']}\n{license_url}")
        (assets / 'credits.txt').write_text('\n\n'.join(lines), encoding='utf8')
    if args.gradle:
        archive=ROOT/'tmp/tools/gradle-8.11.1-bin.zip'
        download('https://services.gradle.org/distributions/gradle-8.11.1-bin.zip',archive,GRADLE_SHA)
        target=archive.parent.resolve()
        with zipfile.ZipFile(archive) as bundle:
            for member in bundle.infolist():
                if not (target/member.filename).resolve().is_relative_to(target):
                    raise RuntimeError('Unsafe archive path')
            bundle.extractall(target)
        binary=target/'gradle-8.11.1/bin/gradle'
        binary.chmod(0o755)
        print('Gradle 8.11.1 ready (SHA-256 verified).')
