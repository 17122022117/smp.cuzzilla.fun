package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * The strip a lucky block's opener sees (owner 2026-12-26: it should feel like opening a CS2 case). Pure numbers: how the
 * strip is laid out, how it moves, when an item passes the marker, where the marker stops. The client draws it with the
 * same few numbers, which the server sends along (overlay SmpReel), so they are only decided here.
 * <p>
 * The numbers follow the real one, measured (DECISIONS.md § Lucky block reel): 38 items, the result is the fourth from the end, the
 * marker stops anywhere in the middle 80 % of it, and what is left of the way shrinks like (1 - t)^2.45.
 * <p>
 * Everything but the result is filler: each item drawn on its own from the very table the result was rolled from. So the
 * strip shows every outcome as often as it really comes, a gold one beside the marker is luck, and nothing is staged.
 */
public final class LuckyReel {
    public static final int COUNT = 38;
    /** The item under the marker at the start, and the one it stops in. */
    public static final int START = 3, LAND = COUNT - 4;
    public static final double POWER = 2.45;
    /** The marker stops between these parts of the result's width. */
    public static final int SLACK_MIN = 100, SLACK_MAX = 900;
    /** Items the widest strip shows on each side of the marker (the client never shows more). */
    public static final double HALF_VIEW = 2.6;

    private LuckyReel() {}

    /** What the marker points at, in items from the strip's left end, {@code t} (0..1) of the way through the time. */
    public static double position(double t, int slackPermille) {
        double from = START + 0.5, to = LAND + slackPermille / 1000.0;
        return to - (to - from) * Math.pow(1 - Math.max(0, Math.min(1, t)), POWER);
    }

    /** When (0..1) the marker is over {@code position}. */
    public static double when(double position, int slackPermille) {
        double from = START + 0.5, to = LAND + slackPermille / 1000.0;
        if (position <= from) return 0;
        if (position >= to) return 1;
        return 1 - Math.pow((to - position) / (to - from), 1 / POWER);
    }

    /** One tick per item that passes: the times (0..1) the marker crosses from one item into the next. */
    public static List<Double> ticks(int slackPermille) {
        List<Double> out = new ArrayList<>();
        for (int i = START + 1; i <= LAND; i++) out.add(when(i, slackPermille));
        return out;
    }

    /** When (0..1) the result first comes into view at the strip's right end: until then the client has no use for it. */
    public static double resultInView(int slackPermille) {
        return when(LAND - HALF_VIEW, slackPermille);
    }

    /** The server tick of an opening at which the result is sent: {@code lead} ticks before it comes into view. */
    public static int sendResultAt(int totalTicks, int slackPermille, int lead) {
        return Math.max(0, (int) Math.floor(resultInView(slackPermille) * totalTicks) - lead);
    }

    public static int slack(RandomGenerator rnd) {
        return SLACK_MIN + rnd.nextInt(SLACK_MAX - SLACK_MIN + 1);
    }

    /** The strip: the result at {@link #LAND}, every other item rolled from the same table with the same odds. */
    public static List<String> strip(String result, RandomGenerator rnd, Map<String, Integer> weights, Set<String> unavailable) {
        List<String> out = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            String roll = i == LAND ? result : LuckyTable.roll(rnd, weights, unavailable);
            out.add(roll == null ? result : roll);
        }
        return out;
    }
}
