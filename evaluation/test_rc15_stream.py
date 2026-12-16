"""Offline checks for the RC15 stream and impact review using only synthetic inputs."""
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import unittest

import numpy as np
from scipy.signal import lfilter

import export_stream


HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'
# Shapes in the training checkpoint, independent of the exporter and Java layout.
LAYERS = (
    ('filterbank.0', (12, 10, 1, 4)),
    ('filterbank.1', (16, 12, 3, 4)),
    ('filterbank.2', (16, 16, 3, 4)),
    ('colour', (40, 128)),
    ('features', (64, 1056)),
    ('context', (48, 312)),
    ('decisions', (4, 144)),
)


def decode(source):
    """Reconstruct output-first FP parameters from the deployed signed shorts."""
    tensors = []
    for scale, body in re.findall(r'decode\(([\de.+-]+)f,([^)]*)\)', source):
        raw = bytes.fromhex(''.join(re.findall(r'"([a-f0-9]+)"', body)))
        tensors.append(np.frombuffer(raw, '>i2').astype(np.float32) * np.float32(scale))
    if len(tensors) != 2 * len(LAYERS):
        raise ValueError('Unexpected inference layer count')
    params = {}
    for i, (name, shape) in enumerate(LAYERS):
        w, b = tensors[2*i:2*i+2]
        if len(shape) == 4:
            out, channels, t, f = shape
            w = w.reshape(t, f, channels, out).transpose(3, 2, 0, 1)
        else:
            w = w.reshape(shape[::-1]).T
        params[name+'.weight'] = w
        params[name+'.bias'] = b.reshape(shape[:1])
    return params


def frequency_map(power):
    edges = np.maximum(np.rint(np.geomspace(15, 320, 65)), 15 + np.arange(65)).astype(int)
    power = power.astype(np.float64)
    level = np.sqrt(np.add.reduceat(power, edges[:-1]-15, axis=1))
    energy = np.sqrt(np.maximum(power.sum(axis=1, keepdims=True), 1e-12))
    background, _ = lfilter([.05], [1., -.95], level, axis=0, zi=.95*level[:1])
    features = np.stack((np.log1p(16*level/energy),
                         np.sqrt(1 + level/(background+.0003))-1), axis=-1)
    # The first 14 blocks warm up the background. Each hop then contributes five.
    return features[14:].reshape(-1, 5, 64, 2).transpose(0, 2, 1, 3).reshape(-1, 64, 10)


def reference(x, bands, params):
    """Full-sequence convolutions with causal padding, no rolling buffers."""
    def linear(name, values):
        return values @ params[name+'.weight'].T + params[name+'.bias']

    def taps(values, lag):
        n = len(values)
        history = np.pad(values, ((2*lag, 0), (0, 0)))
        return np.hstack([history[i:i+n] for i in (2*lag, lag, 0)])

    z = bands
    for i in range(3):
        name = f'filterbank.{i}'
        kernel = params[name+'.weight']
        t, f = kernel.shape[-2:]
        padded = np.pad(z, ((t-1, 0), (1, 1), (0, 0)))
        patches = np.lib.stride_tricks.sliding_window_view(padded, (t, f), axis=(0, 1))
        z = np.einsum('tfijk,oijk->tfo', patches[:, ::2], kernel)
        z = np.maximum(0, z + params[name+'.bias'])
    colour = linear('colour', z.reshape(len(x), -1))
    # Shared inference input uses 8*embedding and 4*sqrt(cue), student uses 10 and 2.
    embedding = np.hstack((x[:, :1024].astype(float)*1.25, x[:, 1024:]*.5))
    merged = np.maximum(0, np.hstack((colour, linear('features', embedding))))
    hidden = np.maximum(0, linear('context', taps(merged, 1)))
    return linear('decisions', taps(hidden, 2))


def recording(seed, frames):
    rng = np.random.default_rng(seed)
    samples = rng.standard_normal((14 + frames*5, 800)) * .002
    time = np.arange(samples.size).reshape(samples.shape) / 16000
    for at, hz in ((.65, 747), (1.3, 544), (4.9, 928), (6.1, 577)):
        samples += .3*np.sin(time*hz*2*np.pi)*np.exp(-3*np.maximum(time-at, 0))*(time >= at)
    spectrum = np.fft.rfft(samples*np.hanning(800), 1024, axis=1)[:, 15:320]
    power = (np.abs(spectrum)**2).astype('f')
    power[:2] = 0
    embedding = rng.integers(0, 256, (frames, 1024)).astype('f')
    embedding *= 8/np.linalg.norm(embedding, axis=1, keepdims=True)
    hints = 4*np.sqrt(rng.random((frames, 32), dtype=np.float32)**5)
    return power, np.hstack((embedding, hints))


def pack(power, x):
    payload = bytearray(struct.pack('>i', len(x)))
    start = 0
    for i, row in enumerate(x):
        end = 19 + 5*i
        payload.extend(power[start:end].astype('>f4').tobytes())
        payload.extend(row.astype('>f4').tobytes())
        start = end
    return payload


class StreamTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        directory = tempfile.TemporaryDirectory()
        cls.addClassCleanup(directory.cleanup)
        cls.work = Path(directory.name)
        cls.params = decode((CORE/'StreamWeights.java').read_text(encoding='utf8'))
        sources = ('StreamWeights', 'FrequencyMap', 'StreamStudent', 'Impact15',
                   'Policy', 'KnockImpacts', 'ImpactGuard', 'ImpactGuardWeights')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', cls.work,
                        *(CORE/(name+'.java') for name in sources),
                        HERE/'StreamProbe.java', HERE/'Impact15Test.java'], check=True)
        cls.java = ['java', '-Xmx96m', '-cp', cls.work]
        cls.probe = cls.java + ['org.shengjing.core.StreamProbe']

    def test_causal_java_parity_and_reset(self):
        power, x = recording(30, 43)
        silence = np.zeros_like(power[:19]), np.zeros_like(x[:1])
        # Isolate the spectrum and a single strong doorbell cue. The dense
        # random transfer features alone produce mostly negative logits.
        sparse = np.zeros_like(x[:17])
        sparse[:, 1024] = 4
        prefix = 9
        clips = [(power, x), recording(7, 7), silence, (power[:14+5*len(sparse)], sparse),
                 (power[:14+5*prefix], x[:prefix]), (power, x)]
        data, expected = bytearray(), []
        for p, v in clips:
            data.extend(pack(p, v))
            bands = frequency_map(p)
            expected.append(np.hstack((bands.reshape(len(v), 640), reference(v, bands, self.params))))
        data.extend(struct.pack('>i', -1))
        output = subprocess.check_output(self.probe + ['--map'], input=bytes(data))
        actual = np.frombuffer(output, '>f4').reshape(-1, 644)
        target = np.vstack(expected)
        self.assertTrue(np.isfinite(actual).all())
        np.testing.assert_allclose(actual[:, :640], target[:, :640], atol=2e-6, rtol=1e-6)
        np.testing.assert_allclose(actual[:, 640:], target[:, 640:], atol=1e-4, rtol=1e-5)
        np.testing.assert_array_equal(actual[:len(x)], actual[-len(x):])
        np.testing.assert_array_equal(actual[:prefix], actual[-len(x)-prefix:-len(x)])

    def test_export_round_trip_and_invalid_layers(self):
        path = self.work/'roundtrip.npz'
        # No teacher weights should be required or included in inference.
        np.savez(path, **self.params, **{'aux.weight': np.ones((3, 48), 'f')})
        result = decode(export_stream.export(path))
        for key, value in self.params.items():
            np.testing.assert_allclose(value, result[key], rtol=2e-6, atol=1e-7, err_msg=key)
        for key, bad in [('colour.weight', np.zeros((128, 40), 'f')),
                         ('features.bias', np.zeros(63, 'f')),
                         ('decisions.bias', np.full(4, np.nan, 'f'))]:
            with self.subTest(layer=key):
                np.savez(path, **{**self.params, key: bad})
                self.assertRaises(ValueError, export_stream.export, path)

    def test_malformed_probe_input(self):
        end = struct.pack('>i', -1)
        frame = pack(*recording(31, 1))
        for name, bad in [('length', struct.pack('>i', -2) + end),
                          ('trailing', end + b'x'), ('truncated', frame[:-1]),
                          ('power', struct.pack('>if', 1, -1.) + frame[8:] + end),
                          ('input', frame[:-4] + struct.pack('>f', np.nan) + end)]:
            with self.subTest(case=name):
                result = subprocess.run(self.probe, input=bad, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(b'java.io.', result.stderr)

    def test_impact_review(self):
        subprocess.run(self.java + ['Impact15Test'], check=True)


if __name__ == '__main__':
    unittest.main()
