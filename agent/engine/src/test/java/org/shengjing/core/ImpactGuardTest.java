package org.shengjing.core;

import java.util.Arrays;

/** Two clicks in a single phone window. No downloaded or personal audio. */
public final class ImpactGuardTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        float[] clicks = new float[15600];
        clicks[80 + 160 * 20] = .5f;
        clicks[80 + 160 * 40] = .5f;
        float[] raw = {.005f, 0, 0, .3f, .2f, 0};
        float[] embedding = new float[1024];
        embedding[0] = 42;
        float[] original = raw.clone();
        KnockImpacts impacts = new KnockImpacts();
        check(ImpactGuardWeights.VALUES.length == 1024, "wrong width");
        check(impacts.matches(clicks, raw[0], raw[3], raw[4], .4), "legacy shortcut missing");
        check(!impacts.matchesVerified(clicks, raw, .4, embedding), "ambiguous click pair");
        check(impacts.matchesVerified(clicks, raw, .875, embedding), "supported impact lost");
        check(impacts.matchesVerified(clicks, raw, .4, null), "missing graph should fall back");
        check(impacts.matchesVerified(clicks, raw, .4, new float[1024]), "silence vector");
        check(impacts.matchesVerified(clicks, raw, .4, new float[4]), "wrong graph");
        for (float invalid : new float[]{-1, 256, Float.NaN, Float.POSITIVE_INFINITY}) {
            embedding[100] = invalid;
            check(impacts.matchesVerified(clicks, raw, .4, embedding), "invalid embedding");
        }
        embedding[100] = 0;
        check(Arrays.equals(raw, original), "input scores modified");
        for (int i : new int[]{1, 2, 5}) {
            raw[i] = .004f;
            check(impacts.matchesVerified(clicks, raw, .4, embedding), "mixed scene ignored");
            raw[i] = 0;
        }
        raw[0] = .10f;
        check(impacts.matchesVerified(clicks, raw, .4, embedding), "corroboration lost");
        raw[0] = 0;
        check(impacts.matchesVerified(clicks, raw, .4, embedding), "recovery input changed");
        check(!impacts.matchesVerified(new float[15600], raw, .4, embedding), "created evidence");
        check(!impacts.matchesVerified(clicks, original, .4, embedding), "leaked shortcut");
        check(impacts.matches(clicks, original[0], original[3], original[4]), "legacy changed");
        System.out.println("Impact guard checks passed");
    }
}
