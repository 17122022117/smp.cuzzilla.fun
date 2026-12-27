package fun.cuzzilla.smp.polish.core.plot;

import fun.cuzzilla.smp.polish.core.schem.BlockBox;

/**
 * The plot world's squares (docs/PLOTWORLD-PLAN.md): {@link #SIZE} blocks of plot, {@link #ROAD} blocks of road, from the
 * origin in every direction, so whose block it is is arithmetic. Both are whole chunks: a chunk is all plot or all road.
 * Changing either number moves every plot: never after people have built.
 */
public final class PlotGrid {
    public static final int SIZE = 128, ROAD = 16, PITCH = SIZE + ROAD;
    /** The world's floor and ceiling, and the grass (compose GENERATOR_SETTINGS, test_configs.py compares). */
    public static final int MIN_Y = -64, MAX_Y = 319, GROUND_Y = 63;

    /** One square of the grid. */
    public record Cell(int x, int z) {
        public int minX() { return x * PITCH; }
        public int minZ() { return z * PITCH; }
        public int maxX() { return minX() + SIZE - 1; }
        public int maxZ() { return minZ() + SIZE - 1; }
        public BlockBox box() { return BlockBox.of(minX(), MIN_Y, minZ(), maxX(), MAX_Y, maxZ()); }
    }

    private PlotGrid() {}

    /** The square this column is in; null on a road. */
    public static Cell at(int x, int z) {
        return Math.floorMod(x, PITCH) < SIZE && Math.floorMod(z, PITCH) < SIZE
                ? new Cell(Math.floorDiv(x, PITCH), Math.floorDiv(z, PITCH)) : null;
    }

    public static boolean roadChunk(int cx, int cz) {
        return at(cx << 4, cz << 4) == null;
    }

    /** Both columns in the same plot: the only way anything may change a block from somewhere else. */
    public static boolean same(int x1, int z1, int x2, int z2) {
        Cell a = at(x1, z1);
        return a != null && a.equals(at(x2, z2));
    }

    /** The nth square, spiralling out from the middle, so plots stay close together. */
    public static Cell nth(int n) {
        if (n < 0) throw new IllegalArgumentException("n " + n);
        if (n == 0) return new Cell(0, 0);
        int ring = (int) Math.ceil((Math.sqrt(n + 1.0) - 1) / 2);
        int side = 2 * ring, first = (side - 1) * (side - 1), k = n - first;      // k: 0 .. 4 * side - 1 round this ring
        int along = k % side;
        return switch (k / side) {
            case 0 -> new Cell(ring, -ring + 1 + along);
            case 1 -> new Cell(ring - 1 - along, ring);
            case 2 -> new Cell(-ring, ring - 1 - along);
            default -> new Cell(-ring + 1 + along, -ring);
        };
    }

    /** What a road column looks like at the surface: the kerb runs along both sides. */
    public static boolean kerb(int x, int z) {
        return at(x, z) == null && (at(x - 1, z) != null || at(x + 1, z) != null || at(x, z - 1) != null || at(x, z + 1) != null
                || at(x - 1, z - 1) != null || at(x + 1, z + 1) != null || at(x - 1, z + 1) != null || at(x + 1, z - 1) != null);
    }
}
