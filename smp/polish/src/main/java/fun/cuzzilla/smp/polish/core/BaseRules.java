package fun.cuzzilla.smp.polish.core;

import java.util.Collection;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * Bases (docs/FRIENDS-BASES-PLAN.md § 3-4): the geometry and who may do what where. Pure. An area is a square of whole
 * blocks around the base block, full height: {@code r} blocks each way, so r = 48 is 97 x 97.
 */
public final class BaseRules {
    public record Area(String world, int x, int z, int r) {
        public boolean contains(String w, int bx, int bz) {
            return world.equals(w) && Math.abs((long) bx - x) <= r && Math.abs((long) bz - z) <= r;
        }

        /** Free blocks between the two squares along the axis that separates them; negative = they overlap; 0 = they touch. */
        public long gap(Area o) {
            if (!world.equals(o.world)) return Long.MAX_VALUE;
            return Math.max(Math.abs((long) x - o.x), Math.abs((long) z - o.z)) - r - o.r - 1;
        }

        /** From a point to the nearest block of the square (0 inside). */
        public double distance(double px, double pz) {
            double dx = Math.max(0, Math.abs(px - x) - r), dz = Math.max(0, Math.abs(pz - z) - r);
            return Math.sqrt(dx * dx + dz * dz);
        }
    }

    /** Another player's bed, as a block. */
    public record Bed(UUID owner, String world, int x, int z) {}

    /** Another base. */
    public record Other(UUID owner, Area area) {}

    public enum Verdict { OK, SPAWN, FRIENDS_BASE, OTHER_BASE, BED }

    private BaseRules() {
    }

    /**
     * May {@code owner} have a base with this area? No block of it within {@code spawnDistance} of the world's spawn (so
     * a shop near spawn can never be inside one). No overlap with any base; a friend's may touch, anyone else's needs a
     * free block in between. No bed of somebody who isn't a friend within {@code bedDistance} blocks each way, or anywhere
     * in the area: a base over someone's home would lock them out of making their own.
     */
    public static Verdict check(UUID owner, Area a, double spawnX, double spawnZ, int spawnDistance, int bedDistance,
                                Collection<Other> bases, Collection<Bed> beds, BiPredicate<UUID, UUID> friends) {
        if (spawnDistance > 0 && a.distance(spawnX, spawnZ) < spawnDistance) return Verdict.SPAWN;
        Verdict v = Verdict.OK;
        for (Other o : bases) {
            if (o.owner().equals(owner)) continue;
            boolean friend = friends.test(owner, o.owner());
            long gap = a.gap(o.area());
            if (friend ? gap >= 0 : gap >= 1) continue;
            if (!friend) return Verdict.OTHER_BASE;
            v = Verdict.FRIENDS_BASE;
        }
        if (v != Verdict.OK) return v;
        Area near = new Area(a.world(), a.x(), a.z(), Math.max(bedDistance, a.r()));
        for (Bed b : beds)
            if (!b.owner().equals(owner) && near.contains(b.world(), b.x(), b.z()) && !friends.test(owner, b.owner())) return Verdict.BED;
        return Verdict.OK;
    }
}
