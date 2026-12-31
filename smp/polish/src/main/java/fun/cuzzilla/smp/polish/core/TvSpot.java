package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a standing TV is: its blocks, one block thick (docs/TV-PLAN.md). {@code x y z} is the bottom block at the
 * viewer's left; {@code face} is the way the screen looks.
 */
public record TvSpot(String world, int x, int y, int z, Face face, int w, int h) {
    /** The way a screen looks, and the way from its left to its right as somebody in front of it sees it. */
    public enum Face {
        NORTH(0, -1, -1, 0), SOUTH(0, 1, 1, 0), EAST(1, 0, 0, -1), WEST(-1, 0, 0, 1);
        public final int nx, nz, rx, rz;
        Face(int nx, int nz, int rx, int rz) { this.nx = nx; this.nz = nz; this.rx = rx; this.rz = rz; }
    }

    public record Cell(int x, int y, int z) {}

    public TvSpot {
        if (w < 1 || h < 1 || w > 32 || h > 32) throw new IllegalArgumentException("size " + w + "x" + h);
    }

    /** A TV of this size with its bottom middle at a block (an even width leans one to the viewer's right). */
    public static TvSpot at(String world, int x, int y, int z, Face f, int w, int h) {
        int left = (w - 1) / 2;
        return new TvSpot(world, x - f.rx * left, y, z - f.rz * left, f, w, h);
    }

    /** The block it was put down on: the bottom middle. */
    public Cell foot() {
        int left = (w - 1) / 2;
        return new Cell(x + face.rx * left, y, z + face.rz * left);
    }

    /** The same TV in another size: the foot stays where it is. */
    public TvSpot resized(int nw, int nh) {
        Cell f = foot();
        return at(world, f.x, f.y, f.z, face, nw, nh);
    }

    public List<Cell> cells() {
        List<Cell> l = new ArrayList<>(w * h);
        for (int v = 0; v < h; v++) for (int u = 0; u < w; u++) l.add(new Cell(x + face.rx * u, y + v, z + face.rz * u));
        return l;
    }

    public boolean has(int bx, int by, int bz) {
        int u = (bx - x) * face.rx + (bz - z) * face.rz, off = (bx - x) * face.nx + (bz - z) * face.nz;
        return off == 0 && u >= 0 && u < w && by >= y && by < y + h;
    }

    public boolean overlaps(TvSpot o) {
        if (!world.equals(o.world)) return false;
        for (Cell c : cells()) if (o.has(c.x, c.y, c.z)) return true;
        return false;
    }

    /** The middle of the screen's front. */
    public double midX() { return x + 0.5 + face.rx * (w - 1) / 2.0; }
    public double midY() { return y + h / 2.0; }
    public double midZ() { return z + 0.5 + face.rz * (w - 1) / 2.0; }

    /** Somebody at this spot is on the side the picture is on. */
    public boolean inFront(double px, double pz) { return (px - midX()) * face.nx + (pz - midZ()) * face.nz > 0; }
}
