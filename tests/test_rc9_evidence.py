"""Cross-check the claims shown in the offline RC9 review, without audio, network or ML."""
from collections import Counter
import unittest
from unittest.mock import patch

from evaluation import review_evidence as evidence, split_audit


class EvidenceTest(unittest.TestCase):
    def test_locked_sources_and_denominators(self):
        groups = split_audit.pools()
        self.assertEqual([len(groups[k]) for k in ('development', 'first', 'second')], [126, 114, 106])
        held = groups['second']
        self.assertEqual(len({r['group'] for r in held}), 106)
        previous = {r['group'] for k in ('first', 'development') for r in groups[k] if r.get('group')}
        self.assertFalse(previous.intersection(r['group'] for r in held))
        result = evidence.read('home33-results')
        self.assertEqual(result['selection_sha256'], split_audit.LOCK33)
        self.assertEqual({r['id'] for r in held}, {t['id'] for t in result['traces']})
        self.assertTrue(result['timed']['passed'])
        self.assertTrue(all(t['before'] == t['after'] for t in result['traces']))

    def test_first_request_in_window_is_separate_from_any_request(self):
        rows = evidence.external()
        self.assertEqual(len({r['source'] for r in rows}), 106)
        self.assertEqual(Counter(r['expected'] for r in rows),
                         {'control': 73, 'alarm': 3, 'doorbell': 30})
        expected = {'door': (12, 4), 'entry': (18, 8), 'wake': (3, 1)}
        for group, (n, hits) in expected.items():
            subset = [r for r in rows if r['group'] == group]
            self.assertEqual(len(subset), n)
            self.assertEqual(sum(r['verdict'] == 'hit' for r in subset), hits)
        controls = [r for r in rows if r['expected'] == 'control']
        self.assertEqual(Counter(r['group'] for r in controls if r['verdict'] == 'extra'),
                         {'call': 8, 'clatter': 13, 'oven': 3})
        for row in rows:
            events = [(t, kind) for t, kind, updated in row['actions'] if not updated]
            if row['expected'] == 'control':
                self.assertEqual(bool(events), row['verdict'] == 'extra')
            else:
                hit = bool(events and events[0][1] == row['expected'] and any(
                    start <= events[0][0] <= end + 2000 for start, end in row['marks']))
                self.assertEqual(hit, row['verdict'] == 'hit')

    def test_rejected_and_released_paths_not_combined(self):
        totals = evidence.historical()['all']
        self.assertEqual([sum(row) for row in totals], [522] * 3)
        self.assertEqual([row[0] for row in totals], [296, 307, 303])
        self.assertFalse(evidence.read('home32-first-results')['home32']['passed'])
        self.assertTrue(evidence.read('home32-final-results')['home32']['passed'])
        self.assertTrue(evidence.read('fs32-results')['passed'])

    def test_weak_profiles_cannot_be_counted_as_public_requests(self):
        followup = evidence.read('family32-results')['followup']
        data = evidence.family()
        self.assertEqual(sum(data['eligibility'].values()), 24)
        for gate in ('standard', 'preview'):
            check = followup['controls'][gate]
            self.assertEqual(check['trials'], 73 * data['eligibility'][gate])
            self.assertEqual(check['generic_requests'], check['released_requests'])
            self.assertEqual(check['released_trace_changes'], 0)
        changes = data['compared']
        self.assertEqual(len([r for r in changes if r['control']]), 1)
        for row in changes:
            if row['gate'] == 'preview':
                self.assertEqual(row['baseline'], row['released'])
                self.assertNotEqual(row['released'], row['with_previews'])
            else:
                self.assertNotEqual(row['baseline'], row['released'])
                self.assertFalse(row['control'])

    def test_limited_request_is_not_a_success_or_latency_sample(self):
        data = evidence.collect()
        self.assertEqual(data['median_ms'], 1676.5)
        rows = data['plans']
        self.assertEqual(Counter(r['status'] for r in rows), {'PLAN': 6, 'HTTP_429': 1})
        for row in rows:
            if row['status'] == 'PLAN':
                self.assertEqual(row['expected'], row['checked'])
            else:
                self.assertFalse(row['checked'])
                self.assertFalse(row['proposed'])

    def test_standalone_replay_does_not_embed_endpoints_or_raw_media(self):
        page = evidence.render()
        self.assertIn("default-src 'none'", page)
        self.assertIn("form-action 'none'", page)
        self.assertNotIn('insert-evidence', page)
        self.assertNotRegex(page.lower(), r'https?://|data:audio|authorization|\.wav\b|api[_-]?key')
        with patch.object(evidence, 'collect', return_value={'text': '</script><a>'}):
            escaped = evidence.render()
            self.assertNotIn('</script><a>', escaped)
            self.assertIn(r'\u003c/script\u003e', escaped)


if __name__ == '__main__':
    unittest.main()
