package fun.cuzzilla.smp.cars.physics;

import java.util.HashMap;

/**
 * A simple in-memory {@link World} (sparse cells, shapes from {@link Shapes}): for tests, tuning and tools. The server
 * and the client implement {@link World} over their real block data instead.
 */
public final class GridWorld implements World {
    private static final class Cell {
        double[] shape;
        int surface;
        int fluid;
        double fluidHeight;
    }

    private final HashMap<Long, Cell> cells = new HashMap<>();
    /** Everything below this y is solid ground of {@link #floorSurface} (an endless flat world); NaN = none. */
    public double floorY = 0;
    public int floorSurface = Surfaces.ROAD;
    /** Cells outside |x|,|z| ≤ this are unknown (unloaded), to test the view edge; Integer.MAX_VALUE = everywhere loaded. */
    public int loadedRadius = Integer.MAX_VALUE;

    public GridWorld() {}

    public GridWorld(int floorSurface) { this.floorSurface = floorSurface; }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | ((long) y & 0xFFF);
    }

    private Cell cell(int x, int y, int z) { return cells.computeIfAbsent(key(x, y, z), k -> new Cell()); }

    public GridWorld set(int x, int y, int z, double[] shape, int surface) {
        Cell c = cell(x, y, z);
        c.shape = shape;
        c.surface = surface;
        return this;
    }

    public GridWorld block(int x, int y, int z, int surface) { return set(x, y, z, Shapes.FULL, surface); }

    /** Fills a box of cells (inclusive) with a shape. */
    public GridWorld fill(int x0, int y0, int z0, int x1, int y1, int z1, double[] shape, int surface) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) set(x, y, z, shape, surface);
        return this;
    }

    /** Air in a cell that the floor would make solid (to dig holes). */
    public GridWorld air(int x, int y, int z) { return set(x, y, z, Shapes.EMPTY, 0); }

    public GridWorld fluid(int x0, int y0, int z0, int x1, int y1, int z1, int kind, double height) {
        for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++)
            for (int y = Math.min(y0, y1); y <= Math.max(y0, y1); y++)
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                    Cell c = cell(x, y, z);
                    if (c.shape == null) c.shape = Shapes.EMPTY;
                    c.fluid = kind;
                    c.fluidHeight = height;
                }
        return this;
    }

    private boolean loaded(int x, int z) { return Math.abs((long) x) <= loadedRadius && Math.abs((long) z) <= loadedRadius; }

    @Override
    public int shape(int x, int y, int z, double[] out) {
        if (!loaded(x, z)) return UNKNOWN;
        Cell c = cells.get(key(x, y, z));
        double[] sh = c != null && c.shape != null ? c.shape : y < floorY ? Shapes.FULL : Shapes.EMPTY;
        System.arraycopy(sh, 0, out, 0, sh.length);
        return sh.length / 6;
    }

    @Override
    public int surface(int x, int y, int z) {
        Cell c = cells.get(key(x, y, z));
        return c != null && c.shape != null ? c.surface : floorSurface;
    }

    @Override
    public int fluid(int x, int y, int z) {
        Cell c = cells.get(key(x, y, z));
        return c == null ? FLUID_NONE : c.fluid;
    }

    @Override
    public double fluidHeight(int x, int y, int z) {
        Cell c = cells.get(key(x, y, z));
        return c == null ? 0 : c.fluidHeight;
    }
}
