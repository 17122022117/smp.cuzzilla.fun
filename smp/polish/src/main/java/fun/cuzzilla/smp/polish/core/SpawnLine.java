package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * The one line between the KitPvP spawn and the arena (docs/KITPVP-PLAN.md § Spawn edge). Walking out without a kit, walking
 * back in with one, hits, throws and damage all ask this, so "still on the spawn" and "in the arena" can't both be true.
 * <p>
 * A player stands on a block while any part of their 0.6 wide body is over it. So a line made of blocks (the spawn platform's own
 * floor, or the box an op marked) reaches half a body past them: whoever can still stand on the spawn is in the spawn.
 */
public final class SpawnLine {
    /** Half a player's width. */
    public static final double HALF = 0.3;
    private static final double EPS = 1e-6;

    @FunctionalInterface public interface Columns { boolean at(int x, int z); }

    private final Set<Long> floor;           // null = the circle
    private final double cx, cz, radius;

    private SpawnLine(Set<Long> floor, double cx, double cz, double radius) {
        this.floor = floor;
        this.cx = cx;
        this.cz = cz;
        this.radius = radius;
    }

    public static SpawnLine circle(double cx, double cz, double radius) {
        return new SpawnLine(null, cx, cz, radius);
    }

    /** Two corner blocks, in any order, both included. */
    public static SpawnLine box(int x1, int z1, int x2, int z2) {
        Set<Long> f = new HashSet<>();
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) f.add(key(x, z));
        return new SpawnLine(f, 0, 0, 0);
    }

    /**
     * The platform around a block: all floor blocks connected to it at the same height. Null when there is no floor there, or it
     * goes on further than {@code reach} blocks: then the spawn is level with the ground around it and has no edge of its own.
     */
    public static SpawnLine platform(Columns floorAt, int x, int z, int reach) {
        if (!floorAt.at(x, z)) return null;
        Set<Long> f = new HashSet<>();
        ArrayDeque<int[]> open = new ArrayDeque<>();
        open.add(new int[]{x, z});
        f.add(key(x, z));
        int[][] steps = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!open.isEmpty()) {
            int[] at = open.poll();
            for (int[] s : steps) {
                int nx = at[0] + s[0], nz = at[1] + s[1];
                if (f.contains(key(nx, nz)) || !floorAt.at(nx, nz)) continue;
                if (Math.abs(nx - x) > reach || Math.abs(nz - z) > reach) return null;
                f.add(key(nx, nz));
                open.add(new int[]{nx, nz});
            }
        }
        return new SpawnLine(f, 0, 0, 0);
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    public boolean isPlatform() {
        return floor != null;
    }

    public int blocks() {
        return floor == null ? 0 : floor.size();
    }

    /** In the spawn (any height). */
    public boolean inside(double x, double z) {
        if (floor == null) return KitSpec.inZone(x, z, cx, cz, radius);
        double h = HALF - EPS;
        int x2 = (int) Math.floor(x + h), z2 = (int) Math.floor(z + h);
        for (int bx = (int) Math.floor(x - h); bx <= x2; bx++)
            for (int bz = (int) Math.floor(z - h); bz <= z2; bz++) if (floor.contains(key(bx, bz))) return true;
        return false;
    }

    /**
     * Somebody on side {@code in} of the line tries to cross it: where they end up instead. The line is a wall you slide along:
     * the part of the step that stays on their side is kept.
     */
    public double[] slide(boolean in, double fx, double fz, double tx, double tz) {
        boolean xFirst = Math.abs(tx - fx) >= Math.abs(tz - fz);
        for (int i = 0; i < 2; i++) {
            boolean alongX = xFirst == (i == 0);
            double x = alongX ? tx : fx, z = alongX ? fz : tz;
            if (inside(x, z) == in) return new double[]{x, z};
        }
        return in || !inside(fx, fz) ? new double[]{fx, fz} : nextTo(fx, fz);
    }

    /** Somebody who has to stay out rises along the platform's side: a hair's breadth off it, so they come up beside it and not on it. */
    private double[] nextTo(double x, double z) {
        for (double d = 0.01; d <= 2 * HALF + 0.05; d += 0.01)
            for (int[] s : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
                if (!inside(x + s[0] * d, z + s[1] * d)) return new double[]{x + s[0] * d, z + s[1] * d};
        return new double[]{x, z};
    }
}
