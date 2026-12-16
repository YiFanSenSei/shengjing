"""Offline tests for RC14. No private input, audio or provider credentials."""
from pathlib import Path
import json
import re
import struct
import subprocess
import tempfile
import unittest

import numpy as np

import event_teacher
import rc14_check
import train_event
from test_rc13_duplex import CORE, HERE, samples


def weights():
    text = (CORE / 'EventWeights.java').read_text(encoding='utf8')
    arrays = []
    for unit, payload in re.findall(r'decode\(([\de.+-]+)f,([^)]*)\)', text):
        data = bytes.fromhex(''.join(re.findall(r'"([a-f0-9]+)"', payload)))
        arrays.append(np.frombuffer(data, '>i2').astype('f') * np.float32(unit))
    shapes = [(1056, 40), (40,), (160, 32), (32,), (32, 3), (3,)]
    return [a.reshape(s) for a, s in zip(arrays, shapes, strict=True)]


def reference(x, w):
    a, b, c, d, e, f = w
    v = np.maximum(0, x@a+b)
    history = np.pad(v, ((7, 0), (0, 0)))
    windows = np.stack([history[i:i+8] for i in range(len(x))])
    recent, old = windows[:, 4:], windows[:, :4]
    avg = recent.mean(1)
    fused = np.column_stack((v, avg, recent.max(1), avg-old.mean(1)))
    logits = np.maximum(0, fused@c+d)@e+f
    return .6*logits+.4*np.pad(logits[:-1], ((1, 0), (0, 0)))


class EventTest(unittest.TestCase):
    def test_causal_reset_and_java_parity(self):
        data, expected = bytearray(), []
        params = weights()
        for seed, n in [(3, 31), (4, 7), (3, 31)]:
            _, e, y = samples(seed, n)
            x = train_event.inputs(e, y)
            vector = x.copy()
            vector[:, :1024] *= .8
            vector[:, 1024:] *= 2
            data.extend(struct.pack('>i', n))
            data.extend(vector.astype('>f').tobytes())
            ref = reference(x, params)
            np.testing.assert_allclose(reference(x[:5], params), ref[:5], atol=.0001)
            expected.append(ref)
        data.extend(struct.pack('>i', -1))
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(['javac', '-encoding', 'utf8', '-d', tmp, *CORE.glob('*.java'),
                            HERE/'EventProbe.java'], check=True)
            raw = subprocess.check_output(['java', '-cp', tmp, 'org.shengjing.core.EventProbe'], input=data)
        actual = np.frombuffer(raw, '>f').reshape(-1, 3)
        np.testing.assert_array_equal(actual[:31], actual[-31:])
        np.testing.assert_allclose(np.vstack(expected), actual, atol=.0002, rtol=.0001)

    def test_baseline_required(self):
        bad = [('bad', 'bad', 'doorbell', 'clean', 32000, dict(normal=[[], []], visit=[[], []]))]
        self.assertRaises(ValueError, rc14_check.compare, bad, 'history')
        self.assertRaises(ValueError, rc14_check.compare, bad, 'ambient')
        self.assertRaises(ValueError, rc14_check.report, {}, Path('.'))

    def test_weak_labels_and_unknowns(self):
        self.assertEqual(event_teacher.endpoints(160800), [160800])
        with tempfile.TemporaryDirectory() as tmp:
            np.save(Path(tmp)/'s.npy', np.full((1, 527), np.nan))
            self.assertRaises(ValueError, train_event.teacher_target, Path(tmp), 's')
            np.save(Path(tmp)/'s.npy', np.zeros((2, 527)))
            self.assertTrue(np.all(train_event.teacher_target(Path(tmp), 's') == .5))

    def test_input_check(self):
        result = json.loads((HERE/'rc14-results.json').read_bytes())['panels']
        check = json.loads((HERE/'rc14-input-results.json').read_bytes())
        self.assertEqual(set(check), {'home32', 'challenge'})
        for group, count in [('home32', 720), ('challenge', 114)]:
            self.assertEqual(check[group]['views'], count)
            self.assertEqual(check[group], result[group])
        self.assertEqual(sum(p['views'] for p in result.values()), 6393)
        self.assertEqual(result['ambient']['views'], 5)
        for mode in ('normal', 'visit'):
            for name in ('alarm', 'knock', 'control'):
                self.assertEqual(result['history'][mode][name]['changes'], {})

    def test_frozen_evidence(self):
        result = json.loads((HERE/'rc14-results.json').read_bytes())
        old = json.loads((HERE/'rc13-results.json').read_bytes())
        self.assertEqual(len(set(result['event_weights_sha256_lf'].values())), 5)
        self.assertEqual(result['event_weights_sha256_lf']['full'],
                         rc14_check.hashlib.sha256((CORE/'EventWeights.java').read_text(encoding='utf8').encode()).hexdigest())
        for group, original in old['panels'].items():
            new = result['panels'][group]
            self.assertEqual(original['trace_sha256'][1], new['trace_sha256'][0])
            for mode in ('normal', 'visit'):
                for key in original[mode]:
                    self.assertEqual(new[mode][key]['rc13'], original[mode][key]['rc13'])
