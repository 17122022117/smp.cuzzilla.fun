package fun.cuzzilla.smp.polish.core.plot;

import java.util.ArrayDeque;
import java.util.BitSet;

/**
 * //hollow: which blocks of a marked box are inside. FastAsyncWorldEdit's own hollows a box that fits its build exactly
 * down to nothing (it only knows the outside it can see within the box); here everything round the box is outside too.
 */
public final class Hollow {
    public interface Solid { boolean at(int x, int y, int z); }

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private final int sx, sy, sz;             // the box with one more layer all round

    private Hollow(int sizeX, int sizeY, int sizeZ) {
        sx = sizeX + 2;
        sy = sizeY + 2;
        sz = sizeZ + 2;
    }

    private int cell(int x, int y, int z) { return (y * sz + z) * sx + x; }

    public interface Each { void at(int x, int y, int z) throws Exception; }

    /** Calls {@code each} for every block further in than {@code thickness} (0 and 1: a wall one block thick); 0-based. */
    public static void inside(int sizeX, int sizeY, int sizeZ, int thickness, Solid solid, Each each) throws Exception {
        Hollow h = new Hollow(sizeX, sizeY, sizeZ);
        BitSet out = h.outside(solid);
        for (int i = 1; i < thickness; i++) if (!h.grow(out)) break;
        for (int y = 0; y < sizeY; y++) for (int z = 0; z < sizeZ; z++) for (int x = 0; x < sizeX; x++)
            if (!out.get(h.cell(x + 1, y + 1, z + 1)) && !h.touches(out, x + 1, y + 1, z + 1)) each.at(x, y, z);
    }

    /** The layer round the box, and everything not solid that it reaches. */
    private BitSet outside(Solid solid) {
        BitSet out = new BitSet(sx * sy * sz);
        ArrayDeque<Integer> next = new ArrayDeque<>();
        out.set(0);
        next.add(0);
        while (!next.isEmpty()) {
            int c = next.poll(), x = c % sx, z = c / sx % sz, y = c / sx / sz;
            for (int[] d : SIDES) {
                int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                int n = cell(nx, ny, nz);
                if (out.get(n)) continue;
                boolean round = nx == 0 || ny == 0 || nz == 0 || nx == sx - 1 || ny == sy - 1 || nz == sz - 1;
                if (!round && solid.at(nx - 1, ny - 1, nz - 1)) continue;
                out.set(n);
                next.add(n);
            }
        }
        return out;
    }

    private boolean grow(BitSet out) {
        BitSet more = new BitSet();
        for (int y = 1; y < sy - 1; y++) for (int z = 1; z < sz - 1; z++) for (int x = 1; x < sx - 1; x++) {
            int c = cell(x, y, z);
            if (!out.get(c) && touches(out, x, y, z)) more.set(c);
        }
        out.or(more);
        return !more.isEmpty();
    }

    private boolean touches(BitSet out, int x, int y, int z) {
        for (int[] d : SIDES) if (out.get(cell(x + d[0], y + d[1], z + d[2]))) return true;
        return false;
    }
}
