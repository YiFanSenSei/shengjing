"""Review the public aggregate independently of Android and audio tooling."""
import json
from pathlib import Path
import unittest

from evaluation import quick_bell_replay as quick


class QuickBellReplayTests(unittest.TestCase):
    def test_paired_trials_account_for_every_changed_group(self):
        data = quick.melody.read(quick.HERE / 'quick-bell-rc14.json')
        previous = quick.melody.read(quick.HERE / 'quick-bell-results.json')
        self.assertEqual(set(data), {'standard', 'retry', 'shift'})
        self.assertEqual(previous['input_sha256'], data['standard']['input_sha256'])
        self.assertEqual(previous['positives']['all'], data['standard']['rc13']['positives'])
        self.assertEqual(previous['enrollment'], data['standard']['rc13']['enrollment'])
        self.assertEqual(previous['input_sha256'], data['retry']['input_sha256'])
        shifted = data['shift']['input_sha256']
        for name, key in previous['input_sha256'].items():
            self.assertEqual(key != shifted[name], name == 'events')
        for scenario in data.values():
            old, new = scenario['rc13'], scenario['rc14']
            changes = scenario['changed_groups']
            self.assertTrue(set(changes).issubset(previous['groups']))

            def delta(metric):
                return sum(pair[metric][1] - pair[metric][0] for pair in changes.values())

            for method in (old, new):
                count = method['enrollment']['quick']
                self.assertEqual(method['enrollment']['groups'], 24)
                self.assertEqual(method['positives']['trials'], 106)
                self.assertEqual(sum(scenario['negative_conditions'].values()), 886)
                self.assertEqual(method['negatives'], dict(pairs=886*count, changed=0, matches=0))
                self.assertEqual(method['positives']['lost'], 0)
            self.assertEqual(old['enrollment']['quick'] + delta('enrolled'), new['enrollment']['quick'])
            self.assertGreater(delta('enrolled'), 0)
            for metric in ('generic', 'legacy', 'trials'):
                self.assertEqual(old['positives'][metric], new['positives'][metric])
            for metric in ('quick', 'combined', 'matched'):
                self.assertEqual(old['positives'][metric] + delta(metric), new['positives'][metric])
                self.assertGreaterEqual(delta(metric), 0)

    def test_first_excludes_silent_updates(self):
        self.assertIsNone(quick.first([['doorbell', True, 1000]]))
        self.assertEqual(quick.first([['doorbell', True, 1000], ['alarm', False, 1250]]), 'alarm')

    def test_invalid_or_inert_profile_cannot_rewrite_the_baseline(self):
        profiles = {'test': {'group': 'test'}}
        queries = [('lessons', ('test', 'clip', 'doorbell', 'clean', 96000))]
        action = [['doorbell', False, 1000]]
        with self.assertRaisesRegex(ValueError, 'without a reference'):
            quick.summarize(profiles, queries, [[False, True, False, False]])
        with self.assertRaisesRegex(ValueError, 'changed behavior'):
            quick.summarize(profiles, queries, [[True, True, False, False],
                                                [96000, [], [False, [], action, []]]])
        with self.assertRaisesRegex(ValueError, 'changed behavior'):
            quick.summarize(profiles, queries, [[True, False, False, False],
                                                [96000, [], [True, [], [], []]]])

    def test_report_includes_failures_and_all_negative_pairs(self):
        report = json.loads((Path(quick.HERE) / 'quick-bell-results.json').read_text(encoding='utf8'))
        batches, profiles, _ = quick.melody.plan(quick.melody.BATCHES + (quick.melody.EXTRA,))
        self.assertEqual(set(report['groups']), set(profiles))
        enroll = report['enrollment']
        self.assertEqual(enroll['groups'], len(profiles))
        self.assertEqual(enroll['quick'], sum(g['quick'] for g in report['groups'].values()))
        self.assertLess(enroll['quick'], enroll['groups'])
        for key, group in report['groups'].items():
            total = group['totals']
            n = sum(source == key for _, test in batches.values() for source, *_ in test)
            self.assertEqual(total['trials'], n)
            self.assertEqual(total['quick'], total['generic'] + total['gained'] - total['lost'])
            if not group['quick']:
                self.assertEqual(total['matched'], 0)
                self.assertEqual(total['legacy'], total['combined'])
        for metric, value in report['positives']['all'].items():
            self.assertEqual(value, sum(g['totals'][metric] for g in report['groups'].values()))
        nonbell = sum(report['negative_conditions'].values())
        negatives = report['negatives']['all']
        self.assertEqual(nonbell * enroll['quick'], negatives['pairs'])
        self.assertEqual(len(report['negative_changes']), negatives['changed'])
        self.assertEqual(report['detector'], 'rc12')
        self.assertEqual(negatives['matches'], 0)
        self.assertEqual(negatives['changed'], 0)
