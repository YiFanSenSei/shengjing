"""Offline source isolation and Beta 6 replay accounting, no model downloads."""
from collections import Counter
import json
from pathlib import Path
import unittest
from urllib.parse import urlsplit


class SpectrumTest(unittest.TestCase):
    def read(self, name):
        path = Path(__file__).resolve().parents[1] / 'evaluation' / (name + '.json')
        return json.loads(path.read_text(encoding='utf-8'))

    def test_sources_and_split(self):
        extra, held = self.read('spectrum-training'), self.read('holdout26')
        self.assertEqual(Counter(x['label'] for x in extra), Counter(doorbell=5, control=20))
        self.assertEqual(Counter(x['label'] for x in held), Counter(doorbell=13, alarm=6, control=10))
        self.assertEqual({r['split'] for r in extra}, {'train'})
        self.assertEqual(len({r['author'].casefold() for r in held}), 2)
        previous = [r for name in ('ring-training', 'specialist-training', 'transfer-credits',
                    'knock-training-cc0', 'holdout2', 'holdout21', 'holdout22', 'holdout24',
                    'holdout25', 'recognition-corpus', 'recognition-015-corpus',
                    'recognition-015-extra', 'recognition-015-frozen') for r in self.read(name)]
        for field in ('sha256', 'id'):
            def value(r):
                return r.get(field, '').removeprefix('fs-').casefold()
            current = {value(r) for r in extra + held}
            self.assertEqual(len(current), len(extra) + len(held))
            self.assertFalse(current & {value(r) for r in previous})
        trained = extra + [r for r in previous if r.get('split') == 'train']
        self.assertFalse({r['author'].casefold() for r in held} &
                         {r.get('author', '').casefold() for r in trained})
        for rows, folder, domains in (
                (extra, 'ringtrain26', {'cdn.freesound.org', 'huggingface.co'}),
                (held, 'holdout26', {'bigsoundbank.com', 'soundbible.com'})):
            self.assertEqual(Counter(r['license'] for r in rows),
                             Counter({'CC0-1.0': len(rows)-3, 'CC-BY-3.0': 3}))
            for r in rows:
                self.assertRegex(r['sha256'], r'^[a-f0-9]{64}$')
                self.assertRegex(r['file'], '^' + folder + r'/[A-Za-z0-9_-]+\.(wav|ogg|mp3)$')
                self.assertTrue(r['title'] and r['author'] and r['source'].startswith('https://'))
                self.assertEqual(urlsplit(r['url']).scheme, 'https')
                self.assertIn(urlsplit(r['url']).hostname, domains)

    def test_preserve_previous_baseline_and_count_every_first_alert(self):
        for suffix, size in (('', 4567), ('-24', 51), ('-25', 39), ('-26', 87)):
            data = self.read('ring-spectrum' + suffix)
            self.assertEqual(sum(v['spectral']['clips'] for v in data.values()), size)
            if suffix != '-26':
                previous = self.read('ring-specialist' + suffix)
                self.assertEqual(set(previous), set(data))
                for group in data:
                    self.assertEqual(previous[group]['specialist'], data[group]['specialist'], group)
            else:
                self.assertEqual(set(data), {'fresh26/' + c + '/' + k
                    for c in ('clean', '10dB', '0dB') for k in ('doorbell', 'alarm', 'control')})
            for group, pair in data.items():
                old, new = pair['specialist'], pair['spectral']
                label = group.split('/')[-1]
                self.assertEqual(old['clips'], new['clips'], group)
                for r in (old, new):
                    first = sum(r['first_' + x] for x in ('doorbell', 'alarm', 'knock', 'uncertain'))
                    self.assertEqual(first + r['missed'], r['clips'], group)
                    if label != 'control':
                        self.assertEqual(r['first_' + label], r['first_correct'], group)
                if label == 'control':
                    self.assertLessEqual(new['requests'], old['requests'], group)
                else:
                    self.assertGreaterEqual(new['first_correct'], old['first_correct'], group)
                for kind in ('doorbell', 'alarm'):
                    if kind != label:
                        self.assertLessEqual(new[kind], old[kind], group)
                        self.assertLessEqual(new[kind+'_with_revision'], old[kind+'_with_revision'], group)
