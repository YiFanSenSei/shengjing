"""Local numeric checks using the project's audio environment, no downloads."""
import unittest

import numpy as np

from room_audio import views, records
from train_room import hardest, windows
from room_validation import metrics


class TrainingTest(unittest.TestCase):
    def test_data_isolation(self):
        rows = records()
        self.assertEqual(486, len({r['sha256'] for r in rows}))
        self.assertTrue(all(r['split'] == 'train' for r in rows))

    def test_room_augmentations_repeat_and_preserve_clean_signal(self):
        x = np.sin(np.arange(4800)*.12).astype('f')
        rooms = [np.random.default_rng(1).normal(size=9000).astype('f')]
        a = list(views(x, 'one', 'doorbell', rooms))
        b = list(views(x, 'one', 'doorbell', rooms))
        self.assertEqual(len(a),16)
        self.assertEqual(len(list(views(x, 'two', 'knock', rooms))),5)
        np.testing.assert_array_equal(a[0][16000:-16000],x)
        for u, v in zip(a, b):
            self.assertTrue(np.isfinite(u).all() and np.abs(u).max() <= 1)
            np.testing.assert_array_equal(u,v)
        self.assertNotEqual(len(a[0]),len(a[5]))

    def test_no_future_or_adjacent_clip_leakage(self):
        x = np.arange(48).reshape(8, 6)
        for hops, root in [(3, False), (5, True)]:
            a = windows(x,hops,root)
            np.testing.assert_array_equal(a[:6],windows(x[:6],hops,root))
            np.testing.assert_array_equal(windows(np.zeros_like(x),hops,root),np.zeros_like(a))
        best = hardest(np.array([1.,4.,4.,5.,4.,8.]),np.array([0,3,5]))
        np.testing.assert_array_equal(best,[1,3,5])

    def test_ranking_handles_ties_without_looking_at_order(self):
        a = metrics([True,False],[1,1])
        b = metrics([False,True],[1,1])
        self.assertEqual(a,b)
        self.assertEqual(.5,a['average_precision'])
        self.assertEqual(.5,a['roc_auc'])
        self.assertEqual(1,metrics([False,True],[1,2])['average_precision'])
