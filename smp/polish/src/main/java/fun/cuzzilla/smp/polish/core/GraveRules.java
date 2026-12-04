package fun.cuzzilla.smp.polish.core;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * Graves without a server (owner rules, DECISIONS.md § Season QoL):
 * 0 ≤ age < protect → only the owner may open; protect ≤ age < life → anyone; age ≥ life → it breaks open.
 * Plus where a grave goes: the death spot if usable, else the nearest usable spot around it.
 */
public final class GraveRules {
    public enum State { OWNER_ONLY, PUBLIC, EXPIRED }

    public record Spot(int x, int y, int z) {}

    private GraveRules() {}

    public static State state(long createdMs, long nowMs, long protectMs, long lifeMs) {
        if (protectMs < 0 || lifeMs < protectMs) throw new IllegalArgumentException("need 0 <= protect <= life");
        long age = Math.max(0, nowMs - createdMs); // a clock that went backwards never revives or ages a grave early
        if (age >= lifeMs) return State.EXPIRED;
        if (age >= protectMs) return State.PUBLIC;
        return State.OWNER_ONLY;
    }

    public static boolean mayOpen(State s, boolean isOwner) {
        return s == State.PUBLIC || (s == State.OWNER_ONLY && isOwner);
    }

    /** Milliseconds until the next state change (protection ends / it breaks open); 0 when expired. */
    public static long remaining(long createdMs, long nowMs, long protectMs, long lifeMs) {
        long age = Math.max(0, nowMs - createdMs);
        if (age < protectMs) return protectMs - age;
        if (age < lifeMs) return lifeMs - age;
        return 0;
    }

    /** "m:ss" for countdown messages (rounded up, so it never shows 0:00 while still protected). */
    public static String mmss(long ms) {
        long s = (Math.max(0, ms) + 999) / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    /**
     * Where to put a grave for a death at (x, y, z).
     * @param free   true where a grave may go: replaceable (air, plants, snow) and not liquid
     * @param liquid true for water/lava (used only when no dry spot exists nearby)
     * @param minY   lowest usable y (world min height); maxY highest usable y (world max height - 1)
     * @param fallback where to go when the death spot is outside the world (the void): the last safe ground spot
     */
    public static Optional<Spot> place(int x, int y, int z, int minY, int maxY, Predicate<Spot> free, Predicate<Spot> liquid,
                                       Spot fallback) {
        if (y < minY && fallback != null) {
            x = fallback.x(); y = fallback.y(); z = fallback.z();
        }
        int cy = Math.max(minY, Math.min(maxY, y));
        // 1) the death spot and straight up (dying in a 1-block hole, under a slab...)
        for (int dy = 0; dy <= 6 && cy + dy <= maxY; dy++) if (free.test(new Spot(x, cy + dy, z))) return Optional.of(new Spot(x, cy + dy, z));
        // 2) rings around it, nearest first, a little below to a little above
        for (int r = 1; r <= 3; r++)
            for (int dy : new int[]{0, 1, -1, 2, -2, 3})
                for (int dx = -r; dx <= r; dx++)
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                        int yy = cy + dy;
                        if (yy < minY || yy > maxY) continue;
                        Spot s = new Spot(x + dx, yy, z + dz);
                        if (free.test(s)) return Optional.of(s);
                    }
        // 3) no dry spot nearby (deep lava, an ocean floor): the death spot itself if it's liquid, else straight up
        if (liquid.test(new Spot(x, cy, z))) return Optional.of(new Spot(x, cy, z));
        for (int yy = cy + 7; yy <= maxY; yy++) if (free.test(new Spot(x, yy, z)) || liquid.test(new Spot(x, yy, z))) return Optional.of(new Spot(x, yy, z));
        return Optional.empty();
    }
}
