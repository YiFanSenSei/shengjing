"""Local, synthetic acceptance gates. No model, Android SDK, network or credentials."""
from pathlib import Path
import unittest
from unittest.mock import patch

from scripts import review_bundle as export
from evaluation import planner_gain, review_drafts, fs32_replay, time30_fetch


class ReviewExport(unittest.TestCase):
    def test_only_the_phone_and_core_allowlist_is_admitted(self):
        for name in ('agent/engine/src/main/java/org/shengjing/core/Policy.java',
                     'apps/phone/src/main/res/xml/backup_rules.xml',
                     'apps/phone/src/main/res/anim/page_enter.xml',
                     'apps/phone/src/main/res/values/styles.xml',
                     'apps/phone/src/main/res/mipmap-anydpi-v26/ic_shengjing.xml'):
            self.assertTrue(export.allowed(name, export.BASE))
        for name in ('.git/config', 'private/signing/local.txt', 'apps/phone/src/main/assets/debug.json',
                     'apps/phone/src/main/java/org/shengjing/phone/../local.java',
                     'apps/phone/src/connected/AndroidManifest.xml', 'relay/campus.py',
                     'apps/phone/src/main/res/xml/../local.xml','evaluation/raw-user-data.json'):
            self.assertFalse(export.allowed(name, export.BASE))

    def test_no_implicit_gathering_or_overwriting(self):
        with self.assertRaises(ValueError):
            export.build_sources(set())
        with self.assertRaises(FileExistsError):
            export.export(Path(__file__).parent, Path('not-a-model'))
        with self.assertRaises(ValueError):
            export.transform('apps/phone/src/main/AndroidManifest.xml', b'android.permission.INTERNET')
        for text in ('sample.edu.cn', 'sj_w_', 'WHU', 'sk-'+'b'*32, 'someone'+'@'+'test.invalid'):
            with self.assertRaises(ValueError):
                export.scan('example.txt', text.encode())

    def test_anonymization_keeps_malformed_prefix_tests_meaningful(self):
        _, data = export.transform('apps/phone/src/test/java/org/shengjing/phone/PlanWireTest.java',
                                   b'CAMPUS="sj_w_"\nCAMPUS.replace("sj_w","sj_W")')
        self.assertEqual(data,b'OPTIONAL="sj_p_"\nOPTIONAL.replace("sj_p","sj_P")')

    def test_inventory_is_offline_anonymous_and_preserves_public_credits(self):
        root = export.ROOT
        tracked = set(export.BASE)
        for name in ('apps/phone/src','agent/engine/src','evaluation'):
            for p in (root/name).rglob('*'):
                if p.is_file():
                    tracked.add(p.relative_to(root).as_posix())
        files = export.build_sources(tracked)
        self.assertIn('apps/phone/src/main/java/org/shengjing/jury/PlanProvider.java',files)
        self.assertIn('README.md',files)
        self.assertIn('evaluation/room-training.json',files)
        self.assertNotIn('relay/server.py',files)
        self.assertNotIn('evaluation/fs32-sources.json',files)
        self.assertNotIn('watchProbe',files['settings.gradle'].decode())
        self.assertNotIn("'CLOUD_PLANS', 'true'",files['apps/phone/build.gradle'].decode())
        self.assertIn(b'Apache License',files[export.ASSETS+'LiteRT-LICENSE.txt'])
        for name in files:
            if name.startswith('agent/engine/'):
                self.assertEqual(files[name],(root/name).read_bytes().replace(b'\r\n',b'\n'))


class ContrastTests(unittest.TestCase):
    def test_fixed_set_and_nonresponse_in_denominator(self):
        cases, report = review_drafts.load()
        self.assertEqual(cases,planner_gain.cases())
        self.assertEqual(len(cases),7)
        answers = [(row['status'],row['proposed'],row['request_ms']) for row in report['results']]
        reviews = [(row['checked'],row['local']) for row in report['results']]
        self.assertEqual(planner_gain.compare(cases,answers,reviews,live=True),report)
        self.assertEqual(report['metrics']['attempted'],7)
        self.assertEqual(report['metrics']['limited'],1)
        self.assertEqual(report['metrics']['clarification_returned'],0)

    def test_no_hidden_retry_or_fallthrough(self):
        items=planner_gain.cases()
        with patch.object(planner_gain.bench,'live_request') as fetch:
            fetch.return_value=(429,{})
            rows=planner_gain.query(items,1,'unused',request=fetch,
                                    pause=lambda _: self.fail('never retry a rate limit'))
            fetch.assert_called_once()
            self.assertEqual(rows[0][0],'HTTP_429')
            self.assertEqual([s for s,_,_ in rows[1:]],['NOT_SENT']*6)
            result=planner_gain.compare(items,rows,[('', '')]*7,live=True)['metrics']
            self.assertEqual(result['checked_exact'],0)
            self.assertEqual(result['plan_cases'],6)
            self.assertEqual(result['attempted'],1)
            self.assertEqual(result['not_sent'],6)
        with self.assertRaises(ValueError):
            planner_gain.query(items,1,'unused',request=lambda *_:(200,{'source':'deepseek'}))

    def test_freeze_has_unique_licensed_sources(self):
        rows=fs32_replay.manifest()
        self.assertEqual(len(rows),27)
        self.assertEqual(len({r['sha256'] for r in rows}),27)
        self.assertEqual(sum(1 for r in rows if r['label']=='alarm'),8)

    def test_invalid_timestamps_and_split_are_rejected(self):
        row=dict(id='realdesed-000001',role='holdout',subgroup='door',label='doorbell',
                 group='realdesed-000001',author='RealDESED (CC0)',license='CC0-1.0',
                 intervals_ms=[[15,507]])
        time30_fetch.validate_home32(row,'home32-holdout')
        for change in (dict(role='development'),dict(intervals_ms=[[15,15]]),
                       dict(intervals_ms=[[True,20]]),dict(label='alarm'),dict(group='other')):
            with self.assertRaises(ValueError):
                time30_fetch.validate_home32(dict(row,**change),'home32-holdout')
