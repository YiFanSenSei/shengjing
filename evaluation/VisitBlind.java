import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.shengjing.core.VisitIntent;

/** Score the production parser without passing it labels or logging phrases. */
public final class VisitBlind {
    public static void main(String[] args) throws Exception {
        var reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String text; (text = reader.readLine()) != null; ) {
            VisitIntent plan = VisitIntent.parse(text);
            if (!plan.understood) {
                System.out.println("REJECT");
            } else {
                System.out.println(plan.goal.name() + "\t" + plan.mode.name() + "\t" + plan.minutes);
            }
        }
    }
}
