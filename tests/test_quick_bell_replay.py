"""Review the public aggregate independently of Android and audio tooling."""
import json
from pathlib import Path
import unittest

from evaluation import quick_bell_replay as quick


class QuickBellReplayTests(unittest.TestCase):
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
