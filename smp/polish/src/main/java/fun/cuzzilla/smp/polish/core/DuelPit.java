package fun.cuzzilla.smp.polish.core;

/**
 * The duel pit's shape (docs/KITPVP-PLAN.md § Duels), as offsets from the middle of its floor: a round pit, a rim around it for
 * whoever watches, one closed hall over both. Pure, so a test can walk through it and prove that nobody gets out of their part.
 */
public final class DuelPit {
    /** Small and low on purpose (the first film, 12-30): from the rim the two must be more than dots. */
    public static final int PIT = 9, RIM = 14, RIM_HEIGHT = 4, HEIGHT = 25, REACH = RIM + 1;

    /** AIR = leave it; BARRIER = solid but not seen; LIGHT = air that shines. */
    public enum Block { AIR, FLOOR, RING, MARK, WALL, LAMP, RIM_FLOOR, HALL, ROOF, BARRIER, LIGHT }

    private DuelPit() {
    }

    private static double r(int dx, int dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** dy 0 = the floor's own blocks (feet at dy 1). */
    public static Block at(int dx, int dy, int dz) {
        double r = r(dx, dz);
        if (dy < 0 || dy > HEIGHT || r >= REACH + 0.5) return Block.AIR;
        if (dy == HEIGHT) return Block.ROOF;
        if (r >= RIM + 0.5) return dy < RIM_HEIGHT ? Block.AIR : dy == RIM_HEIGHT + 3 && (dx + dz) % 4 == 0 ? Block.LAMP : Block.HALL;
        if (r >= PIT + 1.5) return dy == RIM_HEIGHT ? Block.RIM_FLOOR : dy == RIM_HEIGHT + 3 && lit(dx, dz) ? Block.LIGHT : Block.AIR;
        if (r >= PIT + 0.5) return dy > RIM_HEIGHT ? Block.BARRIER : dy == 2 && (dx + dz) % 4 == 0 ? Block.LAMP : Block.WALL;
        if (dy == 0) return r < 1.5 ? Block.MARK : r >= 5.5 && r < 6.5 ? Block.RING : Block.FLOOR;
        return (dy == 5 || dy == 13 || dy == 20) && lit(dx, dz) ? Block.LIGHT : Block.AIR;
    }

    private static boolean lit(int dx, int dz) {
        return Math.floorMod(dx, 6) == 0 && Math.floorMod(dz, 6) == 0;
    }

    public static boolean solid(Block b) {
        return b != Block.AIR && b != Block.LIGHT;
    }

    /** Anywhere in the hall. */
    public static boolean inHall(double dx, double dy, double dz) {
        return dy >= -1 && dy <= HEIGHT + 1 && dx * dx + dz * dz <= (REACH + 1.0) * (REACH + 1.0);
    }

    /** In the pit itself, where the two fight. */
    public static boolean inPit(double dx, double dy, double dz) {
        return inHall(dx, dy, dz) && dx * dx + dz * dz < (PIT + 1.0) * (PIT + 1.0);
    }
}
