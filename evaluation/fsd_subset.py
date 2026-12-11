"""Fetch a deterministic FSD50K subset for offline doorbell and knock evaluation."""
import argparse
import csv
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import time
import urllib.request
import requests

REV = 'ccf1acaff12f3f4a4c10052dddafbb6d22152c9b'
BASE = 'https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/' + REV
CONTROLS = ('Bicycle_bell', 'Church_bell', 'Telephone', 'Wind_chime', 'Clock')


def select(labels):
    items = []
    for file in ('dev', 'eval'):
        with (labels / (file + '.csv')).open(encoding='utf-8-sig', newline='') as stream:
            for row in csv.DictReader(stream):
                tags = row['labels'].split(',')
                group = next((tag for tag in ('Doorbell','Knock',*CONTROLS) if tag in tags), None)
                if group:
                    items.append(dict(id=row['fname'], split=row.get('split') or file,
                                      group=group, labels=tags, path=f"clips/{file}/{row['fname']}.wav"))
    selected = []
    for split in ('train','val','eval'):
        for group in ('Doorbell','Knock',*CONTROLS):
            choices = sorted((x for x in items if (x['split'],x['group']) == (split,group)),
                             key=lambda x:hashlib.sha256(x['id'].encode()).digest())
            limit = len(choices) if group=='Doorbell' else 32 if group=='Knock' else 12
            selected.extend(choices[:limit])
    return selected


def download(directory, item):
    dest = directory / (item['id']+'.wav')
    # HF serves a content-addressed LFS digest in the resolve response.
    url = BASE + '/' + item['path']
    for attempt in range(3):
        try:
            redirect = requests.head(url, allow_redirects=False, timeout=25)
            redirect.raise_for_status()
            expected = redirect.headers.get('x-linked-etag','').strip('"')
            if len(expected)!=64:
                raise ValueError('Missing LFS digest for '+item['id'])
            if not dest.exists() or hashlib.sha256(dest.read_bytes()).hexdigest()!=expected:
                with urllib.request.urlopen(url, timeout=45) as response:
                    data = response.read(8_000_001)
                if len(data)>8_000_000 or hashlib.sha256(data).hexdigest()!=expected:
                    raise ValueError('Unexpected clip content for '+item['id'])
                temp=dest.with_suffix('.partial')
                temp.write_bytes(data)
                temp.replace(dest)
            return dict(item,sha256=expected)
        except Exception:
            if attempt==2: raise
            time.sleep(2**attempt)


def save_attribution(rows,directory):
    credits={}
    for split in ('dev','eval'):
        url=f'{BASE}/metadata/{split}_clips_info_FSD50K.json'
        with requests.get(url,timeout=90) as response:
            response.raise_for_status()
            metadata=response.json()
        for row in rows:
            if row['path'].startswith(f'clips/{split}/'):
                info=metadata[row['id']]
                credits[row['id']]={key:info[key] for key in ('title','license','uploader')}
                credits[row['id']]['source']='https://freesound.org/s/'+row['id']+'/'
    (directory/'attribution.json').write_text(json.dumps(credits,ensure_ascii=False,indent=2),encoding='utf-8')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('ground_truth',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    selected=select(args.ground_truth)
    with ThreadPoolExecutor(max_workers=5) as pool:
        rows=[]
        for row in pool.map(lambda x:download(args.output,x),selected):
            rows.append(row)
            if len(rows)%50==0: print(f'{len(rows)}/{len(selected)}',flush=True)
    save_attribution(rows,args.output)
    (args.output/'manifest.json').write_text(json.dumps(dict(revision=REV,clips=rows),indent=2),encoding='utf-8')
    print(len(rows),'clips verified')
