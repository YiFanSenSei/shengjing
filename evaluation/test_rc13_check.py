"""Synthetic paired-action tests. No device, downloaded model, or recordings required."""
from pathlib import Path
import json
import unittest

import rc13_check as check
import timed_replay


def clip(old, new, *, group='door', key='a', label='doorbell', view='clean', n=112000):
    return group, key, label, view, n, {'normal': [old, new], 'visit': [old, old]}


class PairedCheck(unittest.TestCase):
    def test_uncertain_late_and_updates_never_replace_the_first_request(self):
        targets = timed_replay.targets('doorbell', [[500, 1000]], 112000)
        for kind in ('uncertain_ring', 'alarm', 'knock'):
            trace = [[kind, False, 1500], ['doorbell', True, 1750], ['doorbell', False, 2000]]
            stats, delay = check.score('doorbell', 112000, trace, targets)
            self.assertEqual(stats['first_' + kind], 1)
            self.assertEqual(stats['requests'], 2)
            self.assertEqual(stats['matched_intervals'], 1)
            self.assertEqual(stats['first_in_time'], 0)
            self.assertIsNone(delay)
        for at in (1250, 4250):
            stats, delay = check.score('doorbell', 112000, [['doorbell', False, at]], targets)
            self.assertEqual(stats['first_correct'], 1)
            self.assertEqual(stats['first_in_time'], 0)
            self.assertIsNone(delay)
        stats, delay = check.score('doorbell', 112000, [['doorbell', False, 4000]], targets)
        self.assertEqual(stats['first_in_time'], 1)
        self.assertEqual(delay, 2500)

    def test_first_latency_uses_closest_matching_interval(self):
        targets = timed_replay.targets('doorbell', [[500, 1000], [2000, 2500]], 112000, 1125)
        trace = [['doorbell', False, 3250], ['doorbell', False, 3500]]
        stats, delay = check.score('doorbell', 112000, trace, targets)
        self.assertEqual(delay, 125)
        self.assertEqual(stats['matched_intervals'], 2)

    def test_first_gains_and_regressions_are_not_netted(self):
        hit = [['doorbell', False, 1500]]
        rows = [clip([], hit), clip(hit, [], key='b')]
        normal = check.measures(rows, 'synthetic')['normal']['clean/door/doorbell']
        self.assertEqual(normal['rc12']['first_correct'], normal['rc13']['first_correct'])
        self.assertEqual(normal['changes']['gained_first_correct'], 1)
        self.assertEqual(normal['changes']['lost_first_correct'], 1)
        self.assertFalse(normal['rc13']['timed_views'])
        self.assertNotIn('first_p50_ms', normal['rc13'])
        self.assertFalse(check.measures(rows, 'synthetic')['visit']['clean/door/doorbell']['changes'])

    def test_timing_tracks_gain_and_lost_interval_separately(self):
        hit = [['doorbell', False, 2000]]
        late = [['doorbell', False, 5000]]
        rows = [clip([], hit), clip(hit, late, key='b')]
        targets = timed_replay.targets('doorbell', [[500, 1000]], rows[0][4])
        normal = check.summarize([(*row, targets) for row in rows], 'normal')
        self.assertEqual(normal['new_timely_first_ms'], [500])
        self.assertEqual(normal['changes']['lost_intervals'], 1)
        self.assertEqual(normal['changes']['lost_first_in_time'], 1)
        self.assertEqual(normal['changes']['added_after_or_between'], 1)
        self.assertEqual(normal['rc13']['first_p95_ms'], 500)

    def test_controls_and_paired_prefix(self):
        bell = ['doorbell', False, 1250]
        alarm = ['alarm', False, 2000]
        rows = [clip([], [bell], label='control')]
        ordinary = check.measures(rows, 'synthetic')['normal']
        self.assertEqual(ordinary['clean/all/control']['changes']['gained_triggered'], 1)
        prefix = clip([alarm], [bell, alarm], group='paired', view='1', label='alarm')
        r = check.measures([prefix], 'synthetic')['normal']['1/paired/alarm']
        self.assertEqual(r['rc13']['first_correct'], 1)
        self.assertEqual(r['rc13']['requests'], 1)
        self.assertEqual(r['changes']['prefix_changes'], 1)

    def test_require_paired_modes_and_complete_views(self):
        r = clip([], [])
        with self.assertRaises(ValueError):
            check.measures([r, r], 'synthetic')
        with self.assertRaises(ValueError):
            check.measures([r], 'history')
        sources = [dict(id='a', subgroup='door', label='doorbell', activity_ms=[0, 100])]
        with self.assertRaises(ValueError):
            check.measures([r], 'novel', sources)
        rows = [clip([], [], view=v) for v in ('clean', '10', '0')]
        result = check.measures(rows, 'novel', sources)['normal']
        self.assertFalse(result['clean/door/doorbell']['rc13']['timed_views'])
        del rows[0][-1]['visit']
        with self.assertRaises(ValueError):
            list(check.views(rows, 'synthetic'))

    def test_reject_unsorted_or_out_of_range_action_times(self):
        for trace in ([['alarm', False, 7500]], [['alarm', False, -1]],
                      [['alarm', False, 2500], ['doorbell', True, 2250]]):
            with self.assertRaises(ValueError):
                check.score('alarm', 112000, trace)
