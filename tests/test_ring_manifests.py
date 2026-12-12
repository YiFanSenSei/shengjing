"""No audio files or model runtime required for these repository checks."""
from collections import Counter
import json
from pathlib import Path
import unittest
from urllib.parse import urlsplit
from evaluation.ring_guard import compare_tracks, regression_free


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
        fresh = self.read('holdout24')
        self.assertEqual(Counter(doorbell=10,alarm=7), Counter(x['label'] for x in fresh))
        self.assertEqual(Counter({'CC0-1.0':14,'CC-BY-3.0':2,'CC-BY-4.0':1}),
                         Counter(x['license'] for x in fresh))
        for key in ('id', 'author', 'sha256'):
            def normalized(row):
                return row.get(key, '').removeprefix('fs-').casefold()
            values = {normalized(r) for r in test+second+fresh}
            self.assertEqual(len(values),len(test+second+fresh))
            self.assertFalse(values & {normalized(r) for r in other})
        self.assertTrue(all(r['license']=='CC0-1.0' for r in test))
        self.assertEqual(Counter(alarm=19, doorbell=22, control=99), Counter(x['label'] for x in training))
        self.assertEqual(len(training),len({x['sha256'] for x in training}))
        for x in training:
            self.assertIn(x['license'], ('CC0-1.0','CC-BY-3.0','CC-BY-4.0'))
            self.assertEqual(x['split'], 'train')
            self.assertTrue(x['author'] and x['title'] and x['source'])
        for x in test + second + fresh + training:
            self.assertRegex(x['sha256'],r'^[a-f0-9]{64}$')
            self.assertIn(urlsplit(x['url']).hostname, ('cdn.freesound.org','huggingface.co'))
            self.assertEqual(urlsplit(x['url']).scheme, 'https')
            self.assertRegex(x['file'],r'^(holdout21|holdout22|holdout24|ringtrain21)/[A-Za-z0-9_-]+\.(wav|ogg|mp3)$')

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

    def test_resonance_comparison_preserves_baseline_and_guards(self):
        previous = self.read('ring-results')
        results = self.read('ring-resonance')
        self.assertEqual(set(previous), set(results))
        recovered = 0
        new_cross_errors = 0
        for key, pair in results.items():
            old, new = pair['beta2'], pair['resonance']
            self.assertEqual(previous[key]['beta2'], old, key)
            self.assertEqual(old['clips'], new['clips'], key)
            self.assertEqual(new['clips'], new['missed'] + sum(
                new['first_'+k] for k in ('alarm', 'doorbell', 'uncertain', 'knock')), key)
            if key.endswith('/doorbell'):
                self.assertGreaterEqual(new['first_correct'], old['first_correct'], key)
                self.assertLessEqual(new['alarm'], old['alarm'], key)
                self.assertLessEqual(new['alarm_with_revision'], old['alarm_with_revision'], key)
                recovered += old['missed'] - new['missed']
            elif key.endswith('/alarm'):
                self.assertGreaterEqual(new['first_correct'], old['first_correct'], key)
                new_cross_errors += max(0, new['doorbell_with_revision'] - old['doorbell_with_revision'])
            else:
                self.assertEqual(new, old, key)
        # Frozen experimental result. Its extra cross-error blocks use as default.
        self.assertEqual((recovered, new_cross_errors), (11, 1))

    def test_wideband_keeps_the_reference_and_does_not_trade_categories(self):
        previous = self.read('ring-results')
        results = self.read('ring-wideband')
        self.assertEqual(set(previous), set(results))
        gain = 0
        for key, pair in results.items():
            a,b = pair['beta2'],pair['wideband']
            self.assertEqual(a, previous[key]['beta2'], key)
            self.assertEqual(a['clips'], b['clips'])
            if not key.endswith('/doorbell'):
                self.assertEqual(a,b,key)
                continue
            delta = b['first_correct']-a['first_correct']
            self.assertGreaterEqual(delta, 0)
            self.assertEqual(delta, a['missed']-b['missed'])
            self.assertEqual(a['first_alarm'], b['first_alarm'])
            self.assertLessEqual(b['alarm_with_revision'],a['alarm_with_revision'])
            gain += delta
        self.assertEqual(gain, 14)

    def test_fresh_tracks_explain_every_first_alert(self):
        manifest = self.read('holdout24')
        rows = self.read('ring-cues24')
        groups = self.read('ring-fresh24')
        self.assertEqual(len(rows), len(manifest)*3)
        self.assertEqual({(r['id'],r['label'],noise) for r in manifest
                          for noise in ('clean','10dB','0dB')},
                         {(r['id'],r['label'],r['condition']) for r in rows})
        for r in rows:
            for peak in ('doorbell_peak','alarm_clock_peak','strongest_peak'):
                self.assertTrue(0 <= r[peak] <= 1)
        for name,pair in groups.items():
            group,condition,label = name.split('/')
            self.assertEqual('fresh24',group)
            selected = [r for r in rows if r['condition']==condition and r['label']==label]
            for version,key in [('beta2','before'),('wideband','after')]:
                self.assertEqual(pair[version]['clips'],len(selected))
                self.assertEqual(pair[version]['first_correct'],sum(r[key]==label for r in selected))
                self.assertEqual(pair[version]['missed'],sum(r[key]=='missed' for r in selected))

    def test_track_guard_rejects_cancelling_errors(self):
        bell = [('doorbell', False, 1400)]
        alarm = [('alarm', False, 1500)]
        rows = [('test', 'a', 'alarm', 'clean', 0, (bell, alarm)),
                ('test', 'b', 'alarm', 'clean', 0, (alarm, bell))]
        change = compare_tracks(rows)
        self.assertEqual(change, {'lost_first_correct':1, 'extra_alarm_as_doorbell':1})
        self.assertFalse(regression_free(change))
        self.assertTrue(regression_free(compare_tracks(rows[:1])))
        self.assertEqual(compare_tracks([('paired', 'c', 'alarm', '2', 0,
                                          ([], bell + [('alarm', False, 3000)]))]), {'recovered_alarm':1})
        self.assertFalse(regression_free(compare_tracks([('test', 'd', 'control', 'clean', 0,
                                                         ([], [('doorbell', True, 1200)]))])))

    def test_esc_exclusion_list(self):
        excluded = self.read('esc-ring-exclusions')
        self.assertEqual(len(excluded),519)
        self.assertEqual(len(set(excluded)),len(excluded))
        self.assertTrue(all(x.endswith('.wav') and '/' not in x for x in excluded))
