"""No audio files or model runtime required for these repository checks."""
from collections import Counter
import json
from pathlib import Path
import unittest
from urllib.parse import urlsplit


class RingSourcesTest(unittest.TestCase):
    root = Path(__file__).resolve().parents[1] / 'evaluation'

    def read(self, name):
        return json.loads((self.root / (name + '.json')).read_text(encoding='utf-8'))

    def test_holdout_disjoint_and_balanced_by_source(self):
        test = self.read('holdout21')
        training = self.read('ring-training')
        other = training + [r for name in ('recognition-corpus', 'recognition-015-corpus',
                            'recognition-015-extra', 'recognition-015-frozen', 'knock-training-cc0',
                            'transfer-credits', 'holdout2') for r in self.read(name)]
        self.assertEqual(Counter(doorbell=16, alarm=14, control=14), Counter(x['label'] for x in test))
        second = self.read('holdout22')
        self.assertEqual(Counter(doorbell=16, alarm=11),Counter(x['label'] for x in second))
        self.assertEqual(Counter({'CC0-1.0':19,'CC-BY-4.0':5,'CC-BY-3.0':3}),
                         Counter(x['license'] for x in second))
        for key in ('id', 'author', 'sha256'):
            def normalized(row):
                return row.get(key, '').removeprefix('fs-').casefold()
            values = {normalized(r) for r in test+second}
            self.assertEqual(len(values),len(test+second))
            self.assertFalse(values & {normalized(r) for r in other})
        self.assertTrue(all(r['license']=='CC0-1.0' for r in test))
        self.assertEqual(Counter(alarm=19, doorbell=22, control=99), Counter(x['label'] for x in training))
        self.assertEqual(len(training),len({x['sha256'] for x in training}))
        for x in training:
            self.assertIn(x['license'], ('CC0-1.0','CC-BY-3.0','CC-BY-4.0'))
            self.assertEqual(x['split'], 'train')
            self.assertTrue(x['author'] and x['title'] and x['source'])
        for x in test + second + training:
            self.assertRegex(x['sha256'],r'^[a-f0-9]{64}$')
            self.assertIn(urlsplit(x['url']).hostname, ('cdn.freesound.org','huggingface.co'))
            self.assertEqual(urlsplit(x['url']).scheme, 'https')
            self.assertRegex(x['file'],r'^(holdout21|holdout22|ringtrain21)/[A-Za-z0-9_-]+\.(wav|ogg|mp3)$')

    def test_replay_accounting_and_alarm_guard(self):
        report = self.read('ring-results')
        first = self.read('ring-first-pass')
        self.assertEqual(sum(r['beta2']['clips'] for r in report.values()), 4567)
        for group, pair in report.items():
            source, _, label = group.split('/')
            old, new = pair['beta1'], pair['beta2']
            self.assertEqual(old['clips'], new['clips'])
            if source == 'blind':
                for key, value in first[group]['beta1'].items():
                    self.assertEqual(old[key], value)
            if source == 'holdout':
                self.assertEqual(old['clips'], 16 if label == 'doorbell' else 11)
            for values in pair.values():
                initial = sum(values['first_'+k] for k in ('alarm','knock','doorbell','uncertain'))
                self.assertEqual(initial + values['missed'], values['clips'])
                if label != 'control':
                    self.assertEqual(values['first_'+label], values['first_correct'])
                for k in ('alarm','doorbell'):
                    self.assertLessEqual(values['first_'+k], values[k])
                    self.assertLessEqual(values[k], values[k+'_with_revision'])
            if label in ('alarm','knock'):
                self.assertGreaterEqual(new['first_correct'], old['first_correct'], group)
                self.assertGreaterEqual(new['hits'], old['hits'], group)
            if label == 'control':
                self.assertLessEqual(new['doorbell'], old['doorbell'], group)
                self.assertGreaterEqual(new['missed'], old['missed'], group)
            if label == 'doorbell':
                self.assertLessEqual(new['first_alarm'], old['first_alarm'], group)
                self.assertGreaterEqual(new['first_correct'], old['first_correct'], group)

    def test_esc_exclusion_list(self):
        excluded = self.read('esc-ring-exclusions')
        self.assertEqual(len(excluded),519)
        self.assertEqual(len(set(excluded)),len(excluded))
        self.assertTrue(all(x.endswith('.wav') and '/' not in x for x in excluded))
