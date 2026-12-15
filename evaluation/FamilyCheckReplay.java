package org.shengjing.phone;

import android.content.SharedPreferences;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import org.shengjing.core.AcousticModel;
import org.shengjing.core.HomeSounds;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.RingAdvisor;

/**
 * Drive the actual capture/review/save state machine with three lessons, an
 * unused clean ring and one separate clock. No previously learned sounds.
 * The in-memory preference adapter is the only Android dependency.
 */
public final class FamilyCheckReplay {
    private static final class Memory implements SharedPreferences, SharedPreferences.Editor {
        private String value;
        public boolean contains(String key) { return value != null; }
        public String getString(String key, String fallback) { return value == null ? fallback : value; }
        public Editor edit() { return this; }
        public Editor remove(String key) { value = null; return this; }
        public Editor putString(String key, String val) { value = val; return this; }
        public void apply() {}
    }

    private record Frame(int ms, int[] pitches, float[] scores, RingAdvisor.Advice advice, boolean clock) {}
    private final DataInputStream input = new DataInputStream(new BufferedInputStream(System.in,65536));
    private void read(float[] values) throws IOException {
        for (int i=0; i<values.length; i++) {
            values[i] = input.readFloat();
            if (!Float.isFinite(values[i])) throw new IOException("Non-finite feature");
        }
    }

    private Frame[] capture(int seconds) throws IOException {
        int n = input.readInt();
        if (n != seconds * 16000) throw new IOException("Unexpected capture length");
        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        KnockImpacts impacts = new KnockImpacts();
        float[] pcm = new float[n], window = new float[15600];
        read(pcm);
        float[] raw = new float[6], embedding = new float[HomeSounds.SIZE];
        float[] cues = new float[RingAdvisor.labels().length];
        Frame[] frames = new Frame[seconds*4-3];
        for (int end=16000; end<=n; end+=4000) {
            read(raw);
            read(embedding);
            read(cues);
            if (raw[1]!=cues[0] || raw[2]!=cues[7] || raw[5]!=cues[1]) throw new IOException("Score order");
            System.arraycopy(pcm,end-window.length,window,0,window.length);
            float[] scores = Arrays.copyOf(raw,3);
            AcousticModel.enhance(scores,embedding);
            boolean knock = impacts.matches(window,raw[0],raw[3],raw[4],
                    raw[0]>0 ? AcousticModel.knockConfidence(embedding) : 0);
            var advice = advisor.recover(advisor.review(advisor.observe(window,cues,embedding,end/16)),
                    knock || raw[0]!=0);
            frames[end/4000-4] = new Frame(end/16,advisor.pitches().clone(),scores,advice,raw[2]>=.4f);
        }
        return frames;
    }

    private static void feed(PersonalMelody draft, long at, Frame[] frames) {
        for (Frame frame : frames)
            draft.observe(at+frame.ms,frame.pitches,frame.scores,frame.advice,false,frame.clock);
        if (draft.capturing()) throw new IllegalStateException("Incomplete capture");
    }

    private static String check(Frame[][] bell, Frame[] clock) {
        Memory memory = new Memory();
        PersonalMelody draft = new PersonalMelody(memory);
        for (int n=0; n<3; n++) {
            if (!draft.begin(n*5000L,false)) throw new IllegalStateException("Lesson rejected");
            feed(draft,n*5000L,bell[n]);
            if (draft.count()!=n+1) return "rejected_capture";
        }
        if (!draft.ready()) return "no_candidate";
        if (!draft.needsRoomCheck()) {
            if (!draft.canSave()) return "unexpected_lock";
            draft.save(15000);
            return saved("standard",draft,memory);
        }
        if (draft.canSave() || !draft.begin(15000,true)) throw new IllegalStateException("Missing review");
        feed(draft,15000,bell[3]);
        if (draft.canSave() || !draft.beginAlarm(20000)) throw new IllegalStateException("Missing clock check");
        feed(draft,20000,clock);
        boolean visual = draft.confirmable();
        if (visual && (draft.canSave() || !draft.confirmClockOnScreen(28500)))
            throw new IllegalStateException("Visual confirmation bypassed");
        if (!draft.previewChecksPassed()) return visual || Arrays.stream(clock).anyMatch(Frame::clock) ?
                "review_blocked" : "clock_unconfirmed";
        if (draft.canSave()) throw new IllegalStateException("Preview could overwrite the current profile");
        draft.save(29000);
        if (draft.has() || memory.value != null) throw new IllegalStateException("Preview persisted");
        return visual ? "preview_simulated_confirmation" : "preview_verified";
    }

    private static String saved(String verdict, PersonalMelody draft, Memory memory) {
        if (!draft.has() || !new PersonalMelody(memory).has()) throw new IllegalStateException("Not persisted");
        return verdict + "\t" + memory.value;
    }

    private void run(int homes, int clocks) throws IOException {
        Frame[][][] samples = new Frame[homes][4][];
        for (int i=0; i<homes; i++)
            for (int j=0; j<4; j++) samples[i][j] = capture(4);
        for (int i=0; i<clocks; i++) {
            Frame[] clock = capture(8);
            for (int j=0; j<homes; j++) System.out.println(check(samples[j],clock));
        }
        if (input.readInt()!=-1 || input.read()!=-1) throw new IOException("Unexpected extra input");
    }

    public static void main(String[] args) throws IOException {
        new FamilyCheckReplay().run(Integer.parseInt(args[0]),Integer.parseInt(args[1]));
    }
}
