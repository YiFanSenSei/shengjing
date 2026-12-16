"""Synthetic PCM and cached scores, no model or recordings required."""
import json
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest


HERE = Path(__file__).resolve().parent
CORE = HERE.parent / 'agent/engine/src/main/java/org/shengjing/core'


def stream(*clips):
    """Each clip specifies nonzero sample positions and one doorbell score per hop."""
    data, context = bytearray(), bytearray()
    for positions, bells in clips:
        n = 16000 + 4000 * (len(bells) - 1)
        pcm = bytearray(n * 4)
        for pos in positions:
            struct.pack_into('>f', pcm, 4 * pos, -1 / 32768)
        data.extend(struct.pack('>i', n))
        data.extend(pcm)
        for bell in bells:
            data.extend(struct.pack('>6f', 0, bell, 0, 0, 0, 0))
            data.extend(bytes(1024 * 4))
            data.extend(struct.pack('>f', bell) + bytes(31 * 4))
            scene = bytearray(521)
            scene[349] = int(bell * 256)
            context.extend(scene)
    data.extend(struct.pack('>i', -1))
    return data, context


class ZeroReplayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        folder = tempfile.TemporaryDirectory()
        cls.addClassCleanup(folder.cleanup)
        cls.work = Path(folder.name)
        subprocess.run(['javac', '-encoding', 'utf8', '-d', cls.work, *CORE.glob('*.java'),
                        HERE / 'ResidenceReplay.java', HERE / 'AcousticReplay13.java'], check=True)

    def replay(self, arm, data, context, *, skip, mode='normal', panel='full'):
        cmd = ['java', '-cp', self.work, 'AcousticReplay13', arm, mode, panel]
        if arm == 'rc14':
            path = self.work / 'scene.bin'
            path.write_bytes(context)
            cmd.append(path)
        if skip:
            cmd.append('--skip-zero')
        lines = subprocess.check_output(cmd, input=data, stderr=subprocess.PIPE).splitlines()
        return [json.loads(line) for line in lines]

    def test_skip_keeps_alignment_clock_and_exact_window_boundaries(self):
        # A deliberately high synthetic score on silence distinguishes the two modes.
        clips = stream(([], [.75]), ([399, 19999], [.875, .75]), ([400], [.75]))
        first = [['doorbell', False, 1000]]
        later = [['doorbell', False, 1250]]
        for arm in ('rc13', 'rc14'):
            with self.subTest(arm=arm):
                self.assertEqual(self.replay(arm, *clips, skip=False), [first, first, first])
                self.assertEqual(self.replay(arm, *clips, skip=True), [[], later, first])

    def test_blank_gap_keeps_notification_history_and_breaks_weak_sequence(self):
        # Only the middle window is blank. A continuing bell must not alert twice.
        clips = stream(([400, 23999], [.75, 0, .75]), ([400, 23999], [.25, .25, .25]))
        for arm in ('rc13', 'rc14'):
            with self.subTest(arm=arm):
                self.assertEqual(self.replay(arm, *clips, skip=True, mode='visit', panel='home32'),
                                 [[['doorbell', False, 1000]], []])

    def test_skipped_frame_still_validates_scene(self):
        data, context = stream(([], [.75]))
        context[349] = 0
        with self.assertRaises(subprocess.CalledProcessError) as error:
            self.replay('rc14', data, context, skip=True)
        self.assertIn(b'Misaligned context', error.exception.stderr)


if __name__ == '__main__':
    unittest.main()
