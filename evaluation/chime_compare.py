"""Match out-of-fold predictions; choose one CNN before testing unfamiliar sounds."""
import argparse
import json
from pathlib import Path

import numpy as np

from room_validation import metrics
from room_audio import HERE, records


def read(p):
    return json.loads(p.read_text(encoding='utf8'))


def cutoff(negative, rate=.02):
    # Strictly above the highest excess score, even when scores are tied.
    top = sorted(map(float, negative),reverse=True)[int(len(negative)*rate)]
    return float(np.nextafter(np.float32(top), np.float32(np.inf)))


def compare(labels, conditions, outputs):
    result = {}
    thresholds = {}
    for name, scores in outputs.items():
        for index, label in enumerate(('doorbell','alarm')):
            truth = labels == label
            rules = []
            for c in ('clean','0dB','filtered'):
                mask = conditions==c
                rules.append(cutoff(scores[mask & ~truth,index]))
                result[f'{name}/{label}/{c}'] = metrics(truth[mask],scores[mask,index])
            thresholds[f'{name}/{label}'] = max(rules)
    return result, thresholds


def select(cnn, baseline):
    folds = read(HERE/'room-folds.json')
    audit = {r['id']:r['action'] for r in read(HERE/'chime-audit.json')}
    groups = read(HERE/'chime-groups.json')
    if len({(group, folds[k]) for k,group in groups.items()}) != len(set(groups.values())):
        raise ValueError('Author in both training and validation')
    labels, conditions, raw, room = [], [], [], []
    epochs = (6, 12, 18, 24)
    preds = {epoch:[] for epoch in epochs}
    rows = records()
    for fold in range(4):
        refs = read(baseline/f'reference{fold}.json')
        expected = [[audit.get(r['id'],r['label']),c] for r in rows
                    if folds[r['id']]==fold and audit.get(r['id'])!='exclude'
                    for c in ('clean','0dB','filtered') if c!='filtered' or r['label']!='knock']
        if expected != [row[:2] for row in refs]:
            raise ValueError('Incorrect comparison set')
        for label,c,db,alarm,rd,ra in refs:
            labels.append(label)
            conditions.append(c)
            raw.append([db,alarm])
            room.append([rd,ra])
        for epoch in epochs:
            model = read(cnn/f'fold{fold}-{epoch}.json')
            if expected != [row[:2] for row in model]:
                raise ValueError('Missing or mismatched fold predictions')
            preds[epoch].extend(row[2:] for row in model)
    labels,conditions = np.array(labels),np.array(conditions)
    outputs = {f'cnn-{k}':np.array(v) for k,v in preds.items()}
    reports, thresholds = compare(labels,conditions,outputs)
    # Macro mean gives equal weight to each sound and each acoustic condition.
    means = {k:float(np.mean([v['average_precision'] for n,v in reports.items()
                             if n.startswith(f'cnn-{k}/')])) for k in epochs}
    chosen = max(epochs,key=means.get)
    scores = {'yamnet':np.array(raw),'room':np.array(room),'cnn':outputs[f'cnn-{chosen}']}
    results, thresholds = compare(labels,conditions,scores)
    return dict(epoch=chosen, selection_ap=means, metrics=results, thresholds=thresholds)


if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('cnn','reference','output'):
        parser.add_argument(arg,type=Path)
    args = parser.parse_args()
    report = select(args.cnn,args.reference)
    print('Selected',report['epoch'],report['selection_ap'])
    args.output.write_text(json.dumps(report,indent=2,sort_keys=True)+'\n',encoding='utf8')
