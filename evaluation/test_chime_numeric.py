"""Local numeric and policy checks. No audio downloads or device required."""
import unittest

import numpy as np

from chime_mel import features, normalize, windows
from chime_compare import cutoff
from chime_trial import summarize


class ChimeTest(unittest.TestCase):
    def test_alignment_and_causality(self):
        a = np.random.default_rng(7).normal(size=47823).astype('f')
        all_windows = normalize(windows(features(a)))
        self.assertEqual((8,40,64),all_windows.shape)
        self.assertTrue(np.all(np.abs(all_windows)<=1))
        for i,end in enumerate(range(16000,len(a)+1,4000)):
            earlier = normalize(windows(features(a[:end])))
            np.testing.assert_allclose(all_windows[i],earlier[-1],atol=1e-5)
        np.testing.assert_array_equal(all_windows[0,:21],-1)
        np.testing.assert_array_equal(normalize(windows(features(np.zeros(16000)))), -1)

    def test_malformed_audio(self):
        for invalid in (np.ones(15999),np.zeros((16000,2)),np.full(16000,np.nan)):
            with self.assertRaises(ValueError):
                features(invalid)

    def test_ties_stay_below_cap(self):
        for x in (np.ones(100),np.arange(301),np.arange(49),[1.1]*50+[0.]*50):
            self.assertLessEqual(np.sum(np.array(x,dtype=np.float32)>=cutoff(x)),len(x)*.02)

    def test_correct_first_alert_and_extra_repeat_separate(self):
        bell = ['doorbell',False,1500]
        clock = ['alarm',False,4000]
        update = ['alarm',True,4300]
        rows = [
            ['paired','a','alarm','2',100000,[[bell,clock],[clock],[bell,clock,update]]],
            ['fresh28','b','doorbell','clean',100000,[[bell],[],[bell,bell]]],
            ['fresh28','c','control','clean',100000,[[],[],[clock]]]
        ]
        report = summarize(rows)
        self.assertEqual(1,report['combined']['alarm']['first_alarm'])
        self.assertEqual(0,report['combined']['alarm']['extra_alerts'])
        self.assertEqual(1,report['combined']['doorbell']['extra_alerts'])
        self.assertEqual(1,report['combined_changes']['extra_followup'])
        self.assertEqual(1,report['combined_changes']['extra_control_alert'])
        self.assertFalse(report['regression_free'])
