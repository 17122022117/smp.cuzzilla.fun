package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Inventory sorting without a server. Slots hold stacks of "kinds"; a kind is a set of items that may merge (same
 * type AND identical data: the caller decides with ItemStack#isSimilar). Sorting merges each kind into as few full
 * stacks as its max stack size allows and orders kinds by {@code order} (then by first appearance, so it's stable).
 * The multiset of items never changes: that is the dupe-safety property, and it is property-tested.
 */
public final class Sorter {
    /** One occupied slot: which kind, how many, max per stack, and the sort key of the kind. */
    public record Stack(int kind, int amount, int maxStack, String order) {
        public Stack {
            if (amount <= 0 || maxStack <= 0) throw new IllegalArgumentException("amount and maxStack must be positive");
        }
    }

    /** A sorted slot: the kind and the amount (null slots = empty). */
    public record Out(int kind, int amount) {}

    private Sorter() {}

    /**
     * @param slots current slots (null = empty), size = the area being sorted
     * @return new slots of the same size; null = empty. Empty if the result wouldn't fit (can't happen when the
     *         input was valid, since merging only frees slots; guarded anyway).
     */
    public static java.util.Optional<List<Out>> sort(List<Stack> slots) {
        Map<Integer, long[]> total = new LinkedHashMap<>();      // kind → {amount, maxStack}
        Map<Integer, String> order = new LinkedHashMap<>();
        for (Stack s : slots) {
            if (s == null) continue;
            long[] t = total.computeIfAbsent(s.kind(), k -> new long[]{0, s.maxStack()});
            if (t[1] != s.maxStack()) throw new IllegalArgumentException("kind " + s.kind() + " has two max stack sizes");
            t[0] += s.amount();
            order.putIfAbsent(s.kind(), s.order());
        }
        List<Integer> kinds = new ArrayList<>(total.keySet());
        List<Integer> firstSeen = new ArrayList<>(kinds);
        kinds.sort(Comparator.comparing((Integer k) -> order.get(k)).thenComparingInt(firstSeen::indexOf));
        List<Out> out = new ArrayList<>();
        for (int k : kinds) {
            long left = total.get(k)[0];
            int max = (int) total.get(k)[1];
            while (left > 0) {
                int n = (int) Math.min(left, max);
                out.add(new Out(k, n));
                left -= n;
            }
        }
        if (out.size() > slots.size()) return java.util.Optional.empty();
        while (out.size() < slots.size()) out.add(null);
        return java.util.Optional.of(out);
    }
}
