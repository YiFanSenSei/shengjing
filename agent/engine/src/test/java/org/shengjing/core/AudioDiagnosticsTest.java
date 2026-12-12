package org.shengjing.core;

public final class AudioDiagnosticsTest {
    private static int checks;
    private static void check(boolean value,String message) { checks++;if(!value)throw new AssertionError(message); }
    public static void main(String[] args) {
        listeningConditions();
        check(AudioDiagnostics.rmsDbfs(new float[]{0,0})==Double.NEGATIVE_INFINITY,"silence has no finite level");
        check(Math.abs(AudioDiagnostics.rmsDbfs(new float[]{1,-1}))<0.0001,"full scale");
        check(Math.abs(AudioDiagnostics.rmsDbfs(new float[]{.5f,-.5f})+6.0206)<0.0001,"half amplitude is -6 dBFS");
        boolean rejected=false;
        try { AudioDiagnostics.rmsDbfs(new float[]{Float.NaN}); } catch(IllegalArgumentException e) { rejected=true; }
        check(rejected,"invalid PCM rejected");
        rejected=false;
        try { AudioDiagnostics.rmsDbfs(new float[0]); } catch(IllegalArgumentException e) { rejected=true; }
        check(rejected,"empty input rejected");
        AudioDiagnostics d=new AudioDiagnostics();
        float[] scores={.2f,Float.NaN,.7f};
        d.update(new float[]{.2f},scores,new String[]{"below_threshold",null,"new_event"},"Alarm clock",.7f,12);
        scores[0]=.9f;
        check(Math.abs(d.peak(Policy.Kind.KNOCK)-.2f)<.0001,"caller cannot mutate captured peak");
        check(Float.isNaN(d.peak(Policy.Kind.DOORBELL)),"missing label is not zero score");
        d.update(new float[]{0},new float[]{.1f,.4f,.8f},new String[]{"below_threshold","below_threshold","same_event"},"Alarm clock",.8f,8);
        check(Math.abs(d.peak(Policy.Kind.KNOCK)-.2f)<.0001,"lower score preserves peak");
        check(Math.abs(d.peak(Policy.Kind.ALARM)-.8f)<.0001,"higher score advances peak");
        check(d.frames()==2,"counts valid analyzed windows");
        check(new AudioDiagnostics().frames()==0,"new session resets count");
        String[] names={"Tap","Alarm","Knock","Clock","Beep, bleep","Music","Wind chime","Church bell",
            "Bicycle bell","Ringtone","Buzzer","Alarm clock","Telephone bell ringing","Telephone",
            "Chime","Bell","Door","Ding","Ding-dong","Doorbell"};
        DoorbellProbe probe=new DoorbellProbe(names);
        float[] outputs=new float[names.length];
        check(probe.compare(outputs)==1,"quiet window");
        outputs[19]=.5f;outputs[18]=.64f;
        check(probe.compare(outputs)==3,"paired label evidence crosses candidate only");
        outputs[19]=.6f;
        check(probe.compare(outputs)==2,"existing baseline takes precedence");
        outputs[0]=Float.NaN;
        check(probe.compare(outputs)==0,"invalid candidate features remain unknown");
        check(Float.isNaN(new AudioDiagnostics().peak(Policy.Kind.ALARM)),"new session resets peaks");
        System.out.println("Audio diagnostics tests passed: "+checks);
    }

    private static void listeningConditions() {
        var meter=new ListeningConditions();
        var none=ListeningConditions.Hint.NONE;
        var high=ListeningConditions.Hint.HIGH_INPUT;
        for (int t=0;t<6000;t+=250) meter.observe(t,-53);
        for (int t=6000;t<18000;t+=250) meter.observe(t,-35);
        check(meter.current(18000)==none,"need sustained evidence, not just elapsed UI time");
        meter.observe(18000,-35);
        check(meter.current(18000)==high,"sustained relative rise after quiet");
        for (int t=18250;t<20000;t+=250) meter.observe(t,-50);
        check(meter.current(19750)==high,"small dip does not flicker");
        meter.hidePlacement();
        check(meter.current(19750)==none,"user can hide placement");
        for (int t=20000;t<=25000;t+=250) meter.observe(t,Double.NEGATIVE_INFINITY);
        check(meter.current(25000)==ListeningConditions.Hint.NO_SIGNAL,"zero audio remains visible");
        meter.observe(25250,-70);
        check(meter.current(25250)==none,"quiet audio is not zero audio");
        meter.reset();
        for (int t=0;t<=20000;t+=250) meter.observe(t,t%5000<1000?-12:-52);
        check(meter.current(20000)==none,"brief knocks cannot create a sustained signal");
        for (int t=21000;t<=33000;t+=250) meter.observe(t,-24);
        check(meter.current(33000)==high,"loud start without quiet baseline");
        check(meter.current(35000)==none,"stale windows cannot guide placement");
        meter.observe(35500,-24);
        check(meter.current(35500)==none,"capture gap starts over");
        for (int t=35750;t<=47500;t+=250) meter.observe(t,-24);
        for (int t=47750;t<=50500;t+=250) meter.observe(t,-60);
        check(meter.current(50500)==none,"sustained recovery clears placement");
        meter.reset();
        for (int t=0;t<=22000;t+=250) meter.observe(t,t<6000?-75:-50);
        check(meter.current(22000)==none,"relative rise at very low levels ignored");
    }
}
