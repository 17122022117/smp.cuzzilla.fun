package fun.cuzzilla.smp.polish.core;

import java.util.List;

/**
 * Whose land a block is, for one world: asked by every flow of water, every piston and every hit in the game, so it is a
 * few comparisons over a short array and nothing else. Built new when a base changes. Squares never overlap.
 */
public final class BaseLand<T> {
    /** One square, borders included. */
    public record Plot<T>(int x1, int z1, int x2, int z2, T who) {}

    private final int[] at;                                   // x1 z1 x2 z2, x1 z1 x2 z2, ...
    private final Object[] who;

    public BaseLand(List<Plot<T>> plots) {
        at = new int[plots.size() * 4];
        who = new Object[plots.size()];
        int i = 0;
        for (Plot<T> p : plots) {
            who[i / 4] = p.who();
            at[i++] = p.x1();
            at[i++] = p.z1();
            at[i++] = p.x2();
            at[i++] = p.z2();
        }
    }

    /** Whose this column is, or null. */
    @SuppressWarnings("unchecked")
    public T at(int x, int z) {
        int[] a = at;
        for (int i = 0; i < a.length; i += 4)
            if (x >= a[i] && x <= a[i + 2] && z >= a[i + 1] && z <= a[i + 3]) return (T) who[i >> 2];
        return null;
    }

    public boolean empty() { return who.length == 0; }
}
