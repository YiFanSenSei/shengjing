package org.shengjing.core;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import org.shengjing.core.VisitIntent.Goal;
import org.shengjing.core.VisitIntent.Mode;

public final class VisitPreferencesTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void empty(VisitPreferences p) {
        for (Goal goal : Goal.values()) {
            check(p.count(goal)==0 && p.inFavor(goal)==0 && p.recommend(goal)==Mode.AUTO,
                    "Unexpected personal preference for " + goal);
        }
    }

    private static void learning() {
        VisitPreferences p = new VisitPreferences();
        empty(p);
        p.vote(null,true);
        empty(p);
        check(p.recommend(null)==Mode.AUTO && p.count(null)==0 && p.inFavor(null)==0,
                "An absent goal must not fall back to stored generic visits");
        p.vote(Goal.FAMILY,true);
        check(p.recommend(Goal.FAMILY)==Mode.AUTO,"A single response is insufficient");
        p.vote(Goal.FAMILY,true);
        p.vote(Goal.GUEST,false);
        p.vote(Goal.GUEST,false);
        check(p.recommend(Goal.FAMILY)==Mode.RECHECK,"Family votes are independent");
        check(p.recommend(Goal.GUEST)==Mode.ONCE,"Guest votes are independent");
        check(p.recommend(Goal.VISIT)==Mode.AUTO && p.count(Goal.DELIVERY)==0,
                "Do not transfer feedback to other goals");
        VisitPreferences loaded = VisitPreferences.decode(p.encode());
        check(loaded.recommend(Goal.GUEST)==Mode.ONCE && loaded.recommend(Goal.FAMILY)==Mode.RECHECK,
                "Per-goal memory must survive restart");
        loaded.vote(Goal.FAMILY,false);
        check(loaded.recommend(Goal.FAMILY)==Mode.AUTO,"A contrary vote suspends the suggestion");
        loaded.vote(Goal.FAMILY,false);
        check(loaded.recommend(Goal.FAMILY)==Mode.AUTO,"A tie has no preference");
        loaded.vote(Goal.FAMILY,false);
        check(loaded.recommend(Goal.FAMILY)==Mode.ONCE && loaded.count(Goal.FAMILY)==4
                && loaded.inFavor(Goal.FAMILY)==1,"Newer votes replace older votes");
        check(p.recommend(Goal.FAMILY)==Mode.RECHECK,"Restores must be independent");
        loaded.clear();
        empty(loaded);
        empty(VisitPreferences.decode(loaded.encode()));
    }

    // Enumerate every possible eight-vote history, including all four-vote suffixes.
    private static void boundedMemory() {
        for (int pattern=0; pattern<256; pattern++) {
            VisitPreferences p = new VisitPreferences();
            for (int i=0; i<8; i++) {
                boolean yes = (pattern & (1<<i))!=0;
                for (Goal goal : Goal.values()) p.vote(goal,yes);
                int size = Math.min(i+1,4);
                int suffix = (pattern >>> (i+1-size)) & ((1<<size)-1);
                int votes = Integer.bitCount(suffix);
                int support = yes ? votes : size-votes;
                boolean agreed = i>0 && yes==((pattern & (1<<(i-1)))!=0);
                boolean enough = agreed && support >= (size==2 ? 2 : 3);
                Mode expected = !enough ? Mode.AUTO : yes ? Mode.RECHECK : Mode.ONCE;
                String wire = p.encode();
                check(wire.length()<=32,"Unbounded storage");
                p = VisitPreferences.decode(wire);
                check(wire.equals(p.encode()),"Noncanonical vote storage");
                for (Goal goal : Goal.values()) {
                    check(p.count(goal)==size && p.inFavor(goal)==votes,"Incorrect vote count");
                    check(p.recommend(goal)==expected,"Unexpected plan for " + pattern + " at " + i);
                }
            }
        }
    }

    private static String checked(String body) {
        CRC32 crc = new CRC32();
        crc.update(body.getBytes(StandardCharsets.US_ASCII));
        return body + "." + Long.toHexString(crc.getValue());
    }

    private static void damagedState() {
        String encoded = checked("vp1.RR.OO.RRO.OOO");
        VisitPreferences valid = VisitPreferences.decode(encoded);
        check(valid.recommend(Goal.DELIVERY)==Mode.RECHECK && valid.recommend(Goal.FAMILY)==Mode.ONCE &&
                valid.count(Goal.GUEST)==3 && valid.recommend(Goal.VISIT)==Mode.ONCE,"Stable v1 field order");
        for (String bad : new String[]{null,"",".",encoded+".",encoded+" ",encoded.replace("RR","OR"),
                encoded.substring(0,encoded.length()-1),checked("vp2.RR.OO.RRO.OOO"),
                checked("vp1.RR.OO.RRO"),checked("vp1.RR.OO.RRO.OOO.O"),checked("vp1.RR.OO.RRO.OOOOR"),
                checked("vp1.RR.OO.RRO.0"),checked("vp1.RR.OO.RRO.r"),"O".repeat(1000)}) {
            empty(VisitPreferences.decode(bad));
        }
    }

    public static void main(String[] args) {
        learning();
        boundedMemory();
        damagedState();
        System.out.println("Visit preferences passed all 256 eight-vote histories and damaged-state checks");
    }
}
