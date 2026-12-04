package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Veinminer's decision logic (no server): which blocks belong to the vein started at a block.
 * <ul>
 *   <li>ores: same ore, stone and deepslate variants together (iron_ore + deepslate_iron_ore); never ancient debris</li>
 *   <li>trees: logs/stems of the same wood that touch NATURAL canopy (non-persistent leaves, or nether wart blocks /
 *       shroomlight for stems). A log structure without natural canopy is a build: nothing but the first block.</li>
 *   <li>26-neighbourhood (diagonals count: branches, diagonal ore), breadth-first so the nearest blocks go first,
 *       capped at {@code max} blocks including the first; unknown blocks (unloaded chunks, outside the world or
 *       border) are walls.</li>
 * </ul>
 */
public final class Vein {
    public record P(int x, int y, int z) {
        P plus(int dx, int dy, int dz) { return new P(x + dx, y + dy, z + dz); }
        long dist2(P o) { long a = x - o.x, b = y - o.y, c = z - o.z; return a * a + b * b + c * c; }
    }

    public enum Kind { ORE, TREE }

    public record Group(Kind kind, String id) {}

    public record Result(Group group, List<P> blocks) {}

    private Vein() {}

    /** The vein group of a material key, or empty when it isn't veinmineable. */
    public static Optional<Group> group(String material) {
        String m = material == null ? "" : material.toLowerCase(Locale.ROOT);
        if (m.equals("ancient_debris")) return Optional.empty();
        if (m.endsWith("_ore")) return Optional.of(new Group(Kind.ORE, m.startsWith("deepslate_") ? m.substring(10) : m));
        if (m.startsWith("stripped_")) return Optional.empty(); // stripped = worked by a player
        if (m.endsWith("_log") || m.endsWith("_stem")) return Optional.of(new Group(Kind.TREE, m));
        return Optional.empty();
    }

    /**
     * @param typeAt   material key at a position, or null when unknown (unloaded, outside the world/border)
     * @param canopy   true for natural canopy next to logs (non-persistent leaves; wart blocks/shroomlight for stems)
     */
    public static Optional<Result> find(P origin, Function<P, String> typeAt, Predicate<P> canopy, int max) {
        if (max < 1) throw new IllegalArgumentException("max must be >= 1");
        Optional<Group> g = group(typeAt.apply(origin));
        if (g.isEmpty()) return Optional.empty();
        Set<P> seen = new HashSet<>();
        List<P> found = new ArrayList<>();
        ArrayDeque<P> queue = new ArrayDeque<>();
        queue.add(origin);
        seen.add(origin);
        // breadth-first over the whole connected group (bounded), then keep the nearest `max`
        int scanLimit = Math.max(max * 8, 512);
        while (!queue.isEmpty() && found.size() < scanLimit) {
            P p = queue.poll();
            found.add(p);
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        P n = p.plus(dx, dy, dz);
                        if (seen.contains(n)) continue;
                        String t = typeAt.apply(n);
                        if (t == null || !g.equals(group(t))) continue;
                        seen.add(n);
                        queue.add(n);
                    }
        }
        if (g.get().kind() == Kind.TREE && !touchesCanopy(found, canopy)) return Optional.of(new Result(g.get(), List.of(origin)));
        found.sort(Comparator.comparingLong((P p) -> p.dist2(origin)).thenComparingInt(P::y).thenComparingInt(P::x).thenComparingInt(P::z));
        return Optional.of(new Result(g.get(), List.copyOf(found.subList(0, Math.min(max, found.size())))));
    }

    private static boolean touchesCanopy(List<P> logs, Predicate<P> canopy) {
        for (P p : logs)
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++)
                        if ((dx != 0 || dy != 0 || dz != 0) && canopy.test(p.plus(dx, dy, dz))) return true;
        return false;
    }

    /** Extra exhaustion to add per extra block on top of what vanilla's own block break already costs. */
    public static float extraExhaustion(float configuredPerBlock, float vanillaPerBlock) {
        return Math.max(0f, configuredPerBlock - vanillaPerBlock);
    }

    /** Durability left before a tool breaks; veinmining stops while at least 1 point would remain. */
    public static boolean toolCanTakeAnother(int maxDamage, int damage) {
        return maxDamage <= 0 || maxDamage - damage > 1;
    }
}
