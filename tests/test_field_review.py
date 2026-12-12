import json
from pathlib import Path
import tempfile
import unittest

from evaluation.field_review import SOUNDS, render, write_report


class FieldReviewTests(unittest.TestCase):
    def setUp(self):
        self.phone = dict(schema='shengjing.phone.v1', round='aaaabbcc', duration_s=45,
                          simulated_excluded=0, scene_at_start='居家', enhanced_at_start=False, phone=[])
        self.observer = dict(schema='shengjing.observer.v1', round='aaaabbcc', complete=True,
                             observed_s=46, truth=[], wrist=[])

    def test_uncertain_ring_does_not_score_as_correct_alarm(self):
        self.phone['phone']=[dict(n=1,label='uncertain_ring',at_s=2,delivery='requested')]
        self.observer['truth']=[dict(label='alarm',onset_s=1,offset_s=3)]
        page=render(self.phone,self.observer)
        self.assertIn('有 1 条待确认提醒',page)

    def test_old_files_and_empty_observations(self):
        page = render(self.phone, self.observer, practice=True)
        for text in ('合成演练', '旧版', '无样本', '样本为 0 次', '未采集独立'):
            self.assertIn(text, page)
        self.assertNotIn('按来访者计数', page)

    def test_config_changes_and_optional_tasks(self):
        self.phone.update(configuration_changed=True, configuration_at_start=dict(
            scene='study', enhanced=True, paused=False, enabled=dict.fromkeys(SOUNDS, True),
            cooldown_s=dict(knock=60, alarm=15, doorbell=15)))
        self.observer.update(truth=[dict(label='knock', onset_s=1, offset_s=2)],
                             visit_bouts=[dict(role='arrival', onset_s=1, offset_s=2)],
                             wearer_responses=[dict(truth_n=1, response='unknown')])
        page = render(self.phone, self.observer)
        for text in ('现场观察 · 单场结果', '中途改动', '学习场景', '60 秒', '未获命中证据', '完整观察 0 项'):
            self.assertIn(text, page)
        self.phone['configuration_at_start']['temporal'] = True
        self.assertIn('多窗口识别开启', render(self.phone, self.observer))
        self.phone['configuration_at_start']['enabled']['alarm'] = 'invalid'
        with self.assertRaises(ValueError):
            render(self.phone, self.observer)

    def test_companion_evidence_distinguishes_receipt_from_reinforcement(self):
        self.phone.update(companion_received=6, companion_reinforced=1)
        self.assertIn('收到有效分数 6 个窗口，其中提高声音分数 1 个窗口', render(self.phone, self.observer))
        for bad in (-1, 7, True, None):
            self.phone.update(companion_reinforced=bad)
            with self.assertRaises(ValueError):
                render(self.phone, self.observer)

    def test_invalid_pair_preserves_existing_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            a,b,out = (folder/name for name in ('a.json','b.json','report.html'))
            a.write_text(json.dumps(self.phone), encoding='utf-8')
            b.write_text(json.dumps(self.observer), encoding='utf-8')
            write_report(a,b,out)
            previous = out.read_bytes()
            self.observer['round'] = 'aaaa0000'
            b.write_text(json.dumps(self.observer), encoding='utf-8')
            with self.assertRaises(ValueError):
                write_report(a,b,out)
            self.assertEqual(out.read_bytes(),previous)
