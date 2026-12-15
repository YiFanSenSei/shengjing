"""No model, external audio, JVM or network required."""
import unittest

from timed_replay import compare, references, score_trace, targets


class TimedReplayTest(unittest.TestCase):
    def test_early_bell_does_not_count_and_may_precede_a_genuine_later_event(self):
        # Exactly one second of zero padding on each side, just like the phone replay.
        truth = targets('doorbell', [[10881, 14431]], 320000)
        premature = ('doorbell', False, 4500)
        r, hits, errors = score_trace(truth, 320000, [premature])
        self.assertEqual(1, r['first_correct_label'])
        self.assertEqual(0, r['first_correct_in_time'])
        self.assertFalse(hits)
        self.assertEqual(1, errors['early', 'doorbell'])
        r, hits, _ = score_trace(truth, 320000, [premature, ('doorbell', False, 12000)])
        self.assertEqual({0}, hits)
        self.assertEqual(0, r['first_correct_in_time'])
        self.assertEqual(1, r['files_with_match'])

    def test_inclusive_boundary_duplicate_and_unrelated_calls(self):
        truth = targets('alarm', [[1000, 2000], [3500, 4000]], 160000)
        track = [('alarm', False, 2000), ('alarm', False, 2400),
                 ('knock', False, 4500), ('alarm', False, 7000), ('alarm', False, 7001)]
        counts, hits, _ = score_trace(truth, 160000, track)
        self.assertEqual({0, 1}, hits)
        self.assertEqual(1, counts['duplicates'])
        self.assertEqual(1, counts['competing_label'])
        self.assertEqual(1, counts['after_or_between'])
        self.assertEqual(1, counts['first_correct_in_time'])

    def test_relabelled_notification_cannot_count_as_a_request(self):
        truth = targets('alarm', [[1000, 2000]], 160000)
        counts, matches, _ = score_trace(truth, 160000,
                                         [('uncertain_ring', False, 2000), ('alarm', True, 3000)])
        self.assertEqual(1, counts['requests'])
        self.assertFalse(matches)

    def test_reject_offsets_unmatched_sources_and_new_early_calls(self):
        refs = {('a', '1'): ('knock', [[5000, 6000]])}
        early, correct = ['knock', False, 3500], ['knock', False, 7000]
        row = ('a', '1', 'knock', 'clean', 160000, ([correct], [early]))
        result = compare([row], refs)
        self.assertFalse(result['passed'])
        self.assertEqual({'lost_interval': 1, 'lost_first': 1, 'added_early': 1},
                         result['regressions'])
        for rows in ([], [row, row], [('b', *row[1:])]):
            with self.assertRaises(ValueError):
                compare(rows, refs)
        for spans in ([[0, 1010]], [[500, 499]], [[0, 200], [100, 200]], []):
            with self.assertRaises(ValueError):
                targets('alarm', spans, 48000)

    def test_reference_counts(self):
        refs = references()
        self.assertEqual(132, len(refs))
        self.assertEqual(68, sum(len(s) for kind, s in refs.values() if kind == 'doorbell'))
        self.assertEqual(206, sum(len(s) for kind, s in refs.values() if kind == 'knock'))

    def test_noise_timing_jitter_changes_only_the_leading_pad(self):
        refs = {('0dB', '1'): ('doorbell', [[1000, 2000]])}
        at_2s, later = ['doorbell', False, 2000], ['doorbell', False, 2250]
        row = ('0dB', '1', 'doorbell', '0dB', 64001, ([later], [at_2s]))
        before = compare([row], refs)
        self.assertTrue(before['passed'])
        # Even one extra sample can put the new request before the event.
        after = compare([row], refs, lead_samples={('0dB', '1'): 16001})
        self.assertFalse(after['passed'])
        self.assertEqual(1, after['regressions']['added_early'])
        with self.assertRaises(ValueError):
            compare([row], refs, lead_samples={})
