"""Guard source provenance and distinguish clip counts from repeated profile trials."""
from collections import Counter
import json
from pathlib import Path
import unittest


class LessonReportTest(unittest.TestCase):
    def load(self,name):
        return json.loads((Path(__file__).resolve().parents[1]/'evaluation'/(name+'.json')).read_text(encoding='utf8'))

    def test_manifests(self):
        names=('home29-realdesed','home29-kr','fs29-sources','knock29-sources')
        sources=[r for name in names for r in self.load(name)]
        self.assertEqual(len(sources),252)
        self.assertEqual(len({r['sha256'] for r in sources}),252)
        self.assertEqual(len({r['id'].removeprefix('fs-') for r in sources}),252)
        self.assertEqual(Counter(r['label'] for r in sources),
                         Counter(doorbell=66,knock=91,alarm=5,control=76,unspecified=14))
        for r in sources:
            self.assertTrue(r['source'].startswith('https://') and r['license'] and r['author'])
            self.assertNotIn('..',Path(r['file']).parts)
            self.assertRegex(r['sha256'],r'^[0-9a-f]{64}$')
        known=('knock-training-cc0','transfer-credits','ring-training','specialist-training',
               'spectrum-training','room-training','holdout2','holdout21','holdout22','holdout24',
               'holdout25','holdout26','holdout27','holdout28')
        old={r['sha256'] for name in known for r in self.load(name)}
        self.assertTrue(old.isdisjoint(r['sha256'] for r in sources))

    def test_residential_cases(self):
        clips=self.load('home29-realdesed')
        cases={r['id'] for r in clips if r['label']=='doorbell' and len(r['bell_ms'])>=4}
        report=self.load('lesson-residential')
        self.assertEqual(cases,set(report['profiles']))
        self.assertEqual(len(cases),2)
        self.assertEqual(report['groups']['real-home/doorbell']['trials'],2)
        self.assertEqual(report['groups']['real-home/doorbell']['lesson_correct'],0)

    def test_profile_and_generic_denominators(self):
        report=self.load('lesson-results')
        groups=report['groups']
        self.assertEqual(len(report['profiles']),5)
        self.assertEqual(sum(p['saved'] for p in report['profiles'].values()),5)
        self.assertEqual(sum(p['beta7'] for p in report['profiles'].values()),4)
        def group(label):
            result=Counter()
            for key,row in groups.items():
                if key.endswith('/'+label):
                    result.update(row)
            return result
        self.assertEqual(group('unfamiliar')['clips'],66)
        self.assertEqual(group('doorbell')['trials'],84)
        self.assertEqual(group('doorbell')['lesson_correct'],78)
        self.assertEqual(group('doorbell')['lost_first_correct'],0)
        self.assertEqual(group('control')['trials'],1000)
        self.assertEqual(group('alarm')['trials'],760)
        for mode,n in [('beta7',27),('lesson',7)]:
            self.assertEqual(sum(group(k)[mode+'_extra_bell'] for k in ('control','alarm')),n)
            self.assertEqual(sum(group(k)[mode+'_extra_bell_with_updates'] for k in ('control','alarm')),n)
