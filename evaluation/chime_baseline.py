"""Re-fit the Beta 7 feature heads on exactly the CNN folds and audited labels."""
import argparse
import json
from pathlib import Path
import numpy as np

from room_audio import HERE, cache_file, records
from room_validation import predictions


def audited():
    changes = {r['id']: r['action'] for r in json.loads((HERE/'chime-audit.json').read_text(encoding='utf8'))}
    folds = json.loads((HERE/'room-folds.json').read_text(encoding='utf8'))
    return [dict(r, audited_label=changes.get(r['id'], r['label']), fold=folds[r['id']])
            for r in records() if changes.get(r['id'])!='exclude']


def compare(folder, output):
    rows = audited()
    for fold in range(4):
        train = [r for r in rows if r['fold']!=fold]
        val = [r for r in rows if r['fold']==fold]
        if any(r['split']!='train' for r in train+val):
            raise ValueError('Validation audio in training experiment')
        scores = predictions(folder,train,val)
        labels = []
        for r in val:
            with np.load(cache_file(folder,r), allow_pickle=False) as f:
                parts = np.split(f['y'], np.cumsum(f['sizes'])[:-1])
                for j,c in ((0,'clean'),(2,'0dB'),(5,'filtered')):
                    if j < len(parts):
                        cues = parts[j]
                        labels.append([r['audited_label'], c, float(cues[:,:2].max()), float(cues[:,7].max())])
        # Use the Beta 7 combination selected before this experiment.
        result = [row+[float(b),float(a)] for row,b,a in
                  zip(labels,scores['balanced','doorbell'],scores['augmented','alarm'],strict=True)]
        (output/f'reference{fold}.json').write_text(json.dumps(result),encoding='utf8')
        print('Fold',fold,len(result),'views',flush=True)


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('room_cache',type=Path)
    parser.add_argument('output',type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True,exist_ok=True)
    compare(args.room_cache,args.output)
