import base64
import unittest
from evaluation.window_review import ROW, window_evidence


class WindowEvidenceTests(unittest.TestCase):
    def test_time_bounds_and_invalid_sentinel(self):
        rows = [ROW.pack(t,score,reason,-1,0,123,1) for t,score,reason in
                [(999,900,6),(1000,400,3),(3500,850,2),(3501,950,6)]]
        device = dict(duration_s=4,windows=dict(format='target-windows-v1',truncated=False,
                      data=base64.b64encode(b''.join(rows)).decode()))
        truth = [dict(onset_s=1,offset_s=1.5,label=k) for k in ('knock','doorbell')]
        knock, bell = window_evidence(device,truth)
        self.assertEqual((knock['windows'],knock['peak'],knock['reasons']),(2,.85,{'间隔抑制':1,'同串合并':1}))
        self.assertIsNone(bell['peak'])
        device['windows']['data'] += 'z'
        with self.assertRaises(ValueError):
            window_evidence(device,truth)
