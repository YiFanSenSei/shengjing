package org.shengjing.core;

import java.util.Arrays;
import org.shengjing.core.Policy.Kind;
import org.shengjing.core.RingAdvisor.Advice;

/** Explicitly exercise the stream, including lookup order, reset and clock protection. */
public final class RingAdvisorTest {
    private static int checks;
    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private static float[] bellVector() {
        float[] values = new float[AcousticModel.DIMENSIONS];
        values[667] = 40;
        return values;
    }

    private static float[] signal(int start, int first, int second) {
        float[] pcm = new float[15600];
        for (int i=0; i<pcm.length; i++) {
            int sample = start+i;
            int frequency = sample<8000 ? first : second;
            pcm[i]=(float)(.4*Math.sin(sample*frequency*Math.PI/8000));
        }
        return pcm;
    }

    private static void set(float[] raw, String label, float value) {
        raw[Arrays.asList(RingAdvisor.labels()).indexOf(label)] = value;
    }

    private static void resonantStrikeTests() {
        float[] hints = new float[RingAdvisor.labels().length];
        set(hints,"Doorbell",.10f);
        set(hints,"Ding-dong",.12f);
        set(hints,"Ding",.6f);
        set(hints,"Mallet percussion",.6f);
        set(hints,"Bicycle bell",.55f);
        float[] tone = signal(0,1800,1800), v = bellVector();
        RingAdvisor baseline = new RingAdvisor(RingAdvisor.labels());
        RingAdvisor advisor = new RingAdvisor(RingAdvisor.labels(), true);
        for (int i=0; i<7; i++) {
            check(baseline.observe(tone,hints,v,250L*i)==Advice.NONE,"replay the original contour path");
            check(advisor.observe(tone,hints,v,250L*i)==(i==3 ? Advice.MECHANICAL : Advice.NONE),
                    "four hints, then a single promotion");
        }
        for (String label : new String[]{"Alarm clock","Alarm","Telephone","Ringtone","Beep, bleep",
                "Telephone bell ringing","Church bell","Wind chime","Clock","Speech"}) {
            advisor.reset();
            set(hints,label,.3f);
            advisor.observe(tone,hints,v,0);
            set(hints,label,0);
            for (int i=1;i<9;i++)
                check(!advisor.observe(tone,hints,v,250L*i).supportsBell(),"retain veto: "+label);
        }
        advisor.reset();
        set(hints,"Alarm clock",.5f);
        advisor.observe(tone,hints,v,0);
        set(hints,"Alarm clock",0);
        for (int i=1; i<=20; i++)
            check(!advisor.observe(tone,hints,v,250L*i).supportsBell(),"respect pending clock conflict");
        check(advisor.observe(tone,hints,v,5250)==Advice.MECHANICAL,"clock guard expires");
        advisor.reset();
        for (int i=0; i<3; i++) advisor.observe(tone,hints,v,250L*i);
        check(advisor.observe(tone,hints,v,1500)==Advice.NONE,"do not bridge capture interruption");
        set(hints,"Bicycle bell",0);
        set(hints,"Clang",.6f);
        set(hints,"Cowbell",.5f);
        advisor.reset();
        for (int i=0; i<5; i++)
            check(advisor.observe(tone,hints,v,250L*i)==(i==4 ? Advice.MECHANICAL : Advice.NONE),
                    "five hints for mixed metallic attacks");
        advisor.reset();
        set(hints,"Doorbell",0);
        set(hints,"Ding-dong",0);
        for (int i=0; i<12; i++)
            check(advisor.observe(tone,hints,v,250L*i)==Advice.NONE,"metal alone cannot trigger a bell");
    }

    private static void widebandTests() {
        RingAdvisor advisor = RingAdvisor.wideband(RingAdvisor.labels());
        float[] cues = new float[RingAdvisor.labels().length];
        float[] v = bellVector();
        set(cues,"Doorbell",.10f);
        set(cues,"Ding-dong",.12f);
        set(cues,"Ding",.6f);
        set(cues,"Mallet percussion",.6f);
        set(cues,"Bicycle bell",.55f);
        float[] first = signal(0,2700,2100), second = signal(4000,2700,2100);
        RingAdvisor baseline = new RingAdvisor(RingAdvisor.labels(),false);
        baseline.observe(first,cues,v,0);
        check(baseline.observe(second,cues,v,250)==Advice.NONE,"baseline excludes high partials");
        check(advisor.observe(first,cues,v,0)==Advice.NONE,"one window is insufficient");
        check(advisor.observe(second,cues,v,250)==Advice.TWO_NOTES,"falling upper partials");
        check(advisor.observe(second,cues,v,500)==Advice.NONE,"one alert per strike");
        for (String label : new String[]{"Alarm clock","Alarm","Telephone","Telephone bell ringing",
                "Ringtone","Beep, bleep","Church bell","Wind chime","Clock","Speech"}) {
            advisor.reset();
            set(cues,label,.3f);
            advisor.observe(first,cues,v,0);
            set(cues,label,0);
            check(advisor.observe(second,cues,v,250)==Advice.NONE,"veto competing sound "+label);
        }
        advisor.reset();
        advisor.observe(first,cues,v,0);
        check(advisor.observe(second,cues,v,1000)==Advice.NONE,"ignore a stale first window");
        advisor.reset();
        float[] steady = signal(0,880,880);
        for (int i=0;i<3;i++)
            check(advisor.observe(steady,cues,v,i*250L)==Advice.NONE,"sustained note needs 1.5 s");
        check(advisor.observe(steady,cues,v,750)==Advice.LONG_CHIME,"sustained tone and repeated hints");
        advisor.reset();
        for (int i=0;i<8;i++)
            check(advisor.observe(signal(0,2700,2700),cues,v,i*250L)==Advice.NONE,
                    "steady high-pitched ringing alone is not a chime");
        advisor.reset();
        set(cues,"Doorbell",0);
        set(cues,"Ding-dong",0);
        advisor.observe(first,cues,v,0);
        check(advisor.observe(second,cues,v,250)==Advice.NONE,"pitch without bell evidence");
    }

    private static void specialistTests() {
        RingAdvisor model = RingAdvisor.specialist(RingAdvisor.labels());
        RingAdvisor previous = RingAdvisor.wideband(RingAdvisor.labels());
        float[] pcm = new float[15600], v = bellVector();
        float[] raw = new float[RingAdvisor.labels().length];
        set(raw,"Doorbell",.10f);
        set(raw,"Ding-dong",.06f);
        for (int i = 0; i < 6; i++) {
            check(previous.observe(pcm,raw,v,i*250L)==Advice.NONE,"unchanged reference");
            check(model.observe(pcm,raw,v,i*250L)==(i==2 ? Advice.SPECIALIST : Advice.NONE),
                    "projection needs three frames and a cooldown");
        }
        float[] scores = {.2f,.1f,.02f};
        check(Advice.SPECIALIST.apply(scores) && scores[0]==.2f && scores[1]==Policy.THRESHOLD &&
                scores[2]==.02f, "only raise the doorbell score");
        check(!Advice.SPECIALIST.apply(scores),"leave a strong score alone");

        for (String competing : new String[]{"Alarm clock", "Telephone", "Music", "Glass",
                "Clock","Beep, bleep","Wind chime","Speech","Ringtone","Glockenspiel"}) {
            model.reset();
            float[] other = raw.clone();
            set(other,competing,.75f);
            for (int i = 0; i < 8; i++) {
                check(!model.observe(pcm,i==0 ? other : raw,v,250L*i).supportsBell(),
                        "ignore a weak bell near " + competing);
            }
        }
        model.reset();
        for (int i = 0; i < 5; i++) {
            check(model.observe(pcm,raw,new float[1024],250L*i)==Advice.NONE,"zero features");
        }
        model.reset();
        model.observe(pcm,raw,v,0);
        model.observe(pcm,raw,v,250);
        check(model.observe(pcm,raw,v,1000)==Advice.NONE,"gap clears projection");
        float[] bad = v.clone();
        bad[50] = Float.NaN;
        check(model.observe(pcm,raw,bad,1250)==Advice.NONE,"invalid embedding resets history");
        check(model.observe(pcm,raw,v,1500)==Advice.NONE,"first frame after invalid embedding");
        check(model.observe(pcm,raw,v,1750)==Advice.NONE,"second frame after invalid embedding");
        check(model.observe(pcm,raw,v,2000)==Advice.SPECIALIST,"fresh evidence recovers");
    }

    private static double note(double time, double frequency) {
        return time < 0 ? 0 : .35*Math.sin(2*Math.PI*time*frequency)*Math.exp(-3*time);
    }

    private static void spectralTests() {
        // Python trainer reference. A falling 880/660 Hz pair begins after 1 s.
        double[] reference = {0,.156089,.429058,.662630,.887778,.956497,.958890,.867705,.685540,.685540};
        float[] pair = new float[52000];
        for (int i=0; i<pair.length; i++) {
            double t = i/16000.0;
            pair[i] = (float)(note(t-1,880)+note(t-1.5,660));
        }
        BellSpectrum spectrum = new BellSpectrum();
        ChimeContour stream = new ChimeContour(spectrum);
        RingAdvisor model = RingAdvisor.spectral(RingAdvisor.labels());
        RingAdvisor clock = RingAdvisor.spectral(RingAdvisor.labels());
        RingAdvisor veto = RingAdvisor.spectral(RingAdvisor.labels());
        RingAdvisor unsupported = RingAdvisor.spectral(RingAdvisor.labels());
        float[] vector = bellVector(), raw = new float[RingAdvisor.labels().length];
        set(raw,"Doorbell",.02f);
        float[] mixed = raw.clone();
        set(mixed,"Speech",.6f);
        float[] border = new float[raw.length];
        int alerts = 0;
        for (int i=0; i<reference.length; i++) {
            int end = 16000+i*4000;
            float[] block = Arrays.copyOfRange(pair,end-15600,end);
            stream.observe(block,i*250L);
            check(Math.abs(spectrum.score()-reference[i])<.00002,"spectral parity at "+i+" "+spectrum.score());
            Advice result = model.observe(block,raw,vector,i*250L);
            if (result==Advice.SPECTRUM) alerts++;
            check(!unsupported.observe(block,new float[raw.length],vector,i*250L).supportsBell(),
                    "spectral score alone cannot promote");
            check(!veto.observe(block,mixed,vector,i*250L).supportsBell(),"speech veto");
            if (i==5) set(border,"Alarm clock",.50f);
            if (i==6) set(border,"Beep, bleep",.50f);
            Advice decision = clock.observe(block,border,vector,i*250L);
            check(decision==(i==5 ? Advice.CONFLICT : Advice.NONE),"uncertainty only with weak clock");
        }
        check(alerts==1,"single spectral reinforcement");
        float[] empty = new float[15600];
        stream.observe(empty,4000);
        check(spectrum.score()==0,"gap clears spectrum");
        stream.reset();
        check(spectrum.score()==0,"manual reset clears spectrum");
        float[] scores = {.20f,.01f,.35f};
        check(Advice.SPECTRUM.apply(scores) && scores[0]==.20f && scores[2]==.35f,
                "spectrum only raises doorbell");
    }

    private static void roomTests() {
        RoomEvidence room = new RoomEvidence();
        // Reference scores exported by Python on the same seven synthetic windows.
        float[] e = new float[AcousticModel.DIMENSIONS];
        for (int t = 0; t < 7; t++) {
            for (int i = 0; i < e.length; i++) e[i] = (i+t)%11 == 0 ? (i%23)*(t+1)%180 : 0;
            room.append(e);
        }
        check(Math.abs(room.shortBell + 2.567257) < .00001, "short clean + augmented projection");
        check(Math.abs(room.longBell + 4.619402) < .00001, "long clean + augmented projection");
        check(Math.abs(room.shortClock + 4.290624) < .00001, "clock projection");
        check(Math.abs(room.longClock + 4.864161) < .00001, "clock root projection");
        room.reset();
        for (int i = 0; i < e.length; i++) e[i] = i%11 == 0 ? i%23 : 0;
        room.append(e);
        check(Math.abs(room.shortBell + 3.584474) < .00001 && Math.abs(room.longClock + 4.671145) < .00001,
                "reset must not retain previous room evidence");
        float[] quiet = new float[RingAdvisor.labels().length];
        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        for (int t=0; t<12; t++)
            check(advisor.observe(new float[15600],quiet,new float[1024],t*250L)==Advice.NONE,
                    "silence cannot trigger room heads");
        float[] hints = quiet.clone();
        set(hints,"Bell",.75f);
        set(hints,"Jingle, tinkle",.5f);
        room.shortBell = room.longBell = 2;
        room.shortClock = room.longClock = -2;
        check(room.bell(hints), "both models and hanging bell evidence");
        set(hints,"Telephone",.3f);
        check(!room.bell(hints), "competing phone must veto a hanging bell");
        hints = quiet.clone();
        set(hints,"Alarm clock",.33f);
        set(hints,"Beep, bleep",.6f);
        check(!room.clock(hints), "negative clock models veto a weak beep");
        room.shortBell = room.longBell = -2;
        room.shortClock = room.longClock = 1;
        check(room.clock(hints), "both clock models plus a weak clock and a beep");
        set(hints,"Doorbell",.4f);
        check(!room.clock(hints), "do not label a competing doorbell as a clock");
        check(!Advice.ROOM_CLOCK.supportsBell(), "clock cannot corroborate a doorbell");
        float[] scores = {0,0,.25f};
        check(Advice.ROOM_CLOCK.apply(scores) && scores[2]==Policy.ENHANCED_THRESHOLD && scores[1]==0,
                "raise only weak clock evidence");
        check(!Advice.ROOM_CLOCK.apply(new float[]{0,0,.7f}), "never reduce a clock score");
        check(!Advice.ROOM_CLOCK.apply(new float[]{.9f,0,0}), "do not override a knock");
        check(!Advice.ROOM_CLOCK.apply(new float[]{0,.6f,0}), "do not override a bell");
    }

    private static void genericBellTests() {
        RingAdvisor advisor = RingAdvisor.room(RingAdvisor.labels());
        float[] pcm = new float[15600], e = new float[AcousticModel.DIMENSIONS];
        // Synthetic basis combination supporting both room views and the
        // contrast model. No training audio or recorded profile is needed.
        e[337] = e[924] = 40;
        float[] cues = new float[RingAdvisor.labels().length];
        set(cues, "Bell", .32f);
        set(cues, "Ding", .25f);
        set(cues, "Bicycle bell", .32f);
        set(cues, "Chime", .12f);
        for (int i = 0; i < 5; i++) {
            Advice reviewed = advisor.review(advisor.observe(pcm, cues, e, i * 250L));
            check(reviewed == Advice.NONE, "ordinary detectors still abstain");
            if (i < 4) check(advisor.recover(reviewed, false) == Advice.NONE, "wait for five windows");
        }
        check(advisor.recover(Advice.CONFLICT, false) == Advice.CONFLICT, "preserve conflict");
        check(advisor.recover(Advice.ROOM_CLOCK, false) == Advice.ROOM_CLOCK, "preserve clock");
        check(advisor.recover(Advice.NONE, true) == Advice.NONE, "preserve knock");
        check(advisor.recover(Advice.NONE, false) == Advice.ROOM_BELL, "recover generic bell");
        for (int i = 5; i < 124; i++) {
            Advice reviewed = advisor.review(advisor.observe(pcm, cues, e, i * 250L));
            check(advisor.recover(reviewed, false) == Advice.NONE, "one recovery per cooldown");
        }
        advisor.observe(pcm, cues, e, 31000);
        check(advisor.recover(Advice.NONE, false) == Advice.ROOM_BELL, "cooldown expires");
        advisor.observe(pcm, cues, e, 33000);
        check(advisor.recover(Advice.NONE, false) == Advice.NONE, "do not bridge a capture gap");
        for (String label : new String[]{"Alarm clock", "Alarm", "Telephone", "Bicycle bell",
                "Ringtone", "Beep, bleep", "Telephone bell ringing", "Clang", "Cowbell",
                "Church bell", "Wind chime", "Music", "Clock", "Speech", "Doorbell", "Ding-dong"}) {
            advisor.reset();
            set(cues, label, .80f);
            advisor.observe(pcm, cues, e, 0);
            set(cues, label, 0);
            for (int i = 1; i <= 4; i++) advisor.observe(pcm, cues, e, i * 250L);
            check(advisor.recover(Advice.NONE, false) == Advice.NONE, "remember competing cue " + label);
        }
        advisor.reset();
        for (int i = 0; i < 5; i++) advisor.observe(pcm, cues, new float[e.length], i * 250L);
        check(advisor.recover(Advice.NONE, false) == Advice.NONE, "generic label alone is insufficient");
        advisor.reset();
        set(cues, "Chime", 0);
        for (int i = 0; i < 5; i++) advisor.observe(pcm, cues, e, i * 250L);
        check(advisor.recover(Advice.NONE, false) == Advice.NONE, "also require chime or jingle");
        set(cues, "Jingle, tinkle", .12f);
        advisor.observe(pcm, cues, e, 1250);
        check(advisor.recover(Advice.NONE, false) == Advice.ROOM_BELL, "jingle corroborates a generic bell");
        advisor.reset();
        set(cues, "Bell", 0);
        for (int i = 0; i < 5; i++) advisor.observe(pcm, cues, e, i * 250L);
        check(advisor.recover(Advice.NONE, false) == Advice.NONE, "room scores alone are insufficient");
    }

    private static void temporalVerifierTests() {
        var advisor = RingAdvisor.room(RingAdvisor.labels());
        float[] pcm = new float[15600];
        float[] embedding = new float[AcousticModel.DIMENSIONS];
        for (int i : new int[]{648,343,60,952,820,245}) embedding[i] = 40;
        float[] cues = new float[RingAdvisor.labels().length];
        set(cues, "Doorbell", .06f);
        set(cues, "Ding-dong", .06f);
        set(cues, "Buzzer", .32f);
        for (int i = 0; i < 5; i++) {
            Advice reviewed = advisor.review(advisor.observe(pcm, cues, embedding, i*250L));
            check(advisor.recoverLegacy(reviewed, false) == Advice.NONE, "legacy detector abstains");
            if (i < 4) check(advisor.recoverTemporal(Advice.NONE, false) == Advice.NONE, "no partial context");
        }
        check(advisor.recoverTemporal(Advice.CONFLICT, false) == Advice.CONFLICT, "preserve dispute");
        check(advisor.recoverTemporal(Advice.ROOM_CLOCK, false) == Advice.ROOM_CLOCK, "preserve clock");
        check(advisor.recoverTemporal(Advice.NONE, true) == Advice.NONE, "defer to knock");
        check(advisor.recover(Advice.NONE, false) == Advice.ROOM_BELL, "recover weak cues");
        check(advisor.recover(Advice.NONE, false) == Advice.NONE, "cool down");
        for (int i = 0; i < 5; i++) {
            Advice reviewed = advisor.review(advisor.observe(pcm, cues, embedding, 2000 + i*250L));
            check(advisor.recover(reviewed, false) == (i == 4 ? Advice.ROOM_BELL : Advice.NONE),
                    "gap clears prior scores and cooldown");
        }
        advisor.reset();
        check(advisor.recoverTemporal(Advice.NONE, false) == Advice.NONE, "explicit reset");
        for (String label : new String[]{"Alarm clock", "Ringtone", "Telephone", "Telephone bell ringing",
                "Beep, bleep", "Church bell", "Wind chime", "Music", "Speech"}) {
            float[] competing = cues.clone();
            set(competing, label, .8f);
            double cut = TemporalBell.minimum(competing, 5, .95, 4, 3, -3);
            check(!Double.isFinite(cut), "competing evidence veto " + label);
        }
        var verifier = new TemporalBell();
        RoomEvidence room = new RoomEvidence();
        double[] heads = new double[17];
        float[][] frames = new float[17][cues.length];
        for (int i = 0; i < 5; i++) {
            room.append(embedding);
            frames[i] = cues.clone();
            heads[i] = .70;
        }
        check(verifier.accepts(cues, frames, heads, 5, 5, 5, .70, room, false), "explicit buzzer support");
        for (int k : new int[]{7, 8, 9, 11, 12, 14, 17, 18, 19, 22, 23}) {
            float[] competing = cues.clone();
            competing[k] = .8f;
            check(!verifier.accepts(competing, frames, heads, 5, 5, 5, .70, room, false),
                    "buzzer veto " + RingAdvisor.labels()[k]);
        }
        heads[1] = heads[3] = .49;
        check(!verifier.accepts(cues, frames, heads, 5, 5, 5, .70, room, true),
                "isolated supporting frames cannot combine");
        Arrays.fill(heads, .70);
        float[] musical = cues.clone();
        musical[13] = 0;
        musical[5] = .32f;
        for (int i = 0; i < 5; i++) frames[i] = musical.clone();
        check(!verifier.accepts(musical, frames, heads, 5, 5, 5, .70, room, true),
                "sustained generic chime alone cannot promote");
        float[][] spike = new float[17][cues.length];
        spike[0][13] = .15f;
        spike[3][0] = spike[3][1] = .01f;
        spike[4][0] = spike[4][1] = .06f;
        float[] peak = spike[4].clone();
        peak[13] = .15f;
        check(verifier.logit(spike, 5, 5) > 2, "isolated buzzer appears convincing");
        check(!verifier.accepts(peak, spike, heads, 5, 5, 2, .70, room, false),
                "masking the strongest frame exposes an unsupported buzzer");
        check(spike[0][13] == .15f, "masking must never mutate ring history");
        float[][] ring = new float[17][cues.length];
        for (int i = 0; i < 7; i++) {
            ring[i][i] = (i + 1) * .09f;
            ring[i][20] = (7 - i) * .08f;
        }
        double z = verifier.logit(ring, 7, 7);
        // Python's 2+2+3 means and 5-hop peak with the exported integer weights.
        check(Math.abs(z - (-1.284433059920219)) < 1.e-6, "training and Java inference agree");
        float[][] wrapped = new float[17][cues.length];
        for (int i = 0; i < 7; i++) wrapped[(i + 13) % 17] = ring[i].clone();
        Arrays.fill(wrapped[12], .9f);
        check(z == verifier.logit(wrapped, 3, 17), "exactly seven recent hops across wrap");
        check(z == verifier.logit(ring, 7, 7), "scratch state independent");
        float[] swap = ring[0];
        ring[0] = ring[6];
        ring[6] = swap;
        check(Math.abs(z - verifier.logit(ring, 7, 7)) > .01, "learned score depends on order");
        float[] tube = new float[cues.length];
        set(tube, "Doorbell", .2f);
        set(tube, "Tubular bells", .4f);
        set(tube, "Clock", .15f);
        check(TemporalBell.minimum(tube, 2, .85, 3, -.75, -3) == 1, "tubular needs a margin");
        check(!Double.isFinite(TemporalBell.minimum(tube, 2, .85, 3, -2, -3)),
                "strong opposing room evidence");
        set(tube, "Clang", .3f);
        check(!Double.isFinite(TemporalBell.minimum(tube, 2, .85, 3, -.75, -3)), "metallic nuisance");
    }

    private static void sharedFeatures() {
        RingAdvisor original=RingAdvisor.room(RingAdvisor.labels());
        RingAdvisor shared=RingAdvisor.room(RingAdvisor.labels());
        var random=new java.util.Random(714);
        float[] raw=new float[RingAdvisor.labels().length];
        float[] pcm=signal(0,1600,1000);
        for(int i=0;i<256;i++) {
            float[] vector=new float[AcousticModel.DIMENSIONS];
            if(i%4==1)vector=bellVector();
            else if(i%4!=0)for(int j=0;j<vector.length;j++)vector[j]=random.nextInt(256);
            if(i%31==7)vector[55]=Float.NaN;
            if(i%31==9)vector[42]=256;
            AcousticModel.Projection features=AcousticModel.project(vector);
            double bell=AcousticModel.bellConfidence(vector);
            double knock=AcousticModel.knockConfidence(vector);
            check(Double.compare(features.bell,bell)==0,"identical bell evidence");
            check(Double.compare(features.knock,knock)==0,"identical knock evidence");
            float[] expected={.08f,.11f,(i%5==0 ? .3f : 0f)};
            float[] actual=expected.clone();
            if(knock>=.97)expected[0]=(float)knock;
            if(bell>=.935 && expected[1]>expected[2])expected[1]=(float)bell;
            features.enhance(actual);
            check(Arrays.equals(actual,expected),"identical frame scores");
            set(raw,"Doorbell",i%3==0 ? .15f : 0f);
            set(raw,"Alarm clock",i%5==0 ? .8f : 0f);
            long at=i*250L;
            check(original.observe(pcm,raw,vector,at)==shared.observeProjected(pcm,raw,features,at),
                    "identical temporal evidence");
        }
    }

    public static void main(String[] args) {
        sharedFeatures();
        temporalVerifierTests();
        genericBellTests();
        roomTests();
        spectralTests();
        specialistTests();
        widebandTests();
        resonantStrikeTests();
        RingAdvisor advisor = new RingAdvisor(RingAdvisor.labels());
        float[] cues = new float[RingAdvisor.labels().length];
        float[] v = bellVector();
        set(cues,"Doorbell",.14f);
        set(cues,"Ding-dong",.12f);
        set(cues,"Ding",.7f);
        set(cues,"Glockenspiel",.5f);
        set(cues,"Mallet percussion",.5f);
        check(advisor.observe(signal(0,880,660),cues,v,0)==Advice.NONE,"single weak hint");
        check(advisor.observe(signal(4000,880,660),cues,v,250)==Advice.TWO_NOTES,"two-note cue");
        check(advisor.observe(signal(8000,880,660),cues,v,500)==Advice.NONE,"only one promotion per chime");
        check(advisor.observe(signal(0,880,660),cues,v,1000)==Advice.NONE,"discard stale context");
        set(cues,"Wind chime",.8f);
        check(advisor.observe(signal(4000,880,660),cues,v,1250)==Advice.NONE,"wind chime");
        set(cues,"Wind chime",0);
        for (int i=0; i<15; i++)
            check(advisor.observe(signal(i%2*4000,880,660),cues,v,1500+i*250L)==Advice.NONE,"wind history");
        advisor.reset();
        Arrays.fill(cues,0);
        set(cues,"Doorbell",.08f);
        set(cues,"Ding",.8f);
        set(cues,"Bicycle bell",.6f);
        set(cues,"Telephone",.3f);
        check(advisor.observe(signal(0,3000,3000),cues,v,0)==Advice.NONE,"isolated strike");
        check(advisor.observe(signal(4000,3000,3000),cues,v,250)==Advice.MECHANICAL,"two strikes");
        advisor.reset();
        set(cues,"Clock",.7f);
        advisor.observe(signal(0,3000,3000),cues,v,0);
        check(advisor.observe(signal(4000,3000,3000),cues,v,250)==Advice.NONE,"clock veto");
        advisor.reset();
        Arrays.fill(cues,0);
        set(cues,"Alarm clock",.6f);
        set(cues,"Bicycle bell",.85f);
        set(cues,"Ding",.3f);
        check(advisor.observe(signal(0,3000,3000),cues,v,0)==Advice.CONFLICT,"metallic ring");
        set(cues,"Beep, bleep",.7f);
        check(advisor.observe(signal(4000,3000,3000),cues,v,250)==Advice.NONE,"alarm corroboration");
        check(new RingAdvisor(new String[]{"Doorbell"}).observe(signal(0,3000,3000),cues,v,500)==Advice.NONE,
                "unsupported output");
        check(advisor.observe(signal(0,3000,3000),cues,null,500)==Advice.NONE,"missing embedding");
        set(cues,"Ding",Float.NaN);
        check(advisor.observe(signal(0,3000,3000),cues,v,750)==Advice.NONE,"invalid input");
        float[] scores={0,.1f,.8f};
        check(!Advice.CONFLICT.apply(scores) && scores[2]==.8f && scores[1]==.1f,"no relabel by conflict");
        check(Advice.TWO_NOTES.apply(scores) && scores[1]==Policy.THRESHOLD && scores[2]==.8f,"bell promotion");
        Policy p=new Policy();
        p.setTemporal(true); p.setEnhanced(true);
        EventHistory h=new EventHistory();
        EventEngine events=new EventEngine(p,h);
        float[] clock={0,0,.8f};
        var uncertain=events.observe(0,clock,false,0,true).actions.get(0);
        check(uncertain.alert.uncertainRing,"ambiguous ring still gets an alert");
        var entry=events.record(uncertain,1000,EventHistory.Delivery.REQUESTED);
        for (int t=250;t<750;t+=250)
            check(events.observe(t,clock,false,0,true).actions.isEmpty(),"no duplicate");
        var update=events.observe(750,clock,false,0,true).actions.get(0);
        check(update.type==EventEngine.Type.UPDATE && !update.alert.uncertainRing,"sustained alarm clears ambiguity");
        check(events.record(update,1750,EventHistory.Delivery.REQUESTED).id==entry.id,"keep event ID");
        events.reset();
        p.setEnhanced(false);
        check(!events.observe(1000,clock,false,0,true).actions.get(0).alert.uncertainRing,"enhancement off");
        events.reset();
        p.setEnhanced(true); p.setEnabled(Kind.ALARM,false);
        check(events.observe(2000,clock,false,0,true).actions.isEmpty(),"disabled category");
        p.setEnabled(Kind.ALARM,true);p.setQuiet(true);
        check(events.observe(2250,clock,false,0,true).actions.isEmpty(),"paused alerts");
        System.out.println("Ring advisor tests passed: "+checks);
    }
}
