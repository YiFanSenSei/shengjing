"""Offline checks for chronological splits, evaluation units and reminder counting."""
import json
from pathlib import Path
import unittest

from evaluation.household_replay import CASES, EXAMPLES, compare, cut, intervals, regression


class HouseholdReplayTests(unittest.TestCase):
    def test_published_results_include_failed_profiles_and_all_control_conditions(self):
        report = Path(__file__).resolve().parents[1]/'evaluation/household-results.json'
        results = json.loads(report.read_text(encoding='utf8'))
        self.assertEqual(set(results),set(CASES))
        for key, record in results.items():
            self.assertEqual(record['group'],CASES[key][0])
            self.assertEqual(set(record['first_correct']),{'clean','10dB','0dB'})
            for counts in record['first_correct'].values():
                self.assertEqual(counts['events'],len(CASES[key][2]) - EXAMPLES)
                self.assertLessEqual(counts['personal'],counts['events'])
                if not record['saved']:
                    self.assertEqual(counts['generic'],counts['personal'])
            self.assertEqual({k:r['trials'] for k,r in record['extra_doorbell'].items()},
                             dict(controls21=42,alarms21=42,alarms22=33,alarms24=21))

    def test_chronological_no_event_reuse(self):
        totals = {}
        for group, duration, starts in CASES.values():
            spans = list(intervals(duration, starts, (starts[-1]+duration)*16))
            self.assertEqual(len(spans), len(starts))
            for (_, end), (start, _) in zip(spans, spans[1:]):
                self.assertLess(end, start)
            totals[group] = totals.get(group,0) + len(spans) - EXAMPLES
        self.assertEqual(totals, dict(dev21=4,rapid21=14,replay24=10))

    def test_bad_boundaries_fail_closed(self):
        for starts in ((0,5000,10000), (-1,5000,10000,15000),
                       (0,5000,10000,13500), (0,5000,10000,17000)):
            with self.assertRaises(ValueError):
                list(intervals(4000, starts, 320000))

    def test_repeated_waveform_rejected_even_when_scaled_and_shifted(self):
        try:
            import numpy as np
            import scipy.signal
        except ImportError:
            self.skipTest('Audio evaluation environment required')
        signal = np.random.default_rng(31).normal(size=320000)
        signal[240000:304000] = np.roll(signal[:64000], 10)*.4
        with self.assertRaisesRegex(ValueError, 'duplicated'):
            cut(signal, 4000, (0,5000,10000,15000))

    def summary(self, label, generic, legacy, personal):
        row = dict(label=label,condition='clean',source='negative21' if label=='alarm' else 'id',
                   generic=generic,legacy=legacy,personal=personal,legacy_matched=True,matched=True)
        name = label+'/clean'
        return name,compare([row])[name]

    def test_wrong_second_alert_is_detected_even_if_first_is_correct(self):
        clock = [['alarm',False,1500]]
        incorrect = clock + [['doorbell',False,7250]]
        name, fixed = self.summary('alarm',clock,incorrect,clock)
        self.assertEqual(fixed['legacy_additional_doorbell'],1)
        self.assertEqual(fixed['personal_additional_doorbell'],0)
        self.assertFalse(regression(name,fixed))
        self.assertTrue(regression(*self.summary('alarm',clock,incorrect,incorrect)))

    def test_silent_update_is_not_a_new_first_request(self):
        first = [['uncertain_ring',False,1250]]
        revised = first + [['doorbell',True,2250]]
        name, result = self.summary('doorbell',first,revised,revised)
        self.assertEqual(result['personal_first_doorbell'],0)
        self.assertEqual(result['personal_additional_doorbell'],0)
        self.assertEqual(result['personal_first_uncertain_ring'],1)
        self.assertFalse(regression(name,result))
        self.assertTrue(regression(*self.summary('alarm',first,revised,revised)))

    def test_lost_personal_benefit_is_a_regression_even_if_generic_is_silent(self):
        self.assertTrue(regression(*self.summary('doorbell',[],[['doorbell',False,1500]],[])))
