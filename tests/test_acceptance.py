import unittest
from evaluation.acceptance import aggregate


def session(code,seconds,truth):
    options = dict(scene='home',enhanced=False,paused=False,enabled=dict(knock=True,doorbell=True,alarm=True),
                   cooldown_s=dict(knock=15,doorbell=15,alarm=15))
    phone = dict(schema='shengjing.phone.v1',round=code,duration_s=seconds,phone=[],app_version='0.12.0',
                 simulated_excluded=0,configuration_changed=False,configuration_at_start=options)
    notes = dict(schema='shengjing.observer.v1',round=code,observed_s=seconds,complete=True,wrist=[],truth=truth)
    return phone,notes


class AcceptanceTests(unittest.TestCase):
    def test_uncertain_ring_counts_as_a_request_without_becoming_a_target(self):
        phone, observer = session('aabbcc01', 45, [dict(label='doorbell',onset_s=2,offset_s=3)])
        phone['phone'] = [dict(n=1, label='uncertain_ring', at_s=2.5, delivery='requested')]
        observer['wrist'] = [dict(n=1, wrist='seen', wrist_s=3)]
        totals, classes, skipped = aggregate([(phone, observer)], practice=True)
        self.assertFalse(skipped)
        self.assertEqual(set(classes), {'knock', 'doorbell', 'alarm'})
        self.assertEqual(classes['doorbell']['hits'], 0)
        self.assertEqual(totals['uncertain_rings'], 1)
        self.assertEqual(totals['wrist_seen'], 1)
        self.assertEqual(totals['timed'], 0)
        observer['truth'] = []
        totals, _, _ = aggregate([(phone, observer)], practice=True)
        self.assertEqual(totals['background_alerts'], 1)

    def test_pools_observed_timings_and_excludes_unversioned_rounds(self):
        pairs=[]
        for n, delay in enumerate([1,1,8,12]):
            phone,notes=session(f'{n:08x}',30,[dict(label='alarm',onset_s=2,offset_s=3)])
            phone['phone']=[dict(n=1,label='alarm',at_s=2.5,delivery='requested')]
            notes['wrist']=[dict(n=1,wrist='seen',wrist_s=2+delay)]
            pairs.append((phone,notes))
        del pairs[-1][0]['app_version']
        totals,_,excluded=aggregate(pairs)
        self.assertEqual((totals['timed'],totals['p50'],totals['p95']),(3,1,8))
        self.assertEqual(excluded['缺少应用版本'],1)

    def test_counts_exposure_separately_and_refuses_duplicates(self):
        a=session('aa000000',3600,[])
        b=session('bb000000',30,[dict(label='knock',onset_s=1,offset_s=2)])
        totals,classes,_=aggregate([a,b])
        self.assertEqual(totals['background_s'],3600)
        self.assertEqual(classes['knock']['events'],1)
        with self.assertRaises(ValueError): aggregate([a,a])
        b[0]['configuration_at_start']['enhanced']=True
        with self.assertRaises(ValueError): aggregate([a,b])
        b[0]['configuration_changed']=True
        totals,_,excluded=aggregate([a,b])
        self.assertEqual((totals['rounds'],sum(excluded.values())),(1,1))
