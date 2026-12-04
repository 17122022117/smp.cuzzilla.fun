package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.Sorter.Out;
import fun.cuzzilla.smp.polish.core.Sorter.Stack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SorterTest {
    @Test void mergesAndOrders() {
        List<Stack> in = Arrays.asList(new Stack(2, 10, 64, "b"), null, new Stack(1, 3, 16, "a"), new Stack(2, 60, 64, "b"),
                null, new Stack(1, 15, 16, "a"));
        List<Out> out = Sorter.sort(in).orElseThrow();
        assertEquals(Arrays.asList(new Out(1, 16), new Out(1, 2), new Out(2, 64), new Out(2, 6), null, null), out);
    }

    @Test void unstackablesStaySeparateAndStable() {
        List<Stack> in = Arrays.asList(new Stack(5, 1, 1, "sword"), new Stack(4, 1, 1, "sword"), null, new Stack(5, 1, 1, "sword"));
        // kinds 4 and 5 share a sort key: first appearance decides (5 came first)
        assertEquals(Arrays.asList(new Out(5, 1), new Out(5, 1), new Out(4, 1), null), Sorter.sort(in).orElseThrow());
    }

    @Test void emptyAndValidation() {
        assertEquals(Arrays.asList(null, null), Sorter.sort(Arrays.asList(null, null)).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> new Stack(1, 0, 64, "a"));
        assertThrows(IllegalArgumentException.class, () -> new Stack(1, 1, 0, "a"));
        assertThrows(IllegalArgumentException.class, () -> Sorter.sort(List.of(new Stack(1, 1, 64, "a"), new Stack(1, 1, 16, "a"))));
    }

    @Test void overfullInputIsRefusedNotTruncated() {
        // 3 slots claiming 200 of a 64-stack kind can't be laid out in 3 slots: refuse (never drop items)
        List<Stack> in = List.of(new Stack(1, 70, 64, "a"), new Stack(1, 70, 64, "a"), new Stack(1, 60, 64, "a"));
        assertTrue(Sorter.sort(in).isEmpty());
    }

    @Test void neverChangesTheItems() {
        Random r = new Random(1);
        for (int run = 0; run < 5000; run++) {
            int size = 1 + r.nextInt(54);
            int kinds = 1 + r.nextInt(8);
            int[] max = new int[kinds];
            for (int k = 0; k < kinds; k++) max[k] = new int[]{1, 16, 64}[r.nextInt(3)];
            List<Stack> in = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                if (r.nextInt(3) == 0) { in.add(null); continue; }
                int k = r.nextInt(kinds);
                in.add(new Stack(k, 1 + r.nextInt(max[k]), max[k], "k" + (k % 3)));
            }
            var res = Sorter.sort(in);
            assertTrue(res.isPresent(), "valid input always fits");
            List<Out> out = res.get();
            assertEquals(size, out.size());
            assertEquals(totals(in), totalsOut(out));
            for (Out o : out) if (o != null) assertTrue(o.amount() >= 1 && o.amount() <= max[o.kind()]);
            // all items first, then all empty slots
            boolean gap = false;
            for (Out o : out) { if (o == null) gap = true; else assertFalse(gap, "item after an empty slot"); }
            // sorting a sorted inventory changes nothing
            List<Stack> again = new ArrayList<>();
            for (Out o : out) again.add(o == null ? null : new Stack(o.kind(), o.amount(), max[o.kind()], "k" + (o.kind() % 3)));
            assertEquals(out, Sorter.sort(again).orElseThrow());
        }
    }

    private static Map<Integer, Integer> totals(List<Stack> l) {
        Map<Integer, Integer> m = new HashMap<>();
        for (Stack s : l) if (s != null) m.merge(s.kind(), s.amount(), Integer::sum);
        return m;
    }

    private static Map<Integer, Integer> totalsOut(List<Out> l) {
        Map<Integer, Integer> m = new HashMap<>();
        for (Out s : l) if (s != null) m.merge(s.kind(), s.amount(), Integer::sum);
        return m;
    }
}
