"""Cache framing, chronology and policy counters, without the held-out replay."""
import json
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

from evaluation.melody_replay import (
    BATCHES, EXTRA, FRAME_FLOATS, examples, extra_groups, merge, metrics, plan, summarize,
)


class MelodyReplayTests(unittest.TestCase):
    def test_extra_only_appends_cross_file_queries(self):
        base,original,_ = plan(BATCHES)
        extended,profiles,_ = plan(BATCHES+(EXTRA,))
        self.assertEqual(list(extended),[*base,EXTRA])
        self.assertEqual({name:extended[name] for name in base},base)
        self.assertEqual({key:profiles[key] for key in original},original)
        captures,queries = extended[EXTRA]
        self.assertEqual((len(captures),len(queries)),(9,3))
        for key,index,label,split,n in queries:
            self.assertEqual((index,label,split,n),('3','doorbell','extra',96000))
            spans = profiles[key]['spans_ms']
            self.assertNotIn(spans[-1][0],{r[0] for r in spans[:3]})

    def test_extra_rejects_queries_copied_from_the_enrollment_recording(self):
        rows = [dict(id='a',label='doorbell',segments_ms=[])]
        groups = [dict(id='x',events=[('a',i*4000,(i+1)*4000) for i in range(4)])]
        with patch('evaluation.melody_replay.read',return_value=groups):
            with self.assertRaisesRegex(ValueError,'different recording'):
                extra_groups(rows)

    def test_development_contains_only_chronological_lesson_queries(self):
        batches,profiles,catalog = plan(BATCHES[:3])
        self.assertNotIn('time30-test',{name for name,_ in catalog.values()})
        self.assertEqual(list(batches),list(BATCHES[:3]))
        self.assertEqual([(len(a),len(b)) for a,b in batches.values()],[(6,2),(15,509),(30,34)])
        self.assertEqual(len(profiles),17)
        for row in profiles.values():
            intervals = row['spans_ms']
            self.assertGreater(len(intervals),3)
            for (_,_,end),(_,next_start,_) in zip(intervals,intervals[1:]):
                self.assertLessEqual(end,next_start)

    def test_adjacent_events_not_padded_from_the_neighbor(self):
        try:
            import numpy as np
        except ImportError:
            self.skipTest('Needs NumPy')
        source = {'bell':np.repeat([1.,2.,3.,4.],16000)}
        spans = [('bell',i*1000,(i+1)*1000) for i in range(4)]
        for i,part in enumerate(examples(source,spans)):
            self.assertEqual(len(part),64000)
            self.assertEqual(np.count_nonzero(part),16000)
            self.assertTrue(np.all(part[24000:40000]==i+1))
        with self.assertRaises(ValueError):
            examples(source,spans[:3]+[('bell',2999,4000)])

    def test_cache_is_framed_and_all_enrollment_precedes_queries(self):
        def encoded(value):
            return struct.pack('>i',16000)+bytes([value])*4*(16000+FRAME_FLOATS)
        end = struct.pack('>i',-1)
        batches = {}
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            out = root/'data.bin'
            for index,name in enumerate(('a','b')):
                prefix = root/name
                captures = [(name,'0','enroll','clean',16000)]
                queries = [(name,'1','doorbell','clean',16000)]
                batches[name] = captures,queries
                prefix.with_suffix('.json').write_text(json.dumps(captures+queries),encoding='utf8')
                prefix.with_suffix('.bin').write_bytes(encoded(index)+encoded(index+2)+end)
            merge(root,batches,out)
            self.assertEqual(out.read_bytes(),b''.join(encoded(i) for i in range(4))+end)
            (root/'a.bin').write_bytes(encoded(0)+encoded(2)[:-1])
            with self.assertRaises(ValueError):
                merge(root,batches,out)
            (root/'b.json').write_text(json.dumps(queries+captures),encoding='utf8')
            with self.assertRaisesRegex(ValueError,'Unexpected track'):
                merge(root,batches,out)

    def test_revisions_do_not_replace_first_request(self):
        clock = [['alarm',False,1250]]
        revised = clock+[['doorbell',True,2000]]
        row = metrics('alarm',2000,clock,clock,revised)
        self.assertEqual(row['lost_correct_alarm'],0)
        self.assertEqual(row['extra_wrong_bell'],0)
        self.assertEqual(row['extra_wrong_bell_with_updates'],1)
        early = [['doorbell',False,1000]]
        self.assertEqual(metrics('alarm',1000,clock,clock,early)['lost_correct_alarm'],1)
        late = [['doorbell',False,1500]]
        self.assertEqual(metrics('doorbell',1000,[],late,early)['first_bell_earlier'],1)

    def test_failed_profiles_stay_in_positive_denominator_and_successes_face_all_controls(self):
        profiles = {k:dict(group='train',numbered=True,
                           spans_ms=[(k,100*i,100*i+90) for i in range(4)]) for k in ('p','q')}
        rows = [('p','3','doorbell','train',96000),('q','3','doorbell','train',96000),
                ('realdesed','p','doorbell','bell_ringing',96000),
                ('train','c','control','phone_ringing',96000)]
        empty = [0,[],[]]
        hit = [1250,[],[['doorbell',False,1250]]]
        lines = [dict(melody='test',base={'saved':False}),dict(melody=None,base={'saved':False}),
                 [[],hit,empty],[[],empty,empty],[[],hit,empty],[[],hit,empty]]
        report = summarize({'train':([],rows)},profiles,
                           {key:('sample','CC0-1.0') for key in ('p','q','c')},iter(lines))
        self.assertEqual(report['positive']['total']['trials'],2)
        self.assertEqual(report['positive']['total']['first_bell_gain'],1)
        self.assertEqual(report['negative']['total']['trials'],1)
        self.assertEqual(report['negative']['total']['new_control_alert'],1)
        # The full recording of p is not an unfamiliar bell for p.
        self.assertEqual(report['unfamiliar']['total']['trials'],1)
        self.assertEqual(report['unfamiliar']['total']['matched'],0)
