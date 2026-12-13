"""Offline checks. No recordings, model download or Java runtime required."""
from pathlib import Path
import unittest

import numpy as np

from contrast_replay import summarize, summarize_recovery
from train_contrast import fit, training_data


class ContrastTest(unittest.TestCase):
    def test_recovery_counts_conditions_separately_from_sources(self):
        rows = [('source', 'same', 'doorbell', noise, 40000, ([], [['doorbell', False, 2000]]))
                for noise in ('0dB', '10dB')]
        rows.append(('source', 'other', 'doorbell', 'clean', 40000,
                     ([['doorbell', False, 2250]], [['doorbell', False, 2000]])))
        report = summarize_recovery(rows)
        self.assertTrue(report['passed'])
        self.assertEqual(1, report['recovered_sources'])
        self.assertEqual({'clips': 1, 'silent_before': 1, 'silent_after': 0},
                         report['doorbell_conditions']['0dB'])
        self.assertEqual({'0dB': 1, '10dB': 1}, report['recovered_conditions'])
        self.assertEqual({'clean': 1}, report['earlier_conditions'])
        self.assertFalse(summarize(rows)['passed'])  # original contrast gate stays strict

    def test_recovery_rejects_lost_repeat_new_repeat_update_and_wrong_label(self):
        bell, update = ['doorbell', False, 2000], ['doorbell', True, 2250]
        later = ['doorbell', False, 20000]
        for before, after in (([bell, later], [bell]), ([], [bell, later]), ([], [update]),
                              ([bell], [later]), ([], [['uncertain_ring', False, 2000]]),
                              ([bell, update], [bell])):
            row = ('source', 'clip', 'doorbell', '0dB', 400000, (before, after))
            self.assertFalse(summarize_recovery([row])['passed'])
        for label in ('alarm', 'knock', 'control'):
            row = ('paired', 'clip', label, '3', 80000, ([], [bell]))
            self.assertFalse(summarize_recovery([row])['passed'])

    def test_reject_non_training_before_reading_cache(self):
        with self.assertRaisesRegex(ValueError, 'split'):
            training_data(Path('missing'), [{'id': 'test', 'split': 'test'}])

    def test_fit_class_order_and_balance(self):
        # Two indistinguishable bell examples together have one clock's weight.
        vectors = np.array([[1., 0.], [1., 0.], [0., 1.]])
        w = fit(vectors, np.array([1, 1, 0]))
        self.assertGreater(w[0] + w[-1], 0)
        self.assertLess(w[1] + w[-1], 0)
        np.testing.assert_array_equal(w, fit(vectors[1:], np.array([1, 0])))
        with self.assertRaises(ValueError):
            fit(vectors, np.array([1, 1, 1]))

    def test_silent_update_is_not_a_new_notification(self):
        row = ('source', 'clip', 'doorbell', 'clean', 32000,
               ([('alarm', False, 1000)],
                [('uncertain_ring', False, 1000), ('doorbell', True, 1500)]))
        # An uncertain notification is not a doorbell hit. The historical
        # entry being relabelled later does not create a new notification.
        result = summarize([row])
        self.assertTrue(result['passed'])
        after = result['by_label']['doorbell']['after']
        self.assertEqual(1, after['doorbell'])
        self.assertEqual(0, after['doorbell_request'])
        self.assertEqual(0, after['first_correct'])
        self.assertEqual(1, after['requests'])

    def test_never_offset_lost_clocks_with_fewer_mistakes(self):
        updates = ([('alarm', False, 1000)], [('uncertain_ring', False, 1000)])
        rows = [('source', kind, kind, 'clean', 32000, updates) for kind in ['alarm', 'doorbell']]
        report = summarize(rows)
        self.assertFalse(report['passed'])
        self.assertEqual(1, report['regressions']['changed_knock_or_alarm'])
        self.assertEqual(1, report['changes']['lost_first_correct'])

    def test_late_and_additional_notifications_are_regressions(self):
        row = ('source', 'clip', 'doorbell', 'clean', 32000,
               ([('doorbell', False, 1000)],
                [('doorbell', False, 1250), ('uncertain_ring', False, 1500)]))
        result = summarize([row])
        self.assertFalse(result['passed'])
        self.assertEqual(1, result['regressions']['lost_or_shifted_first_notice'])
        self.assertEqual(1, result['regressions']['extra_requests'])
