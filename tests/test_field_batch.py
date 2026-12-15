import base64
import json
from pathlib import Path
import tempfile
import unittest

from evaluation.field_batch import read_batch, render_batch, write_batch
from evaluation.window_review import ROW


class FieldBatchTests(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        self.n = 0

    def record(self, data):
        self.n += 1
        path = self.folder / f'never-display-file-name-{self.n}.json'
        path.write_text(json.dumps(data, ensure_ascii=False), encoding='utf-8-sig')
        return path

    def pair(self, code='bbaacc01', *, version='2.0.0-rc9-assisted', changed=False,
             enhanced=True, draft=False, delay=2):
        settings = dict(scene='home', enhanced=enhanced, paused=False, temporal=True,
                        cooldown_s=dict(knock=15, alarm=15, doorbell=15),
                        enabled=dict(knock=True, alarm=True, doorbell=True))
        phone = dict(round=code, schema='shengjing.phone.v1', simulated_excluded=0,
                     app_version=version, duration_s=30, configuration_at_start=settings,
                     configuration_changed=changed, phone=[
                         dict(n=1, label='alarm', at_s=2.5, delivery='requested'),
                         dict(n=2, label='uncertain_ring', at_s=10, delivery='blocked')])
        observer = dict(round=code, schema='shengjing.observer.v1', complete=not draft,
                        observed_s=31, truth=[dict(label='alarm', onset_s=2, offset_s=3)],
                        wrist=[dict(n=1, wrist='seen', wrist_s=2 + delay)])
        return phone, observer

    def files(self, *rows):
        return [self.record(row) for row in rows]

    def test_permutation_and_pooled_delay_do_not_depend_on_names(self):
        paths = self.files(*self.pair(delay=1), *self.pair('bbaacc02', delay=5),
                           *self.pair('bbaacc03', delay=3))
        batch = read_batch(paths, practice=True)
        self.assertEqual(batch.accepted, 3)
        self.assertEqual(len(batch.groups), 1)
        page = render_batch(batch)
        self.assertEqual(page, render_batch(read_batch(reversed(paths), practice=True)))
        self.assertIn('合成演练 · 不计入现场数据', page)
        self.assertIn('P50 为 3.00 秒，P95 为 5.00 秒', page)
        self.assertIn('待确认铃声共 3 次', page)
        self.assertIn('手机已请求 3 次，受阻 3 次', page)
        for word in ('never-display', 'bbaacc', 'wrist_s', '<script', 'http://', 'https://'):
            self.assertNotIn(word, page)

    def test_configuration_version_groups_and_exclusions(self):
        paths = self.files(*self.pair(), *self.pair('bbaacc02', enhanced=False),
                           *self.pair('bbaacc03', version='2.0.0-rc8'),
                           *self.pair('bbaacc04', changed=True),
                           *self.pair('bbaacc05', version=''))
        batch = read_batch(paths, practice=False)
        self.assertEqual(batch.accepted, 3)
        self.assertEqual(len(batch.groups), 3)
        self.assertEqual(batch.rejected_rounds, {'中途调整过配置': 1, '缺少应用版本': 1})
        self.assertEqual(render_batch(batch).count('距 30 次还差'), 3)

    def test_duplicates_never_choose_a_favourable_record(self):
        phone, obs = self.pair()
        paths = self.files(phone, obs, dict(obs, wrist=[dict(n=1, wrist='missed')]))
        batch = read_batch(paths, practice=True)
        self.assertEqual(batch.accepted, 0)
        self.assertIn('暂无可比较场次', render_batch(batch))
        self.assertIn('同编号', batch.issues[0])
        paths = self.files(phone, obs, phone)
        self.assertEqual(read_batch(paths, practice=True).accepted, 0)

    def test_draft_is_not_a_second_completed_record(self):
        a, b = self.pair()
        c, d = self.pair('bbaacc02', draft=True)
        _, orphan = self.pair('bbaacc03')
        batch = read_batch(self.files(a, dict(b, complete=False), b, c, d, orphan), practice=True)
        self.assertEqual(batch.accepted, 1)
        self.assertEqual(batch.rejected_files['未完成的观察草稿'], 2)
        self.assertEqual(batch.rejected_rounds, {'缺完整观察文件': 1, '缺手机文件': 1})

    def test_bad_data_does_not_expose_source_or_erase_good_pairs(self):
        phone, obs = self.pair('bbaacc02')
        paths = self.files(*self.pair(version='<private-release-info>'), phone,
                           dict(obs, observed_s=1), [], {'extra': 'private-input'})
        repeated = self.folder / 'duplicate.json'
        repeated.write_text('{"round":"aabbccdd","round":"aabbccaa"}', encoding='utf-8')
        batch = read_batch(paths + [repeated, self.folder/'missing.json'], practice=True)
        self.assertEqual(batch.accepted, 1)
        self.assertEqual(sum(batch.rejected_files.values()), 4)
        self.assertEqual(sum(batch.rejected_rounds.values()), 1)
        page = render_batch(batch)
        self.assertNotIn('private', page)
        self.assertNotIn('bbaacc02', page)
        self.assertIn('已隐藏标识', page)
        self.assertIn('非场次文件或无法读取', page)

    def test_unknown_is_not_a_miss_and_empty_time_is_not_zero(self):
        phone, obs = self.pair()
        obs['wrist'] = [dict(n=1, wrist='unknown')]
        page = render_batch(read_batch(self.files(phone, obs), practice=False))
        self.assertIn('腕上看到 0 次，确定未看到 0 次，未知 1 次', page)
        self.assertIn('还没有可配对的腕上时刻', page)
        self.assertNotIn('P95 为 0.00', page)
        self.assertIn('无有效时长', page)

    def test_no_background_credit_without_windows_or_overwriting(self):
        phone, observer = self.pair()
        phone.update(duration_s=120, phone=[])
        observer.update(observed_s=122, truth=[], wrist=[])
        batch = read_batch(self.files(phone, observer), practice=True)
        out = self.folder/'summary.html'
        write_batch(batch, out)
        self.assertIn('整场观察共 2.00 分钟', out.read_text(encoding='utf8'))
        self.assertIn('有效时长为 0.00 分钟', out.read_text(encoding='utf8'))
        with self.assertRaises(FileExistsError):
            write_batch(batch, out)
        with self.assertRaises(ValueError):
            write_batch(batch, out.with_suffix('.json'))

    def test_background_duration_only_credits_continuous_three_class_intervals(self):
        def capture(code, truncated=False, gap=False):
            phone, notes = self.pair(code)
            rows = b''.join(ROW.pack(t, 1, 1, 1, 1, 1, 1)
                            for t in range(1000, 1860001, 250)
                            if not gap or not 15000 <= t < 19000)
            phone.update(duration_s=1860, phone=[], windows={
                'format': 'target-windows-v1', 'truncated': truncated,
                'data': base64.b64encode(rows).decode('ascii')})
            notes.update(observed_s=1861, wrist=[], truth=[])
            return self.files(phone, notes)
        paths = []
        for i in range(4):
            paths += capture(f'cc00aa0{i}')
        paths += capture('cc00aa04', truncated=True)
        paths += capture('cc00aa05', gap=True)
        page = render_batch(read_batch(paths, practice=True))
        self.assertIn('整场观察共 186.00 分钟', page)
        self.assertIn('有效时长为 123.93 分钟', page)
        self.assertIn('另有 2 个背景场次缺少连续证据', page)


if __name__ == '__main__':
    unittest.main()
