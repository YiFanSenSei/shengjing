"""Synthetic tests and published aggregate checks. Do not open held-out audio."""
import hashlib
import json
from pathlib import Path
import unittest

import numpy as np

from temporal_audio import extract
import temporal_folds
from temporal_replay import details, separate, summarize, weight_summary
from train_temporal import Clips, bags, fit, paired_changes, resampled_ap, sources, views


def sample(key, fold, label, data, active=None):
    if active is None:
        active = np.ones(len(data), dtype=bool)
    return key, key, fold, label, 0, True, data, active


class TemporalTest(unittest.TestCase):
    def test_time_order_boundary_padding_and_no_future(self):
        frames = np.zeros((12, 32), np.float32)
        frames[:, 0] = (np.arange(1, 13)/16)**2
        frames[:, 1] = frames[::-1, 0]
        prior = sample('a', 1, 'control', np.ones_like(frames))
        dataset = Clips([prior, sample('b', 2, 'doorbell', frames)])
        z = dataset.features()[12:]
        np.testing.assert_array_equal(z[:7], Clips([sample('b', 2, 'doorbell', frames[:7])]).features())
        np.testing.assert_allclose(z[0, ::32], np.array([.5, 0, 0, 1])/16)
        np.testing.assert_allclose(z[6, ::32], np.array([6.5, 4.5, 2, 7])/16)
        np.testing.assert_allclose(z[6, 1::32], np.array([6.5, 8.5, 11, 10])/16)

    def test_holdout_cannot_enter_training_or_break_grouping(self):
        held = dict(role='holdout', split='train', id='h', group='h', author='A. B.', sha256='1')
        with self.assertRaises(ValueError):
            extract(None, None, None, [held])
        with self.assertRaises(ValueError):
            list(views([held], None, None))
        other = dict(id='d', group='d', sha256='2', author='Jane Doe')
        separate([held], [other])
        for field in ('id', 'sha256', 'group'):
            with self.assertRaises(ValueError):
                separate([held], [{**other, field: held[field]}])
        with self.assertRaises(ValueError):
            separate([held], [{**other, 'author': 'a b'}])
        with self.assertRaises(ValueError):
            separate([held, held], [])

    def test_hard_mining_and_weights_are_fold_local(self):
        rng = np.random.default_rng(9)
        signal = rng.random((30, 32), dtype=np.float32)
        active = np.zeros(30, dtype=bool)
        active[10:16] = True
        train = [sample('a', 0, 'doorbell', signal, active),
                 sample('b', 0, 'control', signal[::-1])]
        held = sample('c', 1, 'doorbell', signal*0)
        d = Clips([*train, held])
        table, truth, _, pick = bags(d, d.fold == 0)
        np.testing.assert_array_equal(truth, [1, 0, 0])
        self.assertTrue(d.active[table[0]].all())
        self.assertTrue(d.outside_bell()[table[2]].all())
        self.assertTrue((d.fold[d.clip[table]] == 0).all())
        winner = pick(np.arange(len(d.y), dtype=float))
        np.testing.assert_array_equal(winner, [15, 59, 29])
        trained = fit(d, d.features(), d.fold == 0, 33, epochs=2)
        d2 = Clips(train)
        for a, b in zip(trained, fit(d2, d2.features(), d2.fold == 0, 33, epochs=2), strict=True):
            np.testing.assert_array_equal(a, b)

    def test_paired_resampling_keeps_ties_and_correlated_views(self):
        truth = np.array([True, False, True, False])
        scores = np.array([.8, .8, .1, .2])
        counts = np.array([[1, 1, 1, 1], [2, 0, 0, 2], [1, 2, 1, 0]])
        np.testing.assert_allclose(resampled_ap(truth, scores, counts), [.5, 1., (1/3 + .5)/2])
        groups = np.array(['mixed', 'mixed', 'positive', 'negative'])
        same = paired_changes(truth, {'ordered': scores, 'other': scores}, groups, repeats=40)
        self.assertEqual([0., 0.], same['other'])
        with self.assertRaises(ValueError):
            paired_changes(truth & False, {'ordered': scores}, groups)

    def test_development_group_assignment(self):
        rows = sources()
        self.assertEqual(468 + 126, len(rows))
        self.assertEqual(122, len({r['author_group'] for r in rows if 'role' in r}))
        self.assertEqual(set(range(4)), {r['fold'] for r in rows})
        self.assertEqual(len({r['author_group'] for r in rows}),
                         len({(r['author_group'], r['fold']) for r in rows}))

    def test_timed_guard_still_rejects_an_early_correct_label(self):
        items = [('door', 'doorbell'), ('call', 'control'), ('oven', 'control'), ('clatter', 'control')]
        records = [dict(id=group, subgroup=group, label=label, intervals_ms=[[5000, 7000]])
                   for group, label in items]
        rows = [('home32', group, label, 'clean', 160000, ([], [])) for group, label in items]
        rows[0][-1][1].append(('doorbell', False, 2000))
        report = summarize(rows, 'home32', records)
        self.assertEqual(1, report['first_by_condition']['clean']['after']['correct'])
        self.assertEqual(1, report['timed']['regressions']['added_early'])
        self.assertFalse(report['passed'])

    def test_first_alarm_later_alarm_and_relabel_are_separate(self):
        def row(key, before, after):
            return 'a', key, 'doorbell', 'clean', 160000, (before, after)
        bell, early = ('doorbell', False, 3000), ('doorbell', False, 2750)
        first, later = ('alarm', False, 2000), ('alarm', False, 6000)
        update = 'alarm', True, 5000
        rows = [row('1', [bell, update, later], [early, update, later]),
                row('2', [first, later], [first, later]), row('3', [], [bell])]
        groups, shifts = details(rows)
        self.assertEqual({'250': 1}, shifts)
        stats = groups['doorbell']['clean']
        self.assertEqual(1, stats['before']['first_silent'])
        self.assertEqual(0, stats['after']['first_silent'])
        for side in ('before', 'after'):
            self.assertEqual(3, stats[side]['alarm_requests'])
            self.assertEqual(1, stats[side]['first_alarm'])
            self.assertEqual(2, stats[side]['files_with_alarm'])
            self.assertEqual(1, stats[side]['alarm_only_after_first'])
            self.assertEqual(2, stats[side]['later_alarm_requests'])

    def test_published_replay_matches_weights_and_subtotals(self):
        for name in ('temporal-results.json', 'temporal-f-results.json'):
            with self.subTest(name=name):
                self.check_replay(json.loads(Path(__file__).with_name(name).read_text(encoding='utf8')))

    def check_replay(self, report):
        for name, n in (('history', 4879), ('independent', 160)):
            panel = report[name]
            self.assertTrue(panel['passed'])
            self.assertEqual(weight_summary(), panel['verifier'])
            self.assertEqual(n, sum(r['after']['clips'] for r in panel['by_label'].values()))
            self.assertEqual(sum(panel['earlier_conditions'].values()), sum(panel['earlier_ms'].values()))
            for label, conditions in panel['by_label_condition'].items():
                for side in ('before', 'after'):
                    for item in ('clips', 'first_correct', 'requests'):
                        self.assertEqual(panel['by_label'][label][side][item],
                                         sum(r[side][item] for r in conditions.values()))
        self.assertTrue(report['independent']['timed']['passed'])

    def test_frozen_candidate_and_four_fold_totals(self):
        here = Path(__file__).resolve().parent
        core = here.parent / 'agent/engine/src/main/java/org/shengjing/core'
        def digest(path):
            return hashlib.sha256(path.read_text(encoding='utf8').encode()).hexdigest()
        self.assertEqual('152d9f4ad33dd76bf323cd75b3612d8e8d06fd72bf3d4bdf3b52599a10ef97d7',
                         digest(core / 'TemporalBell.java'))
        self.assertEqual('08c94bb181f0058100042c6290502bcc2ed37a5e304cda47ffcd775d94cd7b87',
                         digest(here / 'temporal-first/TemporalBell.java'))
        report = json.loads((here / 'temporal-f-development.json').read_text(encoding='utf8'))
        self.assertEqual((126, 122, 378), (report['recordings'], report['creator_groups'], report['views']))
        self.assertEqual({0, 1, 2, 3}, {r['fold'] for r in report['folds']})
        self.assertEqual(4, len({r['weights_java_sha256_lf'] for r in report['folds']}))
        self.assertEqual(122, sum(r['test_creator_groups'] for r in report['folds']))
        self.assertEqual(126, sum(r['test_files'] for r in report['folds']))
        current, first = (report['results'][k] for k in ('F', 'first'))
        self.assertTrue(current['passed'])
        self.assertEqual({'10dB': 1}, current['recovered_conditions'])
        self.assertEqual(54, current['by_label']['doorbell']['after']['first_correct'])
        self.assertEqual(0, sum(current['by_label'][k].get('changed', 0) for k in ('control', 'alarm')))
        self.assertFalse(first['passed'])
        self.assertEqual(1, first['timed']['regressions']['lost_interval'])

    def test_reject_missing_views_and_fallback_in_wrong_interval(self):
        records = [dict(id='x', label='doorbell', intervals_ms=[[1000, 2000]])]
        rows = [('home32-dev', 'x', 'doorbell', c, 160000, ([], []))
                for c in temporal_folds.CONDITIONS]
        offsets = {('x', c): 16000 for c in temporal_folds.CONDITIONS}
        offsets['x', '10dB'] = 18000
        with self.assertRaises(ValueError):
            temporal_folds.summarize(rows[:-1], records, offsets)
        rows[1][-1][1].append(('doorbell', False, 2000))
        result = temporal_folds.summarize(rows, records, offsets)
        self.assertFalse(result['passed'])
        self.assertEqual(1, result['timed']['regressions']['added_early'])
