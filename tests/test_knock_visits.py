import unittest

from evaluation.field_handoff import score
from evaluation.visit_metrics import visit_counts


def bout(role, start, end):
    return dict(role=role, onset_s=start, offset_s=end)


class VisitTests(unittest.TestCase):
    def test_repeats_duplicates_and_distractors_have_distinct_denominators(self):
        bouts = [bout('arrival', 1, 2), bout('repeat', 4, 5), bout('distractor', 6, 7),
                 bout('arrival', 9, 10), bout('arrival', 15, 16)]
        counts = visit_counts(bouts, [4, 4.5, 6, 9, 14, 20], 30)
        self.assertEqual(counts, dict(visits=3, first_bout_hits=1, recovered_on_repeat=1,
                                     missed_visits=1, duplicate_alerts=1, distractor_alerts=1,
                                     background_alerts=2))

    def test_invalid_roles_and_intervals_rejected(self):
        for bouts in ([bout('repeat', 1, 2)], [bout('arrival', 1, 3), bout('repeat', 2, 4)],
                      [bout('arrival', 4, 5), bout('distractor', 1, 1)], [bout('desk', 1, 2)],
                      [bout('arrival', 1, 31)]):
            with self.subTest(bouts=bouts), self.assertRaises(ValueError):
                visit_counts(bouts, [], 30)
        self.assertEqual(visit_counts([], [2], 5)['background_alerts'], 1)

    def test_field_scoring_preserves_unknowns_and_legacy_files(self):
        device = dict(schema='shengjing.phone.v1', round='1234abcd', duration_s=30, simulated_excluded=0,
                      phone=[dict(n=1, at_s=2, label='knock', delivery='requested')])
        notes = dict(schema='shengjing.observer.v1', round='1234abcd', complete=True, observed_s=31,
                     truth=[dict(label='knock', onset_s=1, offset_s=2)], wrist=[])
        self.assertNotIn('knock_visits', score(device, notes))
        with self.assertRaises(ValueError):
            score(device, {**notes, 'visit_bouts': []})
        notes['visit_bouts'] = [bout('arrival', 1, 2)]
        result = score(device, notes)['knock_visits']
        self.assertEqual(result['phone_decisions']['first_bout_hits'], 1)
        self.assertEqual(result['wrist_verified_decisions']['unverified_visits'], 1)
        self.assertNotIn('missed_visits', result['wrist_verified_decisions'])
