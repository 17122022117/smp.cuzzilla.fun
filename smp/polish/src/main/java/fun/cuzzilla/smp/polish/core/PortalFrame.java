package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

/**
 * A nether portal's block set (QoL batch 4 #2): flood fill in the portal's plane from one portal block. The key names
 * the portal by world, axis, lowest corner and size, so a frame rebuilt elsewhere (or bigger) never matches.
 */
public final class PortalFrame {
    /** Vanilla's biggest portal is 21×21 inside the frame. */
    public static final int MAX_BLOCKS = 21 * 21;

    @FunctionalInterface
    public interface IsPortal { boolean test(int x, int y, int z); }

    public record Frame(String world, char axis, int x, int y, int z, int width, int height, int blocks) {
        public String key() {
            return world + "|" + axis + "|" + x + "|" + y + "|" + z + "|" + width + "|" + height;
        }

        /** The middle of the bottom row (where a player arriving should be aimed). */
        public double[] centre() {
            double cx = axis == 'x' ? x + width / 2.0 : x + 0.5;
            double cz = axis == 'z' ? z + width / 2.0 : z + 0.5;
            return new double[] {cx, y, cz};
        }

        public static Frame parse(String key) {
            String[] p = key == null ? new String[0] : key.split("\\|");
            if (p.length != 7 || p[1].length() != 1 || (p[1].charAt(0) != 'x' && p[1].charAt(0) != 'z')) return null;
            try {
                int w = Integer.parseInt(p[5]), h = Integer.parseInt(p[6]);
                if (w < 1 || h < 1 || w > 21 || h > 21) return null;
                return new Frame(p[0], p[1].charAt(0), Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]), w, h, -1);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private PortalFrame() {}

    /** The portal containing (x, y, z) along `axis` ('x' or 'z'), or null if that is no portal block or it is too big. */
    public static Frame find(String world, int x, int y, int z, char axis, IsPortal portal) {
        if (!portal.test(x, y, z)) return null;
        Set<Long> seen = new HashSet<>();
        ArrayDeque<int[]> todo = new ArrayDeque<>();
        todo.add(new int[] {x, y, z});
        seen.add(pack(x, y, z));
        int minA = Integer.MAX_VALUE, maxA = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        while (!todo.isEmpty()) {
            int[] c = todo.poll();
            int a = axis == 'x' ? c[0] : c[2];
            minA = Math.min(minA, a); maxA = Math.max(maxA, a);
            minY = Math.min(minY, c[1]); maxY = Math.max(maxY, c[1]);
            if (seen.size() > MAX_BLOCKS) return null;
            int[][] next = axis == 'x'
                    ? new int[][] {{c[0] + 1, c[1], c[2]}, {c[0] - 1, c[1], c[2]}, {c[0], c[1] + 1, c[2]}, {c[0], c[1] - 1, c[2]}}
                    : new int[][] {{c[0], c[1], c[2] + 1}, {c[0], c[1], c[2] - 1}, {c[0], c[1] + 1, c[2]}, {c[0], c[1] - 1, c[2]}};
            for (int[] n : next) {
                if (seen.contains(pack(n[0], n[1], n[2])) || !portal.test(n[0], n[1], n[2])) continue;
                seen.add(pack(n[0], n[1], n[2]));
                todo.add(n);
            }
        }
        int bx = axis == 'x' ? minA : x, bz = axis == 'z' ? minA : z;
        return new Frame(world, axis, bx, minY, bz, maxA - minA + 1, maxY - minY + 1, seen.size());
    }

    /** True when the portal stored under `stored` is still there with the same corner, axis and size. */
    public static boolean intact(Frame stored, IsPortal portal) {
        if (stored == null) return false;
        Frame now = find(stored.world(), stored.x(), stored.y(), stored.z(), stored.axis(), portal);
        return now != null && now.key().equals(stored.key()) && now.blocks() == stored.width() * stored.height();
    }

    private static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }
}
