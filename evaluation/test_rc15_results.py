"""RC15 paired traces, fold isolation and report integrity. No audio or inference."""
import hashlib
import json
from pathlib import Path
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import rc15_check as check


def read(name):
    return json.loads((check.HERE / name).read_bytes())


class ReplayTest(unittest.TestCase):
    def test_every_previous_panel_requires_the_rc14_trace(self):
        previous = read('rc14-results.json')['panels']
        self.assertEqual(check.REQUIRED, set(previous))
        for panel in previous:
            with self.subTest(panel=panel), self.assertRaisesRegex(ValueError, 'RC14 mismatch'):
                check.compare([], panel)
        for keys in (check.REQUIRED - {'challenge'}, check.REQUIRED | {'unseen', 'unknown'}):
            with self.assertRaisesRegex(ValueError, 'Incomplete'):
                check.report(dict.fromkeys(keys, []), Path('.'))

    def test_unseen_weak_labels_and_controls_do_not_receive_timing_credit(self):
        sources = [
            dict(id='a', label='doorbell', subgroup='door_weak', intervals_ms=[]),
            dict(id='b', label='doorbell', subgroup='same_creator', intervals_ms=[[100, 300]]),
            dict(id='c', label='control', subgroup='home_phone', intervals_ms=[[100, 300]]),
        ]
        tracks = dict(normal=[[], [['doorbell', False, 1250]]], visit=[[], []])
        rows = [(r['subgroup'], r['id'], r['label'], view, 48000, tracks)
                for r in sources for view in ('clean', '10', '0')]
        with patch.dict(sys.modules, rc15_data=SimpleNamespace(manifest=lambda: sources)):
            with self.assertRaisesRegex(ValueError, 'Incomplete'):
                check.compare(rows[:-1], 'unseen')
            result = check.compare(rows, 'unseen')
        normal = result['normal']
        for group in ('clean/door_weak/doorbell', 'clean/home_phone/control'):
            self.assertNotIn('timed_views', normal[group]['rc15'])
        self.assertEqual(normal['clean/same_creator/doorbell']['rc15']['first_in_time'], 1)
        self.assertEqual(normal['clean/all/control']['changes']['gained_triggered'], 1)
        self.assertFalse(result['visit']['clean/all/control']['changes'])

    def test_stream_weights_are_replaced_for_each_home_fold(self):
        base = check.base
        with (patch.object(base.train_residence, 'sources', return_value=[]),
              patch.object(base.room_audio, 'read_background', return_value=None),
              patch.object(Path, 'read_text', autospec=True, side_effect=lambda path, **kw: str(path)),
              patch.object(base, 'run', return_value=[]) as run):
            check.home_replay(None, None, Path('folds'), skip_zero=True)
            self.assertEqual(run.call_count, 4)
            for i, call in enumerate(run.call_args_list):
                folder = Path('folds') / f'fold{i}'
                expected = (*base.LEGACY, base.DUPLEX, 'EventWeights.java', 'StreamWeights.java')
                self.assertEqual(call.args[2], {k: str(folder / k) for k in expected})
                self.assertEqual(call.kwargs, dict(arms=('rc14', 'rc15'), skip_zero=True))
            run.reset_mock()
            check.previous.home_replay(None, None, Path('folds'))
            self.assertNotIn('StreamWeights.java', run.call_args.args[2])
            self.assertEqual(run.call_args.kwargs, dict(arms=('rc13', 'rc14'), skip_zero=False))

    def test_report_scope_and_distinct_folds(self):
        panels = dict.fromkeys(check.REQUIRED, [])
        with (patch.object(check, 'compare', return_value={}),
              patch.object(Path, 'read_text', autospec=True, side_effect=lambda path, **kw: str(path))):
            for keys in (panels, {**panels, 'unseen': []}):
                report = check.report(keys, Path('folds'))
                self.assertEqual(set(report['panels']), set(keys))
                self.assertEqual(len(set(report['stream_weights_sha256_lf'].values())), 5)
        with (patch.object(check, 'compare', return_value={}),
              patch.object(Path, 'read_text', return_value='same'),
              self.assertRaisesRegex(ValueError, 'distinct')):
            check.report(panels, Path('folds'))

    def test_skip_zero_uses_both_arms_outside_reference_comparison(self):
        samples = object()
        fake = SimpleNamespace(challenge=Mock(return_value=samples))
        with (patch.dict(sys.modules, rc15_data=fake),
              patch.object(check, 'home_replay', return_value=[]) as home,
              patch.object(check.base, 'run', return_value=[]) as run,
              patch.object(check, '_measures', return_value={}) as measures):
            result = check.check_input('files', 'model', 'folds')
            self.assertEqual(set(result), {'home32', 'unseen'})
            home.assert_called_once_with('files', 'model', 'folds', skip_zero=True)
            fake.challenge.assert_called_once_with('files')
            run.assert_called_once_with('model', samples, arms=('rc14', 'rc15'), skip_zero=True)
            self.assertEqual(measures.call_count, 2)


class ReportTest(unittest.TestCase):
    def test_frozen_reference_and_weights(self):
        result = read('rc15-results.json')
        old = read('rc14-results.json')
        self.assertEqual(result['tolerance_ms'], old['tolerance_ms'])
        self.assertEqual(result['tolerance_ms'], check.base.timed_replay.TOLERANCE_MS)
        weights = result['stream_weights_sha256_lf']
        self.assertEqual(set(weights), {'full', 'fold0', 'fold1', 'fold2', 'fold3'})
        self.assertEqual(len(set(weights.values())), len(weights))
        for digest in weights.values():
            self.assertRegex(digest, r'^[a-f0-9]{64}$')
        text = (check.base.prior.CORE / 'StreamWeights.java').read_text(encoding='utf8')
        self.assertEqual(weights['full'], hashlib.sha256(text.encode()).hexdigest())
        self.assertIn(set(result['panels']), (check.REQUIRED, check.REQUIRED | {'unseen'}))
        for name, original in old['panels'].items():
            current = result['panels'][name]
            self.assertEqual(current['trace_sha256'][0], original['trace_sha256'][1], name)
            self.assertEqual(current['views'], original['views'])
            for mode in check.base.MODES:
                self.assertEqual(set(current[mode]), set(original[mode]))
                for key, stats in original[mode].items():
                    for field in ('rc14', 'recordings', 'views'):
                        self.assertEqual(current[mode][key][field], stats[field], (name, mode, key))
        ambient = result['panels']['ambient']
        self.assertEqual(ambient['duration_seconds'], old['panels']['ambient']['duration_seconds'])
        for key, recording in old['panels']['ambient']['per_recording'].items():
            for mode in check.base.MODES:
                self.assertEqual(ambient['per_recording'][key][mode]['rc14'], recording[mode]['rc14'])
        if (check.HERE / 'rc15-input-results.json').is_file():
            skipped = read('rc15-input-results.json')
            self.assertEqual(set(skipped), {'home32', 'unseen'})
            for name, panel in skipped.items():
                regular = result['panels'][name]
                self.assertEqual(panel['views'], regular['views'])
                for mode in check.base.MODES:
                    self.assertEqual(set(panel[mode]), set(regular[mode]))
                    for key, stats in panel[mode].items():
                        self.assertEqual(stats['views'], regular[mode][key]['views'])
                        self.assertEqual(stats['recordings'], regular[mode][key]['recordings'])

    def test_paired_changes(self):
        panels = read('rc15-results.json')['panels']
        for name, panel in panels.items():
            self.assertEqual(len(panel['trace_sha256']), 2)
            for digest in panel['trace_sha256']:
                self.assertRegex(digest, r'^[a-f0-9]{64}$')
            for mode in check.base.MODES:
                for key, stats in panel[mode].items():
                    old, new = (stats[arm] for arm in check.ARMS)
                    changes = stats['changes']
                    self.assertLessEqual(stats['recordings'], stats['views'])
                    for metric in ('first_correct', 'triggered', 'first_in_time', 'requests'):
                        self.assertEqual(new.get(metric, 0) - old.get(metric, 0),
                                         changes.get('gained_' + metric, 0) - changes.get('lost_' + metric, 0),
                                         (name, mode, key, metric))
        if 'unseen' in panels:
            sources = read('rc15_sources.json')
            panel = panels['unseen']
            self.assertEqual(panel['views'], 3 * len(sources))
            for mode in check.base.MODES:
                for view in ('clean', '10', '0'):
                    controls = sum(r['label'] == 'control' for r in sources)
                    self.assertEqual(panel[mode][view + '/all/control']['views'], controls)
                    for group in {r['subgroup'] for r in sources}:
                        subset = [r for r in sources if r['subgroup'] == group]
                        label = subset[0]['label']
                        bucket = panel[mode][f'{view}/{group}/{label}']
                        self.assertEqual(bucket['views'], len(subset))
                        self.assertEqual(bucket['recordings'], len(subset))
                        for arm in check.ARMS:
                            timed = sum(bool(r['intervals_ms']) and label != 'control' for r in subset)
                            self.assertEqual(bucket[arm].get('timed_views', 0), timed)


if __name__ == '__main__':
    unittest.main()
