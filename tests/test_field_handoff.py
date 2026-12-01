import unittest
from evaluation.field_handoff import score


class HandoffTests(unittest.TestCase):
    def setUp(self):
        self.phone={'schema':'shengjing.phone.v1','round':'af123456','duration_s':60,
                    'simulated_excluded':2,'phone':[{'n':1,'at_s':5,'label':'knock','delivery':'requested'}]}
        self.notes={'schema':'shengjing.observer.v1','round':'af123456','complete':True,'observed_s':61,
                    'truth':[{'label':'knock','onset_s':4,'offset_s':6}],'wrist':[]}

    def test_unknown_wrist_not_imputed_from_phone(self):
        report=score(self.phone,self.notes)
        self.assertEqual(1,report['phone']['detected'])
        self.assertEqual(1,report['wrist_unknown'])
        self.assertIsNone(report['end_to_end_latency_p50_s'])
        self.assertNotIn('wearer',report)

    def test_wearer_responses_are_independent_of_delivery(self):
        labels=['alarm','knock','doorbell','alarm','knock']
        self.notes['truth']=[dict(label=kind,onset_s=i*5,offset_s=i*5+1) for i,kind in enumerate(labels)]
        self.phone['phone']=[]
        self.notes['wearer_responses']=[dict(truth_n=i,response=answer) for i,answer in enumerate(
            ('alarm','doorbell','unidentified','no_response','unknown'),1)]
        report=score(self.phone,self.notes)
        wearer=report['wearer']
        self.assertEqual(report['verified_end_to_end_hits'],0)
        self.assertEqual((wearer['trials'],wearer['observed'],wearer['noticed']),(5,4,3))
        self.assertEqual(wearer['correct_per_observed'],.25)
        self.assertEqual(wearer['by_sound']['knock']['wrong'],1)

    def test_wearer_missing_is_unknown_only_if_explicit(self):
        entry=dict(truth_n=1,response='unknown')
        for bad in ([],[entry,entry],[dict(truth_n=True,response='unknown')],[dict(truth_n=1,response='yes')]):
            with self.subTest(rows=bad), self.assertRaises(ValueError):
                score(self.phone,{**self.notes,'wearer_responses':bad})
        report=score(self.phone,{**self.notes,'wearer_responses':[entry]})
        self.assertIsNone(report['wearer']['correct_per_observed'])

    def test_wrong_round_drafts_and_partial_observations_rejected(self):
        for patch in [{'round':'bb123456'},{'complete':False},{'unfinished':[['alarm',5]]},
                      {'observed_s':55},{'wrist':[{'n':9,'wrist':'seen'}]},
                      {'wrist':[{'n':1,'wrist':'unknown'},{'n':1,'wrist':'seen'}]}]:
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                score(self.phone,{**self.notes,**patch})

    def test_no_events_can_be_an_observed_negative(self):
        self.phone['phone']=[];self.notes['truth']=[]
        report=score(self.phone,self.notes)
        self.assertIsNone(report['phone']['recall'])
        self.assertEqual(0,report['phone']['false_alerts_per_hour'])
