package fun.cuzzilla.smp.polish.core;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Elevators (owner 2026-12-10, mod-style pack): jumping on an elevator block takes you to the nearest elevator straight
 * above, sneaking to the nearest one below, within {@code maxGap} blocks, skipping elevators with no safe room to stand
 * (two free blocks on top, no lava, fire, cobweb, powder snow). Same x/z column only. Owner 2026-12-13: a ride only links
 * elevators placed by the same player (so nobody can drop one onto a sealed base), and never through bedrock (Nether roof).
 */
public final class ElevatorRules {
    private ElevatorRules() {}

    /** One elevator in the column: its y, whether a player safely fits on top, whether it links to the one ridden. */
    public record Stop(int y, boolean clear, boolean linked) {
        public Stop(int y, boolean clear) { this(y, clear, true); }
    }

    /** Same placer (or both from before placers were recorded: null). */
    public static boolean linked(String fromOwner, String toOwner) {
        return Objects.equals(fromOwner, toOwner);
    }

    /**
     * Friends (docs/FRIENDS-BASES-PLAN.md § 2): two friends' elevators link too, but only for a rider who is, to each of
     * the two placers, that placer or their friend. Without the rider's part a friend's elevator above your sealed base
     * would let in anybody who steps on it, and "friends of friends get nothing".
     */
    public static boolean linked(String fromOwner, String toOwner, String rider, java.util.function.BiPredicate<String, String> friends) {
        if (linked(fromOwner, toOwner)) return true;
        if (fromOwner == null || toOwner == null || !friends.test(fromOwner, toOwner)) return false;
        return (rider.equals(fromOwner) || friends.test(rider, fromOwner)) && (rider.equals(toOwner) || friends.test(rider, toOwner));
    }

    public static int next(Collection<Stop> column, int fromY, boolean up, int maxGap) {
        return next(column, fromY, up, maxGap, List.of());
    }

    /** The y of the elevator to go to from the one at {@code fromY}, or Integer.MIN_VALUE when there is none. */
    public static int next(Collection<Stop> column, int fromY, boolean up, int maxGap, Collection<Integer> walls) {
        int best = Integer.MIN_VALUE;
        for (Stop s : column) {
            if (!s.clear() || !s.linked() || s.y() == fromY) continue;
            int d = up ? s.y() - fromY : fromY - s.y();
            if (d <= 0 || d > maxGap) continue;
            if (walls.stream().anyMatch(w -> w > Math.min(fromY, s.y()) && w < Math.max(fromY, s.y()))) continue;
            if (best == Integer.MIN_VALUE || d < Math.abs(best - fromY)) best = s.y();
        }
        return best;
    }
}
