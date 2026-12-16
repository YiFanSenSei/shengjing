"""No network, model runtime, or private audio required."""
import hashlib
import json
from pathlib import Path
import unittest

import numpy as np

import rc12_check
import rc12_data
import residence_noise
import train_knock_context as context


class AcousticCheck(unittest.TestCase):
    def test_full_reference_is_frozen(self):
        record = json.loads(Path(__file__).with_name('rc12-results.json').read_bytes())
        weights = (context.CORE/'KnockContextWeights.java').read_text(encoding='utf8')
        self.assertEqual(record['knock_weights_sha256'], hashlib.sha256(weights.encode()).hexdigest())
        s = record['panels']
        self.assertEqual(sum(row['clips'] for row in s.values()), 5467)
        for mode in ('normal', 'visit'):
            for name in ('knock', 'alarm'):
                m = s['history']['groups'][name]
                self.assertEqual(m['rc11']['first_correct'], m[mode]['first_correct'])
            self.assertLessEqual(s['history']['groups']['control'][mode]['triggered'], 129)
            self.assertLessEqual(s['history']['groups']['doorbell'][mode]['first_alarm'], 14)
            self.assertGreaterEqual(s['existing']['timed'][mode]['realdesed/doorbell'][1], 18)
            self.assertEqual(s['existing']['timed'][mode]['fs29/knock'], [68, 68])
            for panel in ('home33', 'mixed_10', 'mixed_0', 'existing'):
                self.assertNotIn('lost_first', s[panel]['timed'][mode]['regressions'])
        self.assertEqual(len(rc12_data.extra_manifest()), 11)
        self.assertEqual(s['fresh_clean']['groups']['door/doorbell']['visit']['clips'], 4)

    def test_use_active_event_energy_not_padding(self):
        signal = np.zeros(16000)
        signal[800:4000] = .08
        tone = np.pad(signal, (16000, 16000))
        rooms = [np.array([.04, -.04])]
        a = list(residence_noise.mix(signal, 'synthetic', [(50,250)], rooms))
        b = list(residence_noise.mix(signal, 'synthetic', [(50,250)], rooms))
        self.assertEqual([k for k, _ in a], ['10', '0'])
        for (name, mixed), (_, repeated) in zip(a, b, strict=True):
            self.assertTrue(np.array_equal(mixed, repeated))
            onset = slice(16800, 20000)
            ratio = np.linalg.norm(tone[onset])/np.linalg.norm((mixed-tone)[onset])
            self.assertAlmostEqual(20*np.log10(ratio), int(name), places=4)
        with self.assertRaises(ValueError):
            list(residence_noise.mix(signal, 'empty', [(900,950)], rooms))

    def test_update_is_not_first_request(self):
        event = ['alarm', False, 2000]
        after = [event, ['doorbell', True, 2500]]
        row = ('fixture', 'x', 'doorbell', 'clean', 48000, [[event], after, []])
        result = rc12_check.measurements([row])['groups']['doorbell']
        self.assertEqual(result['normal']['first_correct'], 0)
        self.assertEqual(result['normal']['first_alarm'], 1)
        self.assertEqual(result['normal']['requests'], 1)
        self.assertEqual(result['visit']['triggered'], 0)
        with self.assertRaises(ValueError):
            rc12_check.measurements([row, row])

    def test_envelope_invariance_and_silence(self):
        x = np.random.default_rng(42).normal(size=(2,15600))
        m = context.envelope(x)
        self.assertEqual(m.shape, (2, 9))
        self.assertTrue(np.isfinite(context.envelope(np.zeros_like(x))).all())
        np.testing.assert_allclose(m, context.envelope(x*.125), atol=1e-6)
