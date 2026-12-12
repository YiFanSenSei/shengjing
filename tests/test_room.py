"""Check freeze boundaries, fold isolation and paired replay accounting without audio."""
from collections import Counter
import json
from pathlib import Path
import unittest
from urllib.parse import urlsplit


class RoomTest(unittest.TestCase):
    def read(self, name):
        path = Path(__file__).resolve().parents[1] / 'evaluation' / (name + '.json')
        return json.loads(path.read_text(encoding='utf8'))

    def test_manifest_isolation_and_credit_fields(self):
        train = self.read('room-training')
        held = self.read('holdout27')
        self.assertEqual(Counter(r['label'] for r in train), Counter(doorbell=8, alarm=3, control=56))
        self.assertEqual(Counter(r['label'] for r in held), Counter(doorbell=12, alarm=4, control=8))
        previous = [r for name in ('ring-training', 'specialist-training', 'spectrum-training',
                    'transfer-credits', 'knock-training-cc0', 'holdout2', 'holdout21', 'holdout22',
                    'holdout24', 'holdout25', 'holdout26', 'recognition-corpus',
                    'recognition-015-corpus', 'recognition-015-extra', 'recognition-015-frozen')
                    for r in self.read(name)]
        for field in ('id', 'sha256'):
            def value(row):
                return row.get(field, '').removeprefix('fs-').casefold()
            new = {value(r) for r in train + held}
            self.assertEqual(len(new), len(train + held))
            self.assertFalse(new & {value(r) for r in previous})
        self.assertEqual({r['split'] for r in train}, {'train'})
        self.assertEqual(len({r['author'].casefold() for r in held}), 7)
        for rows, folders, domains, counts in (
                (train, 'ringtrain27[bn]', {'cdn.freesound.org', 'huggingface.co'},
                 {'CC0-1.0':48, 'CC-BY-3.0':11, 'CC-BY-4.0':8}),
                (held, 'holdout27', {'www.freesoundslibrary.com', 'soundbible.com',
                                    'upload.wikimedia.org', 'bigsoundbank.com'},
                 {'CC0-1.0':10, 'CC-BY-3.0':1, 'CC-BY-4.0':12, 'CC-BY-SA-3.0':1})):
            self.assertEqual(Counter(r['license'] for r in rows), counts)
            for row in rows:
                self.assertTrue(all(row[k] for k in ('author', 'title', 'subgroup', 'source')))
                self.assertRegex(row['sha256'], r'^[0-9a-f]{64}$')
                self.assertRegex(row['file'], '^' + folders + r'/[\w-]+\.(ogg|mp3|wav)$')
                self.assertEqual(urlsplit(row['url']).scheme, 'https')
                self.assertIn(urlsplit(row['url']).hostname, domains)
        authors = {r['author'].casefold() for r in held}
        self.assertFalse(authors & {r.get('author','').casefold() for r in previous+train
                                    if r.get('split') == 'train'})

    def test_grouped_experiment(self):
        folds = self.read('room-folds')
        summary = self.read('room-validation')
        self.assertEqual(len(folds), 486)
        self.assertEqual(set(folds.values()), {0, 1, 2, 3})
        known = {}
        for name in ('transfer-credits', 'ring-training', 'specialist-training',
                     'spectrum-training', 'room-training'):
            for r in self.read(name):
                fold = folds[r['id']]
                self.assertEqual(known.setdefault(r['author'].casefold(), fold), fold)
        for suffix in ('2','21','22','24','25','26','27'):
            self.assertFalse(set(folds) & {r['id'] for r in self.read('holdout'+suffix)})
        for i, group in enumerate(summary['folds']):
            self.assertEqual(group['doorbell'], 30)
            self.assertEqual(group['alarm'], 6)
            self.assertEqual(sum(group.values()), list(folds.values()).count(i))
        for target, selected in (('alarm','augmented'), ('doorbell','balanced')):
            sums = Counter()
            for name in ('original','balanced','augmented'):
                for noise in ('clean', '0dB', 'filtered'):
                    stat = summary['metrics']['/'.join((name,target,noise))]
                    self.assertEqual(stat['positives']+stat['negatives'], 402 if noise=='filtered' else 486)
                    self.assertTrue(0 <= stat['roc_auc'] <= 1)
                    self.assertTrue(0 <= stat['average_precision'] <= 1)
                    sums[name] += stat['average_precision']
            self.assertEqual(sums.most_common(1)[0][0], selected)

    def test_same_baseline_across_all_replays(self):
        for suffix, n in (('',4567),('-24',51),('-25',39),('-26',87),('-27',72)):
            report = self.read('ring-room'+suffix)
            self.assertEqual(sum(p['room']['clips'] for p in report.values()), n)
            if suffix != '-27':
                previous = self.read('ring-spectrum'+suffix)
                self.assertEqual(set(report), set(previous))
                for group, pair in report.items():
                    self.assertEqual(pair['spectral'], previous[group]['spectral'], group)
            else:
                self.assertEqual(set(report), {'fresh27/'+c+'/'+k for c in ('clean','10dB','0dB')
                                               for k in ('doorbell','alarm','control')})
            for group, pair in report.items():
                old, new = pair['spectral'], pair['room']
                label = group.split('/')[-1]
                self.assertEqual(new['clips'], old['clips'])
                for r in (old, new):
                    self.assertEqual(r['clips'], r['missed']+sum(r['first_'+k]
                        for k in ('doorbell', 'alarm', 'uncertain', 'knock')))
                if label == 'control':
                    self.assertLessEqual(new['requests'], old['requests'])
                else:
                    self.assertGreaterEqual(new['first_correct'], old['first_correct'])
                for event in ('alarm','doorbell'):
                    if event != label:
                        self.assertLessEqual(new[event+'_with_revision'], old[event+'_with_revision'])
