import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.FileInputStream;
import java.util.Arrays;
import org.shengjing.core.*;

/** Frozen Beta 7, a standalone two-class CNN, and a conservative union.
 * All three receive the same time axis and the same notification policy.
 * This offline experiment does not replace the shipping phone engine. */
public final class ChimeReplay {
    private static void read(DataInputStream in, float[] a) throws java.io.IOException {
        for (int i=0; i<a.length; i++) a[i] = in.readFloat();
    }

    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(new BufferedInputStream(System.in, 65536));
        var logits = new DataInputStream(new BufferedInputStream(new FileInputStream(args[0]),65536));
        float bellThreshold = Float.parseFloat(args[1]), clockThreshold = Float.parseFloat(args[2]);
        var advisor = RingAdvisor.room(RingAdvisor.labels());
        KnockImpacts impacts = new KnockImpacts();
        float[] window = new float[15600], raw = new float[6], embedding = new float[1024];
        float[] cues = new float[RingAdvisor.labels().length];
        while (true) {
            int count = input.readInt();
            if (count != logits.readInt()) throw new IllegalArgumentException("Misaligned tracks");
            if (count == -1) {
                if (logits.read()!=-1 || input.read()!=-1) throw new IllegalArgumentException("Extra tracks");
                return;
            }
            float[] pcm = new float[count];
            read(input,pcm);
            var before = new RingReplay.Run();
            var direct = new RingReplay.Run();
            var together = new RingReplay.Run();
            advisor.reset();
            // Use elapsed time and prior scores only. No clip labels or future frames.
            int bellStreak=0, clockStreak=0;
            int lastBell=-10000, lastClock=-10000;
            for (int end=16000; end<=count; end+=4000) {
                int now=end/16;
                System.arraycopy(pcm,end-window.length,window,0,window.length);
                read(input,raw); read(input,embedding); read(input,cues);
                float bell=logits.readFloat(), clock=logits.readFloat();
                if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5]
                        || !Float.isFinite(bell) || !Float.isFinite(clock))
                    throw new IllegalArgumentException("Invalid scores");
                boolean pair = impacts.matches(window,raw[0],raw[3],raw[4]);
                float[] scores = Arrays.copyOf(raw,3);
                AcousticModel.enhance(scores,embedding);
                var advice = advisor.observe(window,cues,embedding,now);
                before.step(now,scores.clone(),pair,raw[5],advice);
                boolean hitBell=bell>=bellThreshold && clock<clockThreshold;
                boolean hitClock=clock>=clockThreshold && bell<bellThreshold;
                direct.step(now,new float[]{0,hitBell?.6f:0,hitClock?.6f:0},false,0,RingAdvisor.Advice.NONE);
                bellStreak=hitBell ? bellStreak+1 : 0;
                clockStreak=hitClock ? clockStreak+1 : 0;
                if (advice.supportsBell() || scores[1]>=.18f || raw[5]>=.18f) lastBell=now;
                if (advice==RingAdvisor.Advice.ROOM_CLOCK || advice==RingAdvisor.Advice.CONFLICT ||
                        scores[2]>=.2f) lastClock=now;
                if (advice==RingAdvisor.Advice.NONE && now-Math.max(lastBell,lastClock)>5000 &&
                        scores[0]<Policy.ENHANCED_THRESHOLD) {
                    // Require two agreeing windows and an independent sound cue.
                    if (bellStreak>=2 && (Math.max(raw[1],raw[5])>=.015f || cues[20]>=.4f) &&
                            cues[8]<.2f && cues[9]<.2f && cues[18]<.2f && cues[19]<.5f &&
                            cues[23]<.2f && clock<0) {
                        scores[1]=Policy.THRESHOLD;
                        lastBell=now;
                    } else if (clockStreak>=2 && raw[2]>=.05f && cues[8]>=.1f &&
                            cues[9]<.2f && cues[11]<.2f && cues[23]<.2f && bell<0) {
                        scores[2]=Policy.ENHANCED_THRESHOLD;
                        lastClock=now;
                    }
                }
                together.step(now,scores,pair,raw[5],advice);
            }
            System.out.println("["+before.actions+","+direct.actions+","+together.actions+"]");
        }
    }
}
