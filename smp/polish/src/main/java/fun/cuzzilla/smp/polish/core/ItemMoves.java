package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Item movers without a server (QoL batch 4: crafting grid buttons, quick-stack). Slots hold stacks of "kinds" like
 * {@link Sorter}: the caller decides what may merge (ItemStack#isSimilar) and numbers the kinds. Every plan only moves
 * items between the slots it was given: the multiset of (kind, amount) never changes. That is the dupe-safety
 * property, and it is property-tested (ItemMovesTest).
 */
public final class ItemMoves {
    /** One occupied slot: which kind, how many, max per stack (null slots = empty). */
    public record Slot(int kind, int amount, int max) {
        public Slot {
            if (amount <= 0 || max <= 0) throw new IllegalArgumentException("amount and max must be positive");
        }

        Slot with(int n) {
            return new Slot(kind, n, max);
        }
    }

    private ItemMoves() {}

    /**
     * Puts up to {@code amount} of {@code kind} into {@code targets} (in place): partial stacks of that kind first, then
     * empty slots when {@code useEmpty}. A target stack never grows past max (an oversized stack is left as it is).
     * @return what didn't fit
     */
    static int fill(List<Slot> targets, int kind, int amount, int max, boolean useEmpty) {
        for (int i = 0; i < targets.size() && amount > 0; i++) {
            Slot t = targets.get(i);
            if (t == null || t.kind() != kind || t.amount() >= t.max()) continue;
            int n = Math.min(amount, t.max() - t.amount());
            targets.set(i, t.with(t.amount() + n));
            amount -= n;
        }
        if (!useEmpty) return amount;
        for (int i = 0; i < targets.size() && amount > 0; i++) {
            if (targets.get(i) != null) continue;
            int n = Math.min(amount, max);
            targets.set(i, new Slot(kind, n, max));
            amount -= n;
        }
        return amount;
    }

    // ------------------------------------------------------------------ crafting grid

    /** The grid turned 90° clockwise (w = 2 or 3, slots row by row): whole stacks move, nothing merges. */
    public static List<Slot> rotate(List<Slot> grid, int w) {
        if (grid.size() != w * w) throw new IllegalArgumentException("grid is not " + w + "x" + w);
        Slot[] out = new Slot[grid.size()];
        for (int r = 0; r < w; r++) {
            for (int c = 0; c < w; c++) {
                out[r * w + c] = grid.get((w - 1 - c) * w + r);       // new (r, c) = old (w-1-c, r)
            }
        }
        return Arrays.asList(out);
    }

    /**
     * Each kind spread evenly over the slots that already hold it; the remainder goes one by one to its slots from the
     * first (left to right, top to bottom). Empty slots stay empty.
     */
    public static List<Slot> spread(List<Slot> grid) {
        Map<Integer, int[]> total = new LinkedHashMap<>();         // kind -> {amount, slots}
        for (Slot s : grid) {
            if (s == null) continue;
            int[] t = total.computeIfAbsent(s.kind(), k -> new int[2]);
            t[0] += s.amount();
            t[1]++;
        }
        Map<Integer, Integer> seen = new LinkedHashMap<>();
        List<Slot> out = new ArrayList<>(grid.size());
        for (Slot s : grid) {
            if (s == null) { out.add(null); continue; }
            int[] t = total.get(s.kind());
            int i = seen.merge(s.kind(), 1, Integer::sum) - 1;
            int n = t[0] / t[1] + (i < t[0] % t[1] ? 1 : 0);
            out.add(n == 0 ? null : s.with(n));                     // fewer items than slots: the last ones empty
        }
        return out;
    }

    /** A grid and an inventory after a move. */
    public record Moved(List<Slot> grid, List<Slot> inv) {}

    /**
     * Moves the grid into the inventory (given in fill order, like a shift-click: main then hotbar): each stack fills
     * partial stacks of its kind first, then empty slots. Whatever doesn't fit stays in its grid slot.
     */
    public static Moved clear(List<Slot> grid, List<Slot> inv) {
        List<Slot> g = new ArrayList<>(grid), v = new ArrayList<>(inv);
        for (int i = 0; i < g.size(); i++) {
            Slot s = g.get(i);
            if (s == null) continue;
            int left = fill(v, s.kind(), s.amount(), s.max(), true);
            g.set(i, left == 0 ? null : s.with(left));
        }
        return new Moved(g, v);
    }

    // ------------------------------------------------------------------ quick-stack

    /** Source slots and containers after a quick-stack, and how many items went into each container. */
    public record Stacked(List<Slot> source, List<List<Slot>> containers, int[] itemsInto, int stacksMoved) {
        public int containersFilled() {
            int n = 0;
            for (int x : itemsInto) if (x > 0) n++;
            return n;
        }
    }

    /**
     * Quick-stack: every source stack whose kind a container ALREADY holds (before this move) goes there: partial
     * stacks of that kind in every such container first (containers in the given order: nearest first), then their
     * empty slots. A kind no container holds stays put. {@code accepts(container, kind)} can refuse a kind (a shulker
     * box never takes a shulker box).
     */
    public static Stacked quickStack(List<Slot> source, List<List<Slot>> containers, BiPredicate<Integer, Integer> accepts) {
        List<Slot> src = new ArrayList<>(source);
        List<List<Slot>> cs = new ArrayList<>();
        List<Set<Integer>> holds = new ArrayList<>();
        for (List<Slot> c : containers) {
            cs.add(new ArrayList<>(c));
            Set<Integer> h = new HashSet<>();
            for (Slot s : c) if (s != null) h.add(s.kind());
            holds.add(h);
        }
        int[] into = new int[cs.size()];
        int stacks = 0;
        for (int i = 0; i < src.size(); i++) {
            Slot s = src.get(i);
            if (s == null) continue;
            int left = s.amount();
            for (int pass = 0; pass < 2 && left > 0; pass++) {
                for (int c = 0; c < cs.size() && left > 0; c++) {
                    if (!holds.get(c).contains(s.kind()) || !accepts.test(c, s.kind())) continue;
                    int before = left;
                    left = fill(cs.get(c), s.kind(), left, s.max(), pass == 1);
                    into[c] += before - left;
                }
            }
            if (left != s.amount()) {
                stacks++;
                src.set(i, left == 0 ? null : s.with(left));
            }
        }
        return new Stacked(src, cs, into, stacks);
    }

    // ------------------------------------------------------------------ checks

    /** kind -> total amount over any number of slot lists (the conservation check). */
    @SafeVarargs
    public static Map<Integer, Long> totals(List<Slot>... lists) {
        Map<Integer, Long> t = new java.util.TreeMap<>();
        for (List<Slot> l : lists) for (Slot s : l) if (s != null) t.merge(s.kind(), (long) s.amount(), Long::sum);
        return t;
    }
}
