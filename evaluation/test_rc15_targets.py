"""Synthetic distillation tests. No GPU, weights, private audio or torch needed."""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
import stream_targets as target


class Targets(unittest.TestCase):
    def test_speed_and_offset_match_augmentation(self):
        row = {"id": "synthetic"}
        x = np.sin(np.arange(16000) * .1).astype('f')
        signals = target.room_audio.views(x, row['id'], 'doorbell', [np.ones(48000)])
        for i, signal in enumerate(signals):
            _, speed, _, decay = target.room_audio.VIEWS[i]
            tail = max(0, int(16000 * decay) - 1)
            offset = len(signal) - 32000 - len(x)*speed//100 - tail
            self.assertTrue(0 <= offset < 4000)
            np.testing.assert_allclose(target.timing(row, i, 3) * speed / 100 + offset / 16,
                                       [0, 250, 500], atol=1e-6)

    def test_check_origin_and_capture_disagreement(self):
        row = {"id": "sample", "sha256": "synthetic"}
        classes = np.full(447, "", dtype="U16")
        classes[135], classes[127] = "Doorbell", "Ding-dong"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for i, name in enumerate(target.TEACHERS):
                (root/name).mkdir()
                p = np.zeros((2, 447))
                p[0, 135] = float(i < 2)
                np.savez(root/name/'sample.npz', p=p, classes=classes, n_samples=4001,
                         weights_sha256=target.teacher15.WEIGHTS[name], audio_sha256=row['sha256'])
            mean, std = target.ensemble(root, row, target.TEACHERS)
            self.assertEqual((mean[0, 0], std[0, 0], std[1, 0]), (.5, .5, 0))
            with self.assertRaises(ValueError):
                target.ensemble(root, dict(row, sha256='different'), target.TEACHERS)

    def test_guide_excludes_each_held_out_creator(self):
        rows = [dict(id=str(i), fold=i, label='doorbell', author_group='home/'+str(i)) for i in range(4)]
        scores = [np.ones((4, 2)) for _ in rows]
        features = [np.full((4, 1), i) for i in range(4)]
        seen = []

        def fit(x, y, w):
            seen.append(set((2*x[:, 0]).astype(int)))
            return np.zeros(x.shape[1]+1)

        with tempfile.TemporaryDirectory() as tmp, patch.object(target.train_residence, 'sources',
                return_value=rows), patch.object(target.probe, 'load', return_value=(scores, features)), \
                patch.object(target.probe, 'examples', return_value=[(np.arange(4), 1)]), \
                patch.object(target.probe, 'logistic', side_effect=fit):
            root = Path(tmp)
            np.savez(root/'index.npz', keys=[r['id'] for r in rows], sizes=[5]*4, views=[0]*4)
            target.project(root)
            for i, fold in enumerate([0, 1, 2, 3, -1]):
                self.assertEqual(seen[i], set(range(4)) - {fold})
                guide = np.load(root/f'guide{fold}.npy', allow_pickle=False).reshape(4, 5, 2)
                self.assertFalse(guide[:, 0].any())
                for creator in range(4):
                    self.assertTrue((guide[creator, 1:, 1] == (creator != fold)).all())
                    if creator == fold:
                        self.assertFalse(guide[creator].any())


if __name__ == '__main__':
    unittest.main()
