package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * FPS deathmatch (docs/GUNS-PLAN.md § Deathmatch server): the pure parts. Spawn choice (as far from every enemy as
 * possible), round end, the placeholder arena's layout, health regeneration. No Bukkit.
 */
public final class DeathmatchRules {
    private DeathmatchRules() {}

    public record Point(double x, double y, double z) {
        double dist2(Point o) {
            double dx = x - o.x, dz = z - o.z, dy = y - o.y;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    /**
     * The spawn whose nearest enemy is farthest away (ties: the first listed). No enemies: a rotating pick so two
     * people joining an empty server don't land on the same spot. Never null for a non-empty list.
     */
    public static Point pickSpawn(List<Point> spawns, List<Point> enemies, int rotate) {
        if (spawns.isEmpty()) return null;
        if (enemies.isEmpty()) return spawns.get(Math.floorMod(rotate, spawns.size()));
        Point best = null;
        double bestD = -1;
        for (Point s : spawns) {
            double near = Double.MAX_VALUE;
            for (Point e : enemies) near = Math.min(near, s.dist2(e));
            if (near > bestD) {
                bestD = near;
                best = s;
            }
        }
        return best;
    }

    /** Why a round ends now, or null: the kill limit (someone reached it) or the clock. */
    public static String roundOver(Map<String, Integer> kills, int killLimit, long startedAt, long now, long lengthMs) {
        for (int k : kills.values()) if (killLimit > 0 && k >= killLimit) return "kills";
        if (lengthMs > 0 && now - startedAt >= lengthMs) return "time";
        return null;
    }

    /** Names by kills, most first (ties: fewer deaths first, then name). */
    public static List<String> ranking(Map<String, Integer> kills, Map<String, Integer> deaths) {
        List<String> out = new ArrayList<>(kills.keySet());
        out.sort(Comparator.<String>comparingInt(n -> -kills.getOrDefault(n, 0))
                .thenComparingInt(n -> deaths.getOrDefault(n, 0))
                .thenComparing(String::compareToIgnoreCase));
        return out;
    }

    // ------------------------------------------------------------------ the respawn screen (owner 2026-12-21)

    /** Whole seconds left before a waiting player deploys by themselves (rounded up; 0 = now). */
    public static long deployLeft(long deadline, long now) {
        return Math.max(0, (deadline - now + 999) / 1000);
    }

    /**
     * Someone who is there (AFK rule, owner 12-22: an idle player auto-deployed was a free kill): they touched the game
     * since this wait began, or shortly before it (they were fighting until they died). Nobody else is put on the map
     * by the clock; they stay in the pick screen, out of sight, until they do something.
     */
    public static boolean present(Long lastInput, long waitStart, long now, long recentMs) {
        return lastInput != null && (lastInput >= waitStart || now - lastInput < recentMs);
    }

    /** A waiting player deploys by themselves once the time is up, but never while a round's result shows. */
    public static boolean autoDeploy(long deadline, long now, boolean resting) {
        return !resting && now >= deadline;
    }

    /**
     * Where a waiting player's camera stays: where they died, so they see only what they saw then (no overview, no
     * walls to look through). Somewhere useless instead (fell out of the map, outside the border): the fallback.
     */
    public static Point camera(Point died, boolean insideBorder, double floorY, Point fallback) {
        if (died == null || !insideBorder || died.y() < floorY - 3) return fallback;
        return died;
    }

    /** CoD-style health: nothing for `delayMs` after the last hit, then `perSecond` HP back. */
    public static double regen(double health, double max, long lastHurt, long now, long delayMs, double perSecond, double dtSeconds) {
        if (now - lastHurt < delayMs) return health;
        return Math.min(max, health + perSecond * dtSeconds);
    }

    // ------------------------------------------------------------------ the placeholder arena

    /** One block of the placeholder arena: relative to its centre at floor level (y 0 = the floor). */
    public record Block(int x, int y, int z, String type) {}

    /**
     * A compact three-lane arena (61 × 61): a lit floor, walls, a two-storey building in the middle with a roof you
     * can reach by ladder, and symmetric cover along the lanes. Until the owner picks a real map (./ops.sh fps-install).
     */
    public static List<Block> placeholder() {
        List<Block> b = new ArrayList<>();
        int r = 30;
        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                boolean light = Math.floorMod(x, 6) == 0 && Math.floorMod(z, 6) == 0;
                b.add(new Block(x, -1, z, light ? "sea_lantern" : (Math.floorMod(x + z, 2) == 0 ? "polished_andesite" : "andesite")));
                if (Math.abs(x) == r || Math.abs(z) == r) {
                    for (int y = 0; y < 6; y++) b.add(new Block(x, y, z, y == 5 ? "stone_brick_slab" : "stone_bricks"));
                }
            }
        }
        // the middle building: 11 × 11, two floors, doors on all four sides, roof with a parapet
        int h = 5;
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                boolean edge = Math.abs(x) == 5 || Math.abs(z) == 5;
                b.add(new Block(x, 4, z, "spruce_planks"));                                // first floor ceiling
                b.add(new Block(x, 9, z, "spruce_planks"));                                // roof
                if (edge) {
                    for (int y = 0; y < 2 * h; y++) {
                        boolean door = (x == 0 || z == 0) && y < 3;
                        boolean window = (Math.abs(x) == 3 || Math.abs(z) == 3) && (y == 1 || y == 6);
                        if (!door) b.add(new Block(x, y, z, window ? "glass_pane" : "bricks"));
                    }
                    b.add(new Block(x, 10, z, "brick_wall"));                              // roof parapet
                }
            }
        }
        for (int y = 0; y < 10; y++) b.add(new Block(4, y, 4, "ladder"));                // inside corner ladder to the roof
        b.add(new Block(4, 4, 4, "air"));
        b.add(new Block(4, 9, 4, "air"));
        // lane cover: crates and low walls, mirrored into all four quadrants
        int[][] cover = {{12, 4}, {12, -4}, {20, 10}, {9, 18}, {22, 22}, {16, 0}, {4, 14}, {25, 4}};
        for (int[] c : cover) {
            for (int[] s : new int[][] {{1, 1}, {-1, 1}, {1, -1}, {-1, -1}}) {
                int cx = c[0] * s[0], cz = c[1] * s[1];
                for (int dx = 0; dx < 2; dx++) {
                    for (int dz = 0; dz < 2; dz++) {
                        b.add(new Block(cx + dx, 0, cz + dz, "barrel"));
                        if (dx == 0) b.add(new Block(cx + dx, 1, cz + dz, "oak_planks"));
                    }
                }
            }
        }
        // two long walls per side splitting the lanes (gaps to cross)
        for (int sgn : new int[] {1, -1}) {
            for (int z = -18; z <= 18; z++) {
                if (Math.abs(z) < 3 || Math.abs(z) == 10) continue;
                b.add(new Block(sgn * 9, 0, z, "stone_bricks"));
                b.add(new Block(sgn * 9, 1, z, "stone_bricks"));
                b.add(new Block(z, 0, sgn * 9 + (z == 0 ? 0 : 0), "andesite_wall"));
            }
        }
        return b;
    }

    /** Spawn points of the placeholder arena: along the walls, facing in (relative to the centre, y 0 = floor). */
    public static List<Point> placeholderSpawns() {
        List<Point> s = new ArrayList<>();
        for (int i = -24; i <= 24; i += 12) {
            s.add(new Point(i + 0.5, 0, -27.5));
            s.add(new Point(i + 0.5, 0, 27.5));
            s.add(new Point(-27.5, 0, i + 0.5));
            s.add(new Point(27.5, 0, i + 0.5));
        }
        return s;
    }
}
