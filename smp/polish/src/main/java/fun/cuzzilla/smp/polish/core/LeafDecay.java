package fun.cuzzilla.smp.polish.core;

import java.util.random.RandomGenerator;

/**
 * Fast leaf decay (owner 2026-12-10): after a log is broken, the canopy that lost its tree falls apart within a couple
 * of seconds instead of minutes. Each loose leaf gets its own short random delay so the tree crumbles rather than
 * vanishing in one tick; one felling handles at most {@code cap} leaves.
 */
public final class LeafDecay {
    private LeafDecay() {}

    public static final int MIN_DELAY = 10, MAX_DELAY = 40;

    public static int delay(RandomGenerator r) {
        return MIN_DELAY + r.nextInt(MAX_DELAY - MIN_DELAY + 1);
    }

    /** Vanilla leaves: distance 7 = no log within 6 blocks along leaves, i.e. this leaf would decay. */
    public static boolean loose(boolean persistent, int distance) {
        return !persistent && distance >= 7;
    }

    public static boolean inRadius(int dx, int dy, int dz, int radius) {
        return Math.abs(dx) <= radius && Math.abs(dy) <= radius && Math.abs(dz) <= radius;
    }
}
