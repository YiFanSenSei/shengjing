import io
import unittest
import numpy as np
from scipy.io import wavfile
from audio_baseline import mix_at_snr, read_audio, summarize, noise_subset
from knock_visit_replay import RATE, ROUND_S, render_round
from doorbell_transfer import FEATURES, evaluate

class BaselineTests(unittest.TestCase):
    def test_heldout_errors_do_not_retune_the_doorbell_candidate(self):
        def clip(split,positive,ding):
            x=np.zeros((1,len(FEATURES)),dtype=np.float32)
            x[0,1]=ding
            return split,'clean',positive,x,'Doorbell' if positive else 'Clock'
        bags=[clip(part,y,s) for part in ('train','val','eval') for y,s in [(True,.8),(False,0)]]
        first=evaluate(bags)
        second=evaluate(bags+[clip('eval',False,.95)])
        self.assertEqual(first['selected'],second['selected'])
        self.assertTrue(first['passes_delivery_gate'])
        self.assertFalse(second['passes_delivery_gate'])

    def test_visit_controls_preserve_the_same_gain_even_when_mix_would_clip(self):
        signal = np.ones(160, dtype=np.float32)
        sources = {key:[(str(n), signal) for n in range(8)]
                   for key in ('door_wood_knock', 'keyboard_typing', 'mouse_click')}
        background = np.ones(ROUND_S*RATE, dtype=np.float32)
        tracks, bouts = render_round(background, sources, 0)
        self.assertEqual(len(bouts), 6)
        self.assertAlmostEqual(float(tracks['mixed'].max()), .999, places=5)
        np.testing.assert_allclose(tracks['mixed'], tracks['inserts_only']+tracks['background_only'], atol=1e-6)
        sample = 5*RATE
        self.assertAlmostEqual(tracks['inserts_only'][sample] / tracks['background_only'][sample],
                               10**.5, places=5)
        self.assertEqual(tracks['inserts_only'][0], 0)

    def test_pcm_scaling_and_resampling(self):
        buf=io.BytesIO();wavfile.write(buf,32000,np.full(32000,16384,dtype=np.int16))
        x=read_audio(buf.getvalue())
        self.assertEqual(len(x),16000)
        self.assertAlmostEqual(float(np.mean(x[100:-100])),.5,places=3)

    def test_snr_and_common_gain(self):
        signal=np.array([.9,-.9,.9,-.9],dtype=np.float32)
        noise=np.array([.7,.7,-.7,-.7],dtype=np.float32)
        for snr in [20,10,0]:
            mixed,gain=mix_at_snr(signal,noise,snr)
            added=mixed*gain-signal
            measured=10*np.log10(np.mean(signal**2)/np.mean(added**2))
            self.assertAlmostEqual(float(measured),snr,places=4)
            self.assertLessEqual(np.max(np.abs(mixed)),1.)

    def test_zero_noise_rejected(self):
        with self.assertRaises(ValueError):mix_at_snr(np.ones(4),np.zeros(4),10)

    def test_missing_doorbell_positive_not_zero_recall(self):
        rows=[{'category':'door_wood_knock','scores':{'Knock':.6,'Alarm clock':.2,'Doorbell':.7}},
              {'category':'dog','scores':{'Knock':.7,'Alarm clock':.1,'Doorbell':.1}}]
        report=summarize(rows)['classes']
        self.assertEqual(report['Knock']['hits'],1)
        self.assertEqual(report['Knock']['label_negative_alerts'],1)
        self.assertIsNone(report['Doorbell']['clip_recall'])

    def test_subset_uses_fold_five_and_all_positives(self):
        rows=[{'filename':str(i),'fold':f,'category':c} for i,(f,c) in enumerate(
            [(1,'door_wood_knock'),(5,'door_wood_knock'),(5,'door_wood_knock'),(5,'dog'),(5,'dog')])]
        chosen=noise_subset(rows)
        self.assertEqual(len(chosen),3)
        self.assertTrue(all(r['fold']==5 for r in chosen))

if __name__=='__main__':unittest.main()
