"""Causality, numerical parity, quantization, and reset tests, with synthetic signals only."""
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import unittest

import numpy as np

import duplex_audio as audio
import export_duplex as bridge
import train_duplex


HERE = Path(__file__).resolve().parent
CORE = HERE.parent/'agent/engine/src/main/java/org/shengjing/core'


def deployed():
    src = (CORE/'DuplexWeights.java').read_text(encoding='utf8')
    params = []
    for unit, payload in re.findall(r'decode\(([\de.+-]+)f,([^)]*)\)', src):
        raw = bytes.fromhex(''.join(re.findall(r'"([a-f0-9]+)"', payload)))
        params.append(np.frombuffer(raw, '>i2').astype('f') * np.float32(unit))
    shapes = [(154,), (154,)]
    for n, h in ((154, 40), (1056, 36)):
        shapes.extend([(n, h), (h,), (3*h, 28), (28,), (84, 20), (20,), (20, 3), (3,)])
    return [p.reshape(s) for p, s in zip(params, shapes, strict=True)]


def samples(seed, size):
    rng = np.random.default_rng(seed)
    t = np.arange((size+3)*4000)/16000
    pcm = rng.standard_normal(len(t))*.002
    for at, hz in ((.65, 747), (1.3, 544), (4.9, 928), (6.1, 577)):
        pcm += .3*np.sin(t*hz*2*np.pi)*np.exp(-3*np.maximum(t-at, 0))*(t >= at)
    pcm[:1600] = 0
    e = rng.integers(0, 256, (size, 1024)).astype('f')
    y = rng.random((size, 32)).astype('f')**5
    return pcm.astype('f'), e, y


class DuplexTest(unittest.TestCase):
    def test_causal(self):
        pcm, e, y = samples(22, 42)
        x = audio.features(audio.spectrum(pcm))
        earlier = audio.features(audio.spectrum(pcm[:20*4000]))
        np.testing.assert_array_equal(x[:17], earlier)
        p = deployed()
        np.testing.assert_allclose(bridge.reference(x, e, y, p)[:17],
                                   bridge.reference(earlier, e[:17], y[:17], p), atol=1.e-4)
        # Even wildly different embeddings cannot change the independent branch.
        u = bridge.reference(x, e, y, p)
        v = bridge.reference(x, 0*e, 0*y, p)
        np.testing.assert_array_equal(u[:, :3], v[:, :3])
        self.assertGreater(np.max(abs(u[:, 3:]-v[:, 3:])), .1)

    def test_declared_training_boundary(self):
        rows = train_duplex.train_residence.sources()
        self.assertEqual(len(rows), 708)
        self.assertTrue(all(r['split'] == 'train' for r in rows))
        by_creator = {}
        for row in rows:
            self.assertEqual(by_creator.setdefault(row['author_group'], row['fold']), row['fold'])
        for v in audio.HOME:
            row = dict(id='test', intervals_ms=[[5000, 5500]])
            duration = np.ones(16000*10)
            rooms = [np.ones(36000)]
            signal = next(a for i, a in enumerate(audio.room_audio.views(
                duration, row['id'], 'doorbell', rooms)) if i == v)
            speed = audio.room_audio.VIEWS[v][1]/100
            lead = len(signal)-round(len(duration)*speed)-16000
            if audio.room_audio.VIEWS[v][3]:
                lead -= round(audio.room_audio.VIEWS[v][3]*16000)-1
            t = 1000+np.arange(36)*250-lead/16
            np.testing.assert_array_equal(audio.active(row, v, 36),
                                          (t >= 5000*speed+100) & (t <= 5500*speed+850))

    def test_quantizer_rejects_nonfinite(self):
        self.assertRaises(ValueError, bridge.quantize, np.array([np.nan]))

    def test_java_parity(self):
        p = deployed()
        data, expected = bytearray(), []
        for seed, size in ((7, 38), (9, 10), (7, 38)):
            pcm, e, y = samples(seed, size)
            frames = np.lib.stride_tricks.sliding_window_view(pcm[400:], 15600)[::4000]
            data.extend(struct.pack('>i', size))
            data.extend(np.hstack((frames, e, y)).astype('>f4').tobytes())
            x = audio.features(audio.spectrum(pcm))
            expected.append(np.hstack((x, bridge.reference(x, e, y, p))))
        data.extend(struct.pack('>i', -1))
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp,
                            *CORE.glob('*.java'), HERE/'DuplexProbe.java'], check=True)
            output = subprocess.check_output(['java', '-cp', tmp, 'org.shengjing.core.DuplexProbe'],
                                             input=bytes(data))
        actual = np.frombuffer(output, '>f4').reshape(-1, 160)
        np.testing.assert_array_equal(actual[:38], actual[-38:])
        np.testing.assert_allclose(np.vstack(expected), actual, atol=.0002, rtol=.0001)


if __name__ == '__main__':
    unittest.main()
