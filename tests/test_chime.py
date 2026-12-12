"""Check the frozen chime experiment using only metadata and synthetic Ogg pages."""
from collections import Counter
import json
from math import isfinite
from pathlib import Path
import unittest
from urllib.parse import parse_qs, urlsplit

from evaluation.vorbis_audio import vorbis_audio


class ChimeTest(unittest.TestCase):
    training = ('knock-training-cc0', 'transfer-credits', 'ring-training',
                'specialist-training', 'spectrum-training', 'room-training')

    def read(self, name):
        path = Path(__file__).resolve().parents[1] / 'evaluation' / (name + '.json')
        return json.loads(path.read_text(encoding='utf8'))

    def test_audit_and_author_folds(self):
        folds, groups = self.read('room-folds'), self.read('chime-groups')
        self.assertEqual(len(folds), 486)
        self.assertEqual(set(groups), set(folds))
        self.assertEqual(set(folds.values()), set(range(4)))
        self.assertEqual(len(set(groups.values())), 341)
        # The old CC0 manifest lacks names. The author-group index covers it too.
        by_group, by_name, original = {}, {}, {}
        bells = set(self.read('doorbell-training-ids'))
        for name in self.training:
            for row in self.read(name):
                k = row['id']
                if k not in folds:
                    self.assertEqual(name, 'knock-training-cc0')
                    continue
                self.assertNotIn(k, original)
                self.assertEqual(row['split'], 'train')
                original[k] = 'doorbell' if k in bells else row['label']
                group = groups[k]
                self.assertEqual(by_group.setdefault(group, folds[k]), folds[k], k)
                if 'author' in row:
                    self.assertEqual(by_name.setdefault(row['author'].casefold(), group), group, k)
        self.assertEqual(set(original), set(folds))
        changes = self.read('chime-audit')
        self.assertEqual(len(changes), len({r['id'] for r in changes}))
        self.assertEqual(Counter(r['action'] for r in changes), Counter(exclude=18, control=9))
        revised = original.copy()
        for r in changes:
            k = r['id']
            self.assertIn(k, original)
            self.assertTrue(r['reason'].strip())
            if r['action'] == 'exclude':
                del revised[k]
            else:
                self.assertIn(original[k], ('doorbell', 'alarm'))
                revised[k] = r['action']
        self.assertEqual(len(revised), 468)
        self.assertEqual(len({groups[k] for k in revised}), 338)
        self.assertEqual(Counter(revised.values()), Counter(doorbell=97, alarm=23, knock=84, control=264))
        self.assertTrue({'110165', '275070', 'fs-390197'} <= revised.keys())

    def test_holdout_source_isolation(self):
        held = self.read('holdout28')
        self.assertEqual(Counter(r['label'] for r in held), Counter(doorbell=10, alarm=3, control=8))
        self.assertEqual(Counter(r['license'] for r in held),
                         {'CC0-1.0': 1, 'CC-BY-3.0': 1, 'CC-BY-4.0': 17, 'CC-BY-SA-3.0': 2})
        previous = ('holdout2', 'holdout21', 'holdout22', 'holdout24', 'holdout25',
                    'holdout26', 'holdout27', 'recognition-corpus', 'recognition-015-corpus',
                    'recognition-015-extra', 'recognition-015-frozen')
        known = [r for name in self.training + previous for r in self.read(name)]
        for field in ('id', 'sha256', 'file', 'url', 'source'):
            def value(r):
                s = r.get(field, '').rstrip('/').casefold()
                return s.removeprefix('fs-') if field == 'id' else s
            keys = {value(r) for r in held}
            self.assertEqual(len(keys), 21, field)
            self.assertFalse(keys & {value(r) for r in known}, field)
        authors = {r['author'].casefold() for r in held}
        self.assertEqual(len(authors), 6)
        self.assertFalse(authors & {r.get('author', '').casefold() for r in known
                                    if r.get('split') == 'train'})
        origins = {'upload.wikimedia.org': 'commons.wikimedia.org',
                   'huggingface.co': 'freesound.org',
                   'gongu.copyright.or.kr': 'gongu.copyright.or.kr'}
        for r in held:
            self.assertTrue(all(r[k].strip() for k in ('author', 'title', 'subgroup')))
            self.assertRegex(r['sha256'], r'^[0-9a-f]{64}$')
            self.assertRegex(r['file'], r'^holdout28[ab]/[\w-]+\.(ogg|ogv|wav|mp3)$')
            url, source = urlsplit(r['url']), urlsplit(r['source'])
            self.assertEqual((url.scheme, source.scheme), ('https', 'https'))
            self.assertEqual(origins[url.hostname], source.hostname)
            if url.hostname == 'gongu.copyright.or.kr':
                for link in (url, source):
                    self.assertEqual(parse_qs(link.query)['wrtSn'], [r['id'].removeprefix('kr-')])
            else:
                self.assertEqual(Path(url.path).name, Path(r['file']).name)

    def test_validation_accounting(self):
        report = self.read('chime-validation')
        scores = report['selection_ap']
        self.assertEqual(set(scores), {'6', '12', '18', '24'})
        self.assertTrue(all(0 <= s <= 1 for s in scores.values()))
        self.assertEqual(report['epoch'], int(max(scores, key=scores.get)))
        pairs = {model + '/' + label for model in ('cnn', 'room', 'yamnet')
                 for label in ('doorbell', 'alarm')}
        self.assertEqual(set(report['thresholds']), pairs)
        self.assertTrue(all(isfinite(v) for v in report['thresholds'].values()))
        metrics = report['metrics']
        self.assertEqual(set(metrics), {p + '/' + c for p in pairs for c in ('clean', '0dB', 'filtered')})
        for key, stat in metrics.items():
            _, target, condition = key.split('/')
            self.assertEqual(stat['positives'], 97 if target == 'doorbell' else 23)
            # Filtered views omit the 84 knock recordings.
            self.assertEqual(stat['positives'] + stat['negatives'], 384 if condition == 'filtered' else 468)
            for metric in ('average_precision', 'roc_auc'):
                self.assertTrue(0 <= stat[metric] <= 1, key)
        ap = [v['average_precision'] for k, v in metrics.items() if k.startswith('cnn/')]
        self.assertAlmostEqual(scores[str(report['epoch'])], sum(ap) / len(ap))

    def test_vorbis_page_selection(self):
        def page(serial, seq, flags, payload):
            return (b'OggS\x00' + bytes([flags]) + bytes(8) + serial.to_bytes(4, 'little')
                    + seq.to_bytes(4, 'little') + bytes(4) + bytes([1, len(payload)]) + payload)
        video = page(1, 0, 2, b'\x80theora')
        start = page(2, 0, 2, b'\x01vorbis')
        end = page(2, 1, 4, b'frame')
        mixed = video + start + page(1, 1, 4, b'video') + end
        self.assertEqual(vorbis_audio(mixed).read(), start + end)
        for malformed in (b'', b'OggS', b'junk' + mixed, video, start, start[:27],
                          mixed[:-1], mixed + end, start + page(2, 2, 4, b'skip'),
                          start + page(3, 0, 2, b'\x01vorbis') + end):
            with self.subTest(data=malformed), self.assertRaises(ValueError):
                vorbis_audio(malformed)

    def test_recording_table_reconstructs_totals(self):
        data = self.read('chime-trial')
        cases = data['first_by_clip']
        truth = {row['id']:row['label'] for row in self.read('holdout28')}
        self.assertEqual(set(cases),set(truth))
        for policy in ('beta7','cnn','combined'):
            for label in set(truth.values()):
                total = Counter()
                for condition in ('clean','10dB','0dB'):
                    first = Counter('first_'+cases[k][condition][policy]
                                    for k,v in truth.items() if v==label)
                    stats = data['conditions'][condition][policy][label]
                    self.assertEqual(dict(first),{k:v for k,v in stats.items() if k.startswith('first_')})
                    total.update(stats)
                self.assertEqual(dict(total),data['fresh28'][policy][label])
            self.assertEqual(sum(v['total'] for v in data['history'][policy].values()),4816)
        self.assertFalse(data['history']['regression_free'])
        self.assertEqual(data['history']['combined_changes']['extra_control_alert'],6)
        self.assertEqual(data['history']['combined_changes']['recovered_doorbell'],2)
        self.assertEqual(data['fresh28']['combined_changes'],{})
