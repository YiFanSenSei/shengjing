import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import org.shengjing.core.*;

/** Replay household-cache features without a personal profile or user feedback.
 * No audio or event metadata is written. Pairs reuse complete, separately scored clips. */
public final class AdvisorReplay {
    record Hop(int at,float[] scores,boolean pair,float hint,boolean conflict) {}
    record Clip(String label,int duration,List<Hop> hops) {}

    static final class Run {
        final EventHistory history=new EventHistory();
        final Policy policy=new Policy();
        final EventEngine engine=new EventEngine(policy,history);
        final SceneAdvisor scenes=new SceneAdvisor(history);
        boolean posted, strong;
        int mask;
        Run() { policy.setEnhanced(true); policy.setTemporal(true); }

        void play(Clip clip,int offset) {
            for (Hop h:clip.hops) {
                int now=offset+h.at;
                var frame=engine.observe(now,h.scores,h.pair,h.hint,h.conflict);
                for (Policy.Kind kind:Policy.Kind.values()) {
                    if (h.conflict && kind==Policy.Kind.ALARM) continue;
                    scenes.evidence(now,kind,h.scores[kind.ordinal()]);
                }
                for (var a:frame.actions) {
                    var e=engine.record(a,now,EventHistory.Delivery.REQUESTED);
                    if (e==null) throw new IllegalStateException("Missing committed action");
                    posted=true;
                    strong|=e.score>=.75f;
                    scenes.recorded(a,e,now);
                }
                var tip=scenes.current(now);
                if (tip!=null) mask|=1<<tip.type.ordinal();
            }
        }
    }

    static void read(DataInputStream in,float[] dest) throws Exception {
        for (int i=0;i<dest.length;i++) dest[i]=in.readFloat();
    }

    static Clip load(DataInputStream in,String label,int n) throws Exception {
        if (in.readInt()!=n || n<16000 || n>16_000*600) throw new IllegalArgumentException("Bad cache length");
        float[] raw=new float[6], emb=new float[HomeSounds.SIZE], cues=new float[RingAdvisor.labels().length];
        float[] samples=new float[n], window=new float[15600];
        KnockImpacts impacts=new KnockImpacts();
        RingAdvisor rings=RingAdvisor.room(RingAdvisor.labels());
        List<Hop> hops=new ArrayList<>();
        read(in,samples);
        for (int end=16000;end<=n;end+=4000) {
            read(in,raw);read(in,emb);read(in,cues);
            if (cues[0]!=raw[1] || cues[7]!=raw[2] || cues[1]!=raw[5])
                throw new IllegalArgumentException("Check model and label order");
            System.arraycopy(samples,end-window.length,window,0,window.length);
            boolean pair=impacts.matches(window,raw[0],raw[3],raw[4]);
            float[] scores=Arrays.copyOf(raw,3);
            AcousticModel.enhance(scores,emb);
            var advice=rings.observe(window,cues,emb,end/16);
            advice.apply(scores);
            hops.add(new Hop(end/16,scores,pair,Math.max(scores[1],raw[5]),advice==RingAdvisor.Advice.CONFLICT));
        }
        return new Clip(label,(n+15)/16,hops);
    }

    static final class Counts {
        int total,posted,strong,any;
        int[] types=new int[SceneAdvisor.Type.values().length];
        void add(Run run) {
            total++;
            if (run.posted) posted++;
            if (run.strong) strong++;
            if (run.mask!=0) any++;
            for (int i=0;i<types.length;i++) if ((run.mask & (1<<i))!=0) types[i]++;
        }
        void print(String label,int gap) {
            System.out.print(label+","+gap+","+total+","+posted+","+strong+","+any);
            for (int c:types) System.out.print(","+c);
            System.out.println();
        }
    }

    public static void main(String[] args) throws Exception {
        List<Clip> clips=new ArrayList<>();
        TreeMap<String,Counts> counts=new TreeMap<>();
        try (var input=new DataInputStream(new BufferedInputStream(System.in,65536))) {
            for (String row:Files.readAllLines(Path.of(args[0]))) {
                String[] fields=row.split(" ");
                Clip c=load(input,fields[0],Integer.parseInt(fields[1]));
                Run run=new Run();
                run.play(c,0);
                counts.computeIfAbsent(c.label,key->new Counts()).add(run);
                clips.add(c);
            }
            if (input.readInt()!=-1 || input.read()!=-1) throw new IllegalArgumentException("Unexpected cache trailer");
        }
        System.out.println("label,gap_ms,episodes,posted,strong,any,door,clock,both,uncertain");
        counts.forEach((label,c)->c.print(label,0));
        for (String pair:List.of("knock-doorbell","doorbell-knock","doorbell-alarm","alarm-doorbell",
                "knock-alarm","alarm-alarm","control-control","control-alarm","control-doorbell","knock-control")) {
            String[] labels=pair.split("-");
            int gap=pair.equals("alarm-alarm") ? 15000 : 3000;
            Counts stats=new Counts();
            for (Clip a:clips) if (a.label.equals(labels[0]))
                for (Clip b:clips) if (a!=b && b.label.equals(labels[1])) {
                    Run run=new Run();
                    run.play(a,0);
                    run.play(b,a.duration+gap);
                    stats.add(run);
                }
            if (stats.total>0) stats.print(pair,gap);
        }
    }
}
