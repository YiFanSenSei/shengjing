import java.io.BufferedReader;
import java.io.InputStreamReader;
import org.shengjing.core.Policy;

/** Batch playback with a fresh listening session for each original/mixed recording. */
public final class RecognitionReplay {
    public static void main(String[] args) throws Exception {
        Policy[] policies = new Policy[4];
        for (int i = 0; i < policies.length; i++) {
            policies[i] = new Policy();
            policies[i].setEnhanced((i & 1) != 0);
            policies[i].setTemporal((i & 2) != 0);
        }
        var reader = new BufferedReader(new InputStreamReader(System.in));
        String clip = null;
        for (String line; (line = reader.readLine()) != null;) {
            if (line.startsWith("@")) {
                clip = line.substring(1);
                for (Policy policy : policies) policy.resetListeningSession();
                continue;
            }
            if (clip == null) throw new IllegalArgumentException("Missing clip header");
            String[] fields = line.split("\t");
            long time = Long.parseLong(fields[0]);
            for (Policy.Kind kind : Policy.Kind.values()) {
                float score = Float.parseFloat(fields[kind.ordinal() + 1]);
                for (int i = 0; i < policies.length; i++) {
                    var decision = policies[i].observe(kind, score, time);
                    if (decision.alert != null) {
                        System.out.println(clip + "\t" + i + "\t" + kind);
                        policies[i].feedback(decision.alert.id);
                    }
                }
            }
        }
    }
}
