"""Causal pooling, frozen artifact, timing and risk checks. No audio access."""
import json
from pathlib import Path
import unittest

import numpy as np

import residence_replay as replay
import train_residence as trainer


class ResidenceTest(unittest.TestCase):
    def test_causal_buffer_stops_at_clip_boundary(self):
        def view(name, length):
            e = np.zeros((length, 1024), dtype=np.uint8)
            e[:, 0] = 3
            e[:, 1] = 4
            y = np.zeros((length, 32), dtype=np.float32)
            y[:, 0] = np.arange(length) / 10
            return name, 'doorbell', 0, 0, e, y, np.ones(length, bool), np.zeros((length, 125))
        data = trainer.Bags([view('a', 10), view('b', 8)])
        short = trainer.Bags([view('b', 5)])
        np.testing.assert_array_equal(short.ring, data.ring[10:15])
        np.testing.assert_array_equal(short.z, data.z[10:15])
        np.testing.assert_allclose(data.z[10, :2], [.2, .8/3])
        np.testing.assert_allclose(data.z[12, :2], [.6, .8])

    def test_updates_and_late_events_do_not_count(self):
        refs = {('x', 'key'): ('doorbell', [[500, 750]])}

        def report(events):
            return replay.summarize([('x', 'key', 'doorbell', 'clean', 96000, [[], events])], refs)

        late = report([['doorbell', False, 4000]])
        self.assertFalse(late['new_first_latency_ms'])
        update = report([['knock', False, 1500], ['doorbell', True, 1800]])
        self.assertFalse(update['new_first_latency_ms'])
        timely = report([['doorbell', False, 1800]])
        self.assertEqual(timely['new_first_latency_ms'], {'x': [300]})

    def test_frozen_panels_and_tradeoff(self):
        table = json.loads(Path(__file__).with_name('residence-results.json').read_bytes())
        panels = table['panels']
        self.assertEqual(table, replay.report(panels))
        for name, panel in panels.items():
            for mode, result in panel.items():
                self.assertFalse(result['lost_first'])
                self.assertFalse(result.get('timing', {}).get('regressions'))
                changed = result['changed']
                self.assertFalse(set(changed) - {'doorbell', 'control'})
                # This is an explicit cost, not an assertion of zero false positives.
                allowed = int((name, mode) == ('history', 'visit_increment'))
                self.assertLessEqual(changed.get('control', 0), allowed)
        development = panels['development']
        for name, expected in [('clean', (38, 48, 51)), ('10dB', (33, 41, 43)), ('0dB', (20, 27, 30))]:
            key = name + '/doorbell'
            normal = development['ordinary']['timing']['by_source'][key]
            focused = development['visit_increment']['timing']['by_source'][key]
            self.assertEqual(normal['after'], focused['before'])
            actual = [r['first_correct_in_time'] for r in (normal['before'], normal['after'], focused['after'])]
            self.assertEqual(tuple(actual), expected)


if __name__ == '__main__':
    unittest.main()
