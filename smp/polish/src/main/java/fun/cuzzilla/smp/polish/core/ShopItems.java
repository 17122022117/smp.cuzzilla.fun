package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Chest shops: items as the pure core sees them (docs/CHEST-SHOPS-PLAN.md § 4). A {@link Stack} is an item kind (the
 * full item, every component: the adapter derives {@code kind} from the 1-count item serialized now), the 1-count
 * bytes, a count and the real max stack size. Two stacks of the same kind are the same item (isSimilar).
 * <p>
 * Every helper works on arrays of slots (null = empty) and never changes its input unless the name says so
 * ({@code take*}/{@code put*} change the array passed in: callers pass copies).
 */
public final class ShopItems {
    private ShopItems() {}

    /** One slot's contents. {@code one} = the item serialized at count 1 (opaque to the core). */
    public record Stack(String kind, byte[] one, int count, int max) {
        public Stack {
            if (kind == null || kind.isEmpty()) throw new IllegalArgumentException("kind");
            if (count < 1) throw new IllegalArgumentException("count " + count);
            if (max < 1) throw new IllegalArgumentException("max " + max);
        }

        public Stack withCount(int c) { return new Stack(kind, one, c, max); }

        public boolean same(Stack o) { return o != null && kind.equals(o.kind); }

        @Override public boolean equals(Object o) {
            return o instanceof Stack s && s.kind.equals(kind) && s.count == count && s.max == max;
        }

        @Override public int hashCode() { return kind.hashCode() * 31 + count; }

        @Override public String toString() { return count + "x" + kind; }
    }

    public static Stack[] copy(Stack[] a) {
        return a == null ? null : Arrays.copyOf(a, a.length);
    }

    /** Is every slot empty? */
    public static boolean empty(Stack[] a) {
        for (Stack s : a) if (s != null) return false;
        return true;
    }

    /** How many of this kind the slots hold. */
    public static long count(Stack[] a, String kind) {
        long n = 0;
        for (Stack s : a) if (s != null && s.kind.equals(kind)) n += s.count;
        return n;
    }

    /** Total items in the slots (any kind). */
    public static long total(Stack[] a) {
        long n = 0;
        for (Stack s : a) if (s != null) n += s.count;
        return n;
    }

    /** The cap of one slot for this item: its own max stack size (never above 99, the inventory's slot cap). */
    static int cap(Stack s) {
        return Math.min(99, s.max);
    }

    /** How many items of {@code proto}'s kind would fit (partial stacks of that kind + empty slots). */
    public static long room(Stack[] a, Stack proto) {
        long r = 0;
        int cap = cap(proto);
        for (Stack s : a) {
            if (s == null) r += cap;
            else if (s.kind.equals(proto.kind) && s.count < cap) r += cap - s.count;
        }
        return r;
    }

    /**
     * Puts n of proto's kind into the slots (partial stacks first, in slot order, then empty slots in slot order).
     * Changes {@code a}. Returns how many did NOT fit (0 = all went in).
     */
    public static long put(Stack[] a, Stack proto, long n) {
        int cap = cap(proto);
        for (int i = 0; i < a.length && n > 0; i++) {
            Stack s = a[i];
            if (s != null && s.kind.equals(proto.kind) && s.count < cap) {
                int add = (int) Math.min(n, cap - s.count);
                a[i] = s.withCount(s.count + add);
                n -= add;
            }
        }
        for (int i = 0; i < a.length && n > 0; i++) {
            if (a[i] == null) {
                int add = (int) Math.min(n, cap);
                a[i] = proto.withCount(add);
                n -= add;
            }
        }
        return n;
    }

    /**
     * Takes n of this kind out of the slots, smallest stacks first (frees slots soonest), ties in {@code order}.
     * Changes {@code a}. Returns how many could NOT be taken (0 = all).
     */
    public static long take(Stack[] a, String kind, long n, int[] order) {
        List<Integer> slots = new ArrayList<>();
        for (int i : order) if (i < a.length && a[i] != null && a[i].kind.equals(kind)) slots.add(i);
        int[] rank = new int[a.length];
        for (int r = 0; r < order.length; r++) if (order[r] < a.length) rank[order[r]] = r;
        slots.sort(Comparator.<Integer>comparingInt(i -> a[i].count).thenComparingInt(i -> rank[i]));
        for (int i : slots) {
            if (n <= 0) break;
            Stack s = a[i];
            int t = (int) Math.min(n, s.count);
            a[i] = s.count == t ? null : s.withCount(s.count - t);
            n -= t;
        }
        return n;
    }

    /** Slot order 0..n-1. */
    public static int[] natural(int n) {
        int[] o = new int[n];
        for (int i = 0; i < n; i++) o[i] = i;
        return o;
    }

    /** A player's 36 storage slots, main inventory (9-35) before the hotbar (0-8): payment leaves the hotbar last. */
    public static final int[] PLAYER_TAKE_ORDER;
    static {
        PLAYER_TAKE_ORDER = new int[36];
        for (int i = 0; i < 27; i++) PLAYER_TAKE_ORDER[i] = 9 + i;
        for (int i = 0; i < 9; i++) PLAYER_TAKE_ORDER[27 + i] = i;
    }

    /** Count per kind over any number of slot arrays (single stacks allowed as 1-element arrays). */
    public static Map<String, Long> tally(Stack[]... arrays) {
        Map<String, Long> m = new TreeMap<>();
        for (Stack[] a : arrays) {
            if (a == null) continue;
            for (Stack s : a) if (s != null) m.merge(s.kind, (long) s.count, Long::sum);
        }
        m.values().removeIf(v -> v == 0);
        return m;
    }

    /** Same slots, same kinds, same counts. */
    public static boolean sameSlots(Stack[] a, Stack[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] == null ? b[i] != null : !a[i].equals(b[i])) return false;
        }
        return true;
    }
}
