package fun.cuzzilla.smp.polish.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Is an animal shut in? (animal stacking, DECISIONS.md § Animals that stand together). Walks every spot the animal could
 * get to from where it stands: one block up, any drop down, across water. When it runs out of spots before {@code max},
 * the animal is in a pen. Whatever is unclear (an unloaded chunk, a hole without a floor) counts as a way out, so a
 * mistake always means "not a pen" and nothing merges.
 */
public final class PenFill {
    /** The blocks, as an animal meets them. */
    public interface Grid {
        /** How high the block stands in its cell, in sixteenths: 0 nothing in the way, 16 a full block, 24 a fence, -1 not loaded. */
        int top(int x, int y, int z);

        /** Water or lava: an animal swims on it instead of falling through. */
        boolean fluid(int x, int y, int z);
    }

    /** A spot to stand on: the cell its feet are in. */
    public record Cell(int x, int y, int z) {}

    /** closed: nothing leads out. cells: every spot reached, nearest first (also when not closed, up to the limit). */
    public record Pen(boolean closed, List<Cell> cells) {}

    /** Animals that belong together: those of one closed pen, or one that can get out. who: their places in the list. */
    public record Group(boolean closed, List<Integer> who) {}

    /** A mob's jump, in sixteenths (1.25 blocks). */
    static final int JUMP = 20;
    private static final int DEEPEST = 64;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private final Grid grid;
    private final boolean tall;
    private final int max;
    private final Set<Cell> seen = new HashSet<>();
    private final ArrayDeque<Cell> todo = new ArrayDeque<>();
    private boolean open;

    private PenFill(Grid grid, boolean tall, int max) {
        this.grid = grid;
        this.tall = tall;
        this.max = max;
    }

    /** tall: needs two free cells (a cow; not a chicken). */
    public static Pen fill(Grid grid, int x, int y, int z, boolean tall, int max) {
        return fill(grid, new Cell(x, y, z), tall, max, Set.of());
    }

    /** away: spots known to lead out; getting to one is getting away. */
    private static Pen fill(Grid grid, Cell from, boolean tall, int max, Set<Cell> away) {
        PenFill f = new PenFill(grid, tall, max);
        List<Cell> cells = new ArrayList<>();
        f.reach(from);
        while (!f.todo.isEmpty()) {
            Cell c = f.todo.poll();
            cells.add(c);
            if (cells.size() > max || away.contains(c)) f.open = true;
            if (f.open) break;
            f.around(c);
        }
        return new Pen(!f.open, List.copyOf(cells));
    }

    /**
     * Who is shut in with whom, each standing on its spot. Whatever can be walked to inside a closed pen is shut in too. A way
     * <em>in</em> is no way out, though: one that stands on the gate reaches both sides and gets away, those inside don't.
     */
    public static List<Group> groups(Grid grid, List<Cell> spots, boolean tall, int max) {
        List<Group> out = new ArrayList<>();
        Set<Cell> away = new HashSet<>();                       // (so a herd in a field isn't a whole walk for each of them)
        boolean[] done = new boolean[spots.size()];
        for (int i = 0; i < done.length; i++) {
            if (done[i]) continue;
            Pen pen = fill(grid, spots.get(i), tall, max, away);
            if (!pen.closed) {
                away.add(spots.get(i));
                out.add(new Group(false, List.of(i)));
                continue;
            }
            Set<Cell> cells = new HashSet<>(pen.cells);
            List<Integer> who = new ArrayList<>();
            for (int j = i; j < done.length; j++)
                if (!done[j] && cells.contains(spots.get(j))) {
                    who.add(j);
                    done[j] = true;
                }
            out.add(new Group(true, who));
        }
        return out;
    }

    public interface Free {
        boolean at(int x, int z);
    }

    /** The cell an animal at x, z stands in: the one under its middle, or, when a fence fills that one, the nearest free one. */
    public static Cell standing(double x, double z, int y, Free free) {
        int cx = (int) Math.floor(x), cz = (int) Math.floor(z);
        if (free.at(cx, cz)) return new Cell(cx, y, cz);
        Cell best = new Cell(cx, y, cz);
        double near = 0.5 * 0.5;                                // (further away and it can't be standing there)
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) {
                double ox = dx == 0 ? 0 : dx > 0 ? cx + 1 - x : x - cx, oz = dz == 0 ? 0 : dz > 0 ? cz + 1 - z : z - cz;
                double d = ox * ox + oz * oz;
                if ((dx | dz) != 0 && d < near && free.at(cx + dx, cz + dz)) {
                    near = d;
                    best = new Cell(cx + dx, y, cz + dz);
                }
            }
        return best;
    }

    private void reach(Cell c) {
        if (seen.add(c)) todo.add(c);
    }

    private int top(int x, int y, int z) {
        int t = grid.top(x, y, z);
        if (t < 0) open = true;
        return Math.max(t, 0);
    }

    private void around(Cell c) {
        boolean wet = grid.fluid(c.x, c.y, c.z);
        if (wet && grid.fluid(c.x, c.y + 1, c.z)) reach(new Cell(c.x, c.y + 1, c.z));       // up to the surface
        int stand = c.y * 16 + (wet ? 14 : footing(c));
        for (int[] s : SIDES) side(c.x + s[0], c.y, c.z + s[1], stand);
    }

    /** How high above its cell's floor an animal stands there: on a slab, on a carpet, on the top half of a fence below. */
    private int footing(Cell c) {
        return Math.max(top(c.x, c.y, c.z), top(c.x, c.y - 1, c.z) - 16);
    }

    private void side(int x, int y, int z, int stand) {
        int t = top(x, y, z);
        if (open) return;
        if (t >= 16) {                                          // something to get on top of
            int up = Math.max(t, 16 + top(x, y + 1, z));
            if (up >= 32 || y * 16 + up - stand > JUMP || !head(x, y + 1, z)) return;
            reach(new Cell(x, y + 1, z));
            return;
        }
        if (!head(x, y, z)) return;
        int down = y;
        while (top(x, down, z) == 0 && top(x, down - 1, z) < 16 && !grid.fluid(x, down, z)) {
            if (open || y - down >= DEEPEST) {
                open = true;
                return;
            }
            down--;
        }
        reach(new Cell(x, down, z));
    }

    private boolean head(int x, int y, int z) {
        return !tall || top(x, y + 1, z) == 0;
    }
}
