package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.shengjing.core.HomeRequest.Goal;
import org.shengjing.core.VisitIntent.Mode;

public final class RoutineMemoryTest {
    private static int checks;

    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static void advice(RoutineMemory memory, Goal goal, int count, int minutes, Mode mode) {
        check(memory.count(goal) == count && memory.minutes(goal) == minutes && memory.mode(goal) == mode,
                "Unexpected advice for " + goal + " after " + count + " choices");
    }

    private static void empty(RoutineMemory memory) {
        check(!memory.hasMemory(),"A damaged or cleared history may not keep partial data");
        for (Goal g : Goal.values()) advice(memory,g,0,0,Mode.AUTO);
    }

    private static void choices() {
        RoutineMemory memory = new RoutineMemory();
        memory.learn(null,15,true);
        memory.learn(Goal.VISIT,0,true);
        memory.learn(Goal.VISIT,-1,false);
        memory.learn(Goal.VISIT,121,true);
        memory.forget(null);
        empty(memory);
        advice(memory,null,0,0,Mode.AUTO);
        for (int i=1; i<=3; i++) {
            memory.learn(Goal.FAMILY,20,true);
            memory.learn(Goal.DELIVERY,45,false);
            memory.learn(Goal.CLOCK,115,true);
            advice(memory,Goal.FAMILY,i,i==3 ? 20 : 0,i==3 ? Mode.RECHECK : Mode.AUTO);
            advice(memory,Goal.DELIVERY,i,i==3 ? 45 : 0,i==3 ? Mode.ONCE : Mode.AUTO);
            advice(memory,Goal.CLOCK,i,i==3 ? 115 : 0,Mode.AUTO);
            advice(memory,Goal.GUEST,0,0,Mode.AUTO);
            advice(memory,Goal.VISIT,0,0,Mode.AUTO);
        }
        check(memory.explain(Goal.FAMILY).contains("20 分钟") &&
                memory.explain(Goal.FAMILY).contains("允许补提醒"),"Explain both choices");
        check(!memory.explain(Goal.CLOCK).contains("提醒"),"Do not suggest repeating a clock");
        RoutineMemory loaded = RoutineMemory.decode(memory.encode());
        loaded.learn(Goal.FAMILY,22,true);
        advice(loaded,Goal.FAMILY,4,0,Mode.RECHECK);
        check(!loaded.explain(Goal.FAMILY).contains("分钟"),"Withhold only the changed duration");
        loaded.learn(Goal.DELIVERY,45,true);
        advice(loaded,Goal.DELIVERY,4,45,Mode.AUTO);
        check(!loaded.explain(Goal.DELIVERY).contains("提醒"),"Withhold only the changed mode");
        loaded.forget(Goal.FAMILY);
        advice(loaded,Goal.FAMILY,0,0,Mode.AUTO);
        advice(loaded,Goal.CLOCK,3,115,Mode.AUTO);
        check(loaded.hasMemory(),"Other goals survive forgetting one");
        loaded.clear();
        empty(loaded);
        empty(RoutineMemory.decode(loaded.encode()));
        advice(memory,Goal.FAMILY,3,20,Mode.RECHECK);
        advice(memory,Goal.CLOCK,3,115,Mode.AUTO);
    }

    private static void drift() {
        RoutineMemory memory = new RoutineMemory();
        for (int i=0; i<8; i++) memory.learn(Goal.FAMILY,30,true);
        advice(memory,Goal.FAMILY,8,30,Mode.RECHECK);
        for (int i=1; i<=4; i++) {
            memory.learn(Goal.FAMILY,15,false);
            advice(memory,Goal.FAMILY,8,i==4 ? 15 : 0,i==4 ? Mode.ONCE : Mode.AUTO);
        }
        check(memory.explain(Goal.FAMILY).contains("4 次选了 15 分钟"),"Explain actual counts");
        for (int i=0; i<12; i++) {
            boolean old = i%2 == 0;
            memory.learn(Goal.FAMILY,old ? 30 : 15,old);
            advice(memory,Goal.FAMILY,8,0,Mode.AUTO);
        }
        // No averaging or guessing for close but distinct durations.
        for (int i=0; i<8; i++) memory.learn(Goal.GUEST,25+i,false);
        advice(memory,Goal.GUEST,8,0,Mode.ONCE);
        memory.learn(Goal.CLOCK,10,false);
        memory.learn(Goal.CLOCK,15,false);
        memory.learn(Goal.CLOCK,15,false);
        memory.learn(Goal.CLOCK,15,false);
        advice(memory,Goal.CLOCK,4,15,Mode.AUTO);
    }

    // Compare a 12-choice history to an independent estimate on only its last eight.
    // Age zero is newest. A score of 24 of 36 or higher is enough for a full window.
    private static boolean stable(int bits) {
        if ((bits & 3) != 0 && (bits & 3) != 3) return false;
        int mask = (bits & 1) == 1 ? bits & 255 : ~bits & 255;
        int weight = 0;
        for (int age=0; age<8; age++) if ((mask & (1<<age)) != 0) weight += 8-age;
        return weight >= 24;
    }

    private static void histories() {
        for (int bits=0; bits<4096; bits++) {
            int modes = bits ^ 0x5a5;
            RoutineMemory memory = new RoutineMemory();
            for (int i=11; i>=0; i--) {
                int minutes = (bits & (1<<i)) == 0 ? 1 : 120;
                boolean recheck = (modes & (1<<i)) != 0;
                for (Goal goal : Goal.values()) memory.learn(goal,minutes,recheck);
            }
            String encoded = memory.encode();
            check(encoded.length()<=97,"Unbounded encoding");
            RoutineMemory restored = RoutineMemory.decode(encoded);
            check(encoded.equals(restored.encode()),"Wire format changed");
            int minutes = !stable(bits) ? 0 : (bits & 1)==0 ? 1 : 120;
            Mode reminder = !stable(modes) ? Mode.AUTO : (modes & 1)==0 ? Mode.ONCE : Mode.RECHECK;
            for (Goal goal : Goal.values())
                advice(restored,goal,8,minutes,goal==Goal.CLOCK ? Mode.AUTO : reminder);
        }
    }

    private static String checked(String body) {
        CRC32 crc = new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return body + "." + Long.toHexString(crc.getValue());
    }

    private static void wire() {
        for (int minutes=1; minutes<=120; minutes++) {
            for (boolean recheck : new boolean[]{false,true}) {
                RoutineMemory memory = new RoutineMemory();
                for (Goal goal : Goal.values())
                    for (int i=0; i<3; i++) memory.learn(goal,minutes,recheck);
                RoutineMemory restored = RoutineMemory.decode(memory.encode());
                for (Goal g : Goal.values()) advice(restored,g,3,minutes,
                        g==Goal.CLOCK ? Mode.AUTO : recheck ? Mode.RECHECK : Mode.ONCE);
            }
        }
        String valid = checked("rm1.9e9e9e.141414.818181.787878.010101");
        RoutineMemory initial = RoutineMemory.decode(valid);
        advice(initial,Goal.FAMILY,3,30,Mode.RECHECK);
        advice(initial,Goal.DELIVERY,3,20,Mode.ONCE);
        advice(initial,Goal.GUEST,3,1,Mode.RECHECK);
        advice(initial,Goal.VISIT,3,120,Mode.ONCE);
        advice(initial,Goal.CLOCK,3,1,Mode.AUTO);
        String[] bad = {null,"","...",valid+" ",valid+".",valid.replace("14","15"),
                valid.substring(0,valid.length()-1),checked("rm2.9e.14.81.78.01"),
                checked("rm1.9e.14.81.78"),checked("rm1.9e.14.81.78.01."),
                checked("rm1.9e.14.81.78.81"),checked("rm1.9e.14.81.78.00"),
                checked("rm1.9e.14.81.78.1"),checked("rm1.9e.14.81.78.0A"),
                checked("rm1.9e.14.81.78.0g"),checked("rm1.9e.14.81.78.０１"),
                checked("rm1.9e.14.81.78.79"),checked("rm1.ff.14.81.78.01"),
                checked("rm1.9e.14.80.78.01"),checked("rm1.9e.14.81.78."+"01".repeat(9)),
                "x".repeat(1000)};
        for (String damaged : bad) empty(RoutineMemory.decode(damaged));
        initial.forget(Goal.CLOCK);
        check(initial.encode().equals(checked("rm1.9e9e9e.141414.818181.787878.")),
                "Forgetting must remove the field payload");
    }

    public static void main(String[] args) {
        checks=0;
        choices();
        drift();
        histories();
        wire();
        System.out.println("Routine memory passed " + checks + " checks including 4096 12-choice histories");
    }
}
