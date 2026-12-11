import base64
import unittest
from evaluation.window_review import ROW, window_evidence, background_coverage, doorbell_comparison


class WindowEvidenceTests(unittest.TestCase):
    def test_probe_aligns_to_observer_and_rejects_mismatched_lengths(self):
        raw=b''.join(ROW.pack(t,0,1,0,1,0,1) for t in (500,1000,2000))
        probe=dict(model='fsd-linear-20261211',data=base64.b64encode(bytes([2,0,3])).decode())
        device=dict(duration_s=3,windows=dict(format='target-windows-v1',truncated=False,
                    doorbell_probe=probe,data=base64.b64encode(raw).decode()))
        rows=doorbell_comparison(device,[dict(label='doorbell',onset_s=1,offset_s=1.5)])
        self.assertEqual(rows[0][1],{2:1,0:1,3:1})
        self.assertEqual(rows[1][1],{0:1,3:1})
        probe['data']=base64.b64encode(bytes([1,2])).decode()
        with self.assertRaises(ValueError): doorbell_comparison(device,[])

    def test_idle_or_interrupted_round_cannot_supply_background_exposure(self):
        cfg=dict(paused=False,enabled={k:True for k in ('knock','doorbell','alarm')})
        device=dict(duration_s=3,configuration_at_start=cfg)
        def record(times):
            raw=b''.join(ROW.pack(t,0,1,0,1,0,1) for t in times)
            device['windows']=dict(format='target-windows-v1',truncated=False,data=base64.b64encode(raw).decode())
        self.assertEqual(background_coverage(device),0)
        record(range(1000,3001,250))
        self.assertEqual(background_coverage(device),2)
        cfg['paused']=True
        self.assertEqual(background_coverage(device),0)
        cfg['paused']=False
        record([1000,1250,2500,2750,3000])
        self.assertEqual(background_coverage(device),0)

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
