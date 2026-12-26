package fun.cuzzilla.smp.cars.physics;

/**
 * The world border as the cars feel it (owner 12-24: cars drove past it): a wall like the one a player walks into. A
 * {@link World} adapter adds the part of a cell that lies outside the border as a solid box (cell-local, as tall as a
 * fence, 0..1.5, so every cell of a column joins into one wall no car climbs) after the cell's own boxes. The server
 * and the client call it with their own border's bounds (vanilla syncs the border), so prediction and the server agree.
 * Only + - min max: deterministic on both sides.
 */
public final class Border {
    private Border() {
    }

    /**
     * Appends to {@code out} (after {@code n} boxes) the outside part of cell (x, z) for a border from (minX, minZ) to
     * (maxX, maxZ); returns the new count (at most {@link World#MAX_BOXES}). A cell wholly inside adds nothing.
     */
    public static int clip(double minX, double minZ, double maxX, double maxZ, int x, int z, int n, double[] out) {
        if (n < 0) return n;                                     // (unknown: already a wall)
        if (x >= minX && x + 1 <= maxX && z >= minZ && z + 1 <= maxZ) return n;
        if (x + 1 <= minX || x >= maxX || z + 1 <= minZ || z >= maxZ) {   // wholly outside: the whole cell
            return box(out, n, 0, 0, 1, 1);
        }
        if (x < minX) n = box(out, n, 0, 0, minX - x, 1);
        if (x + 1 > maxX) n = box(out, n, maxX - x, 0, 1, 1);
        if (z < minZ) n = box(out, n, 0, 0, 1, minZ - z);
        if (z + 1 > maxZ) n = box(out, n, 0, maxZ - z, 1, 1);
        return n;
    }

    private static int box(double[] out, int n, double x0, double z0, double x1, double z1) {
        if (n >= World.MAX_BOXES) return n;
        int o = n * 6;
        out[o] = x0;
        out[o + 1] = 0;
        out[o + 2] = z0;
        out[o + 3] = x1;
        out[o + 4] = 1.5;
        out[o + 5] = z1;
        return n + 1;
    }
}
