"""Small analytic checks for offline sequence scoring. No recordings or network."""
import unittest

import numpy as np

from sequence30 import Bank, METHODS, N, PRIMARY, fit, frames, pairwise, pooled, warp
from sequence30_bench import predict, pruned


class SequenceTest(unittest.TestCase):
    def test_identical_alignment_and_unrelated_frames(self):
        a = np.eye(13, dtype=np.float32)[None]
        b = np.concatenate([a, np.zeros_like(a), a[:, ::-1]])
        out = warp(pairwise(a, b))
        self.assertAlmostEqual(out[0, 0], 1.)
        self.assertAlmostEqual(out[0, 1], 0.)
        self.assertLess(out[0, 2], .25)

    def test_warp_prefers_small_displacement_to_unaligned_path(self):
        a = np.eye(13, dtype=np.float32)[None]
        delayed = a[:, np.maximum(0, np.arange(13)-1)]
        cosine = pairwise(a, delayed)
        value = warp(cosine)[0, 0]
        self.assertGreater(value, np.trace(cosine[:, :, 0, 0])/13)
        self.assertLess(value, 1.)
        self.assertAlmostEqual(value, warp(pairwise(delayed, a))[0, 0])

    def test_band_keeps_remote_exact_matches_out(self):
        c = np.zeros((13, 13, 1, 1), dtype=np.float32)
        c[np.arange(9), np.arange(9)+4] = 1.
        self.assertAlmostEqual(warp(c)[0, 0], 0.)

    def test_reverse_preserves_baseline_pooling(self):
        z = frames(np.random.default_rng(1).integers(0, 256, (5, 13, 1024), dtype=np.uint8))
        np.testing.assert_allclose(pooled(z), pooled(z[:, ::-1]), atol=2e-7)

    def test_own_class_score_never_changes_cutoff(self):
        s = np.random.default_rng(7).uniform(size=(72, 24)).astype(np.float32)
        methods = {'beta8': METHODS['beta8'], 'calibrated_pool': METHODS['calibrated_pool']}
        before = fit({'pool': s}, methods)
        s[np.arange(72), np.repeat(np.arange(24), 3)] = 10
        after = fit({'pool': s}, methods)
        for method in methods:
            np.testing.assert_array_equal(before[method][0], after[method][0])
            self.assertEqual(before[method][1], after[method][1])

    def test_threshold_pruning_keeps_decisions(self):
        rng = np.random.default_rng(16)
        examples = rng.integers(0, 256, (N, 3, 13, 1024), dtype=np.uint8)
        bank = Bank(frames(examples))
        fitted = fit(bank.scores(bank.z, {'dtw'}), {PRIMARY: METHODS[PRIMARY]})
        for clip in (examples[0, :1], examples[1, 2:], np.zeros_like(examples[0, :1])):
            self.assertEqual(predict(bank, fitted, PRIMARY, clip), pruned(bank, fitted, clip)[0])
        self.assertEqual(pruned(bank, fitted, np.zeros_like(examples[0, :1])), (-1, 0))


if __name__ == '__main__':
    unittest.main()
