package fun.cuzzilla.smp.polish.core;

import java.util.Collection;

/**
 * Elevators (owner 2026-12-10, mod-style pack): jumping on an elevator block takes you to the nearest elevator straight
 * above, sneaking to the nearest one below, within {@code maxGap} blocks, skipping elevators with no room to stand
 * (two free blocks on top). Same x/z column only.
 */
public final class ElevatorRules {
    private ElevatorRules() {}

    /** One elevator in the column: its y and whether a player fits on top. */
    public record Stop(int y, boolean clear) {}

    /** The y of the elevator to go to from the one at {@code fromY}, or Integer.MIN_VALUE when there is none. */
    public static int next(Collection<Stop> column, int fromY, boolean up, int maxGap) {
        int best = Integer.MIN_VALUE;
        for (Stop s : column) {
            if (!s.clear() || s.y() == fromY) continue;
            int d = up ? s.y() - fromY : fromY - s.y();
            if (d <= 0 || d > maxGap) continue;
            if (best == Integer.MIN_VALUE || d < Math.abs(best - fromY)) best = s.y();
        }
        return best;
    }
}
