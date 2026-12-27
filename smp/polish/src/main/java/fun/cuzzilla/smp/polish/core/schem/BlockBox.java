package fun.cuzzilla.smp.polish.core.schem;

/** A box of blocks, both corners included. */
public record BlockBox(int x1, int y1, int z1, int x2, int y2, int z2) {
    public BlockBox {
        if (x1 > x2 || y1 > y2 || z1 > z2) throw new IllegalArgumentException("corners out of order");
    }

    public static BlockBox of(int ax, int ay, int az, int bx, int by, int bz) {
        return new BlockBox(Math.min(ax, bx), Math.min(ay, by), Math.min(az, bz),
                Math.max(ax, bx), Math.max(ay, by), Math.max(az, bz));
    }

    // long: corners at both ends of the world would overflow an int
    public long sizeX() { return (long) x2 - x1 + 1; }
    public long sizeY() { return (long) y2 - y1 + 1; }
    public long sizeZ() { return (long) z2 - z1 + 1; }

    public long volume() { return Math.multiplyExact(Math.multiplyExact(sizeX(), sizeY()), sizeZ()); }

    /** The other box lies completely inside this one. */
    public boolean contains(BlockBox o) {
        return o.x1 >= x1 && o.x2 <= x2 && o.y1 >= y1 && o.y2 <= y2 && o.z1 >= z1 && o.z2 <= z2;
    }
}
