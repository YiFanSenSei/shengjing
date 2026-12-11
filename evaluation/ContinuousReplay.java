import java.io.BufferedReader;
import java.io.InputStreamReader;
import org.shengjing.core.Policy;

/** Replay the shipped policy, or compare with above-threshold sound episodes without cooldown. */
public final class ContinuousReplay {
    public static void main(String[] args) throws Exception {
        String mode = args.length == 3 ? args[2] : "alerts";
        if (args.length < 2 || args.length > 3 ||
                !(mode.equals("alerts") || mode.equals("episodes") || mode.equals("knock-trace"))) {
            throw new IllegalArgumentException("Expected scene, enhanced flag and optional episodes or knock-trace");
        }
        Policy policy = new Policy();
        boolean expecting = args[0].equals("STUDY_VISITORS");
        policy.setScene(expecting ? Policy.Scene.STUDY : Policy.Scene.valueOf(args[0]));
        policy.setExpectingVisitors(expecting);
        policy.setEnhanced(Boolean.parseBoolean(args[1]));
        boolean episodesOnly = mode.equals("episodes");
        boolean traceKnocks = mode.equals("knock-trace");
        var reader = new BufferedReader(new InputStreamReader(System.in));
        var kinds = new Policy.Kind[]{Policy.Kind.KNOCK, Policy.Kind.DOORBELL, Policy.Kind.ALARM};
        long[] lastAbove = {-1, -1, -1};
        for (String line; (line = reader.readLine()) != null;) {
            String[] fields = line.split("\t");
            long time = Long.parseLong(fields[0]);
            for (int i = 0; i < kinds.length; i++) {
                float score = Float.parseFloat(fields[i+1]);
                if (episodesOnly) {
                    if (score >= policy.threshold(kinds[i])) {
                        if (lastAbove[i] < 0 || time - lastAbove[i] > Policy.SILENCE_GAP_MS) {
                            System.out.println(time + "\t" + kinds[i] + "\t" + score);
                        }
                        lastAbove[i] = time;
                    }
                    continue;
                }
                var decision = policy.observe(kinds[i], score, time);
                if (decision.reason.equals("invalid_event")) throw new IllegalArgumentException("Invalid window");
                if (traceKnocks && kinds[i] == Policy.Kind.KNOCK) {
                    System.out.println(time + "\t" + score + "\t" + decision.reason);
                }
                if (decision.alert != null) {
                    if (!traceKnocks) System.out.println(time + "\t" + kinds[i] + "\t" + score);
                    policy.feedback(decision.alert.id);
                }
            }
        }
    }
}
