import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import org.shengjing.core.KnockImpacts;
import org.shengjing.core.Policy;

/** Compare 0.14 and 0.15 using identical PCM, model scores, and policy settings. */
public final class ImpactReplay {
    public static void main(String[] args) throws Exception {
        var input=new DataInputStream(new BufferedInputStream(System.in,65536));
        int keyLength;
        while ((keyLength=input.read())>=0) {
            String key=new String(input.readNBytes(keyLength), StandardCharsets.US_ASCII);
            int count=input.readInt();
            float[] audio=new float[count];
            for (int i=0;i<count;i++) audio[i]=input.readFloat();
            var policies=new Policy[]{new Policy(),new Policy(),new Policy(),new Policy()};
            for (int i=0;i<policies.length;i++) {
                policies[i].setTemporal(true);
                policies[i].setEnhanced((i & 1)!=0);
            }
            var detector=new KnockImpacts();
            float[] window=new float[15600];
            float[] scores=new float[6];
            for (int end=16000;end<=count;end+=4000) {
                for (int i=0;i<scores.length;i++) scores[i]=input.readFloat();
                System.arraycopy(audio,end-window.length,window,0,window.length);
                boolean pair=detector.matches(window,scores[0],scores[3],scores[4]);
                float bell=Math.max(scores[1],scores[5]);
                for (int i=0;i<policies.length;i++) {
                    for (Policy.Kind kind:Policy.Kind.values()) {
                        var p=policies[i];
                        float score=scores[kind.ordinal()];
                        var result=i<2 ? p.observe(kind,score,end/16) : p.observeWindow(kind,score,end/16,pair,bell);
                        if (result.alert!=null) {
                            System.out.println(key+"\t"+i+"\t"+(result.alert.uncertainRing ? "uncertain_ring" : kind.name())+"\t"+end/16);
                            p.feedback(result.alert.id);
                        }
                    }
                }
            }
        }
    }
}
