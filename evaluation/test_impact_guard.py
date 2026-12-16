"""Synthetic regression gates and release-artifact checks. No audio access."""
import hashlib
import json
from pathlib import Path
import unittest

import numpy as np

import impact_guard_replay as replay
import train_impact_guard as training


class ImpactGuardTest(unittest.TestCase):
    def test_veto_cannot_create_or_delay_a_real_knock(self):
        knock = ['knock', False, 1500]
        rows = [('a', 'x', 'knock', 'clean', 48000, [[knock], [], 1])]
        result = replay.summarize(rows)
        self.assertFalse(result['passed'])
        rows = [('a', 'x', 'control', 'clean', 48000, [[], [knock], 1])]
        self.assertFalse(replay.summarize(rows)['passed'])

    def test_time_review_keeps_all_true_targets(self):
        hit = ['doorbell', False, 1500]
        wrong = ['knock', False, 5400]
        refs = {('a', 'x'): ('doorbell', [[200, 700]])}
        rows = [('a', 'x', 'doorbell', 'clean', 112000, [[hit, wrong], [hit], 1])]
        self.assertTrue(replay.summarize(rows, refs)['passed'])
        self.assertFalse(replay.summarize(rows)['passed'])
        rows = [('a', 'x', 'doorbell', 'clean', 112000, [[hit], [], 1])]
        self.assertFalse(replay.summarize(rows, refs)['passed'])

    def test_holdout_and_cross_fold_sources_rejected(self):
        values = np.zeros((1, 1024), dtype=np.uint8)
        item = dict(role='holdout', split='train', fold=0, author_group='b', label='control')
        with self.assertRaisesRegex(ValueError, 'Disallowed'):
            training.fit([(item, values)])
        item['role'] = 'development'
        with self.assertRaisesRegex(ValueError, 'Disallowed'):
            training.fit([(item, values), (dict(item, fold=1), values)])

    def test_frozen_weights_and_traces(self):
        table = json.loads(Path(__file__).with_name('impact-guard-results.json').read_bytes())
        weights = (training.CORE / 'ImpactGuardWeights.java').read_text(encoding='utf8')
        self.assertEqual(hashlib.sha256(weights.encode()).hexdigest(), table['weights_sha256_lf'])
        self.assertTrue(table['passed'])
        self.assertEqual(replay.report(table['results']), table)
        for result in table['results'].values():
            self.assertFalse(result['regressions'])
            for change in result['changed_traces']:
                self.assertNotIn(change['label'], ('knock', 'alarm'))
        for cohort, expected in [('history', (134, 129)), ('home33', (24, 23))]:
            data = table['results'][cohort]['by_label']['control']
            self.assertEqual(tuple(data[k]['notified'] for k in ('before', 'after')), expected)


if __name__ == '__main__':
    unittest.main()
