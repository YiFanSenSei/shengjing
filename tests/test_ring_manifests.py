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

    def test_esc_exclusion_list(self):
        excluded = self.read('esc-ring-exclusions')
        self.assertEqual(len(excluded),519)
        self.assertEqual(len(set(excluded)),len(excluded))
        self.assertTrue(all(x.endswith('.wav') and '/' not in x for x in excluded))
