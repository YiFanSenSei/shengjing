import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.shengjing.core.*;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

/** Replay the phone's preview in a fresh session for each possible branch. */
public final class VisitScenarios {
    private static final PrintWriter OUT = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
    private static final long[] CLOCK = {0, 1000, 5000, 9000, 16000};

    private static VisitPractice start(String memory, Mode mode) {
        EventHistory history = new EventHistory();
        Policy policy = new Policy();
        VisitAgent agent = new VisitAgent(new EventEngine(policy, history), history,
                VisitPreferences.decode(memory));
        return new VisitPractice(agent.draft(Goal.DELIVERY, 30, mode), memory, policy);
    }

    private static void answer(VisitPractice preview, boolean arrived) {
        VisitAgent agent = preview.coach();
        if (!agent.answer(agent.token(), agent.linkedId(), arrived, CLOCK[preview.step()]))
            throw new IllegalStateException("Answer rejected");
    }

    private static String history(String choices) {
        String memory = new VisitPreferences().encode();
        for (char choice : choices.toCharArray()) {
            VisitPractice prior = start(memory, Mode.AUTO);
            prior.advance();
            answer(prior, true);
            VisitAgent agent = prior.coach();
            if (!agent.vote(agent.token(), choice == 'R')) throw new IllegalStateException("Vote rejected");
            memory = agent.memory();
        }
        return memory;
    }

    private static void row(String choices, String memory, Mode mode, int step, int ack, String branch) {
        VisitPractice preview = start(memory, mode);
        for (int i = 1; i <= step; i++) {
            preview.advance();
            if (i == ack) preview.acknowledge();
        }
        VisitAgent agent = preview.coach();
        VisitAgent.Plan plan = agent.plan();
        if (!branch.equals("wait")) answer(preview, branch.equals("yes"));
        String message = branch.equals("wait") ? preview.summary() : agent.latest();
        OUT.println(String.join("\t", choices, mode.name(), String.valueOf(step), String.valueOf(ack),
                branch, plan.effective.name(), plan.strategy(), plan.reason(), agent.phase().name(),
                String.valueOf(agent.seen()), String.valueOf(agent.repeats()), preview.next(),
                message.replace('\n', '|')));
    }

    public static void main(String[] args) {
        for (String choices : new String[]{"", "O", "OO", "RR", "OOR"}) {
            String memory = history(choices);
            for (Mode mode : Mode.values()) {
                row(choices, memory, mode, 0, 0, "wait");
                for (int step = 1; step < CLOCK.length; step++) {
                    for (int ack = 0; ack <= step; ack++) {
                        for (String branch : new String[]{"wait", "yes", "no"})
                            row(choices, memory, mode, step, ack, branch);
                    }
                }
            }
        }
    }
}
