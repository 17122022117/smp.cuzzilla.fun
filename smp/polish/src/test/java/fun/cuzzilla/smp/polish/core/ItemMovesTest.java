package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ItemMoves.Slot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ItemMovesTest {
    private static Slot s(int kind, int n) { return new Slot(kind, n, 64); }
    private static Slot one(int kind) { return new Slot(kind, 1, 1); }

    @Test void rotatesThreeByThreeClockwise() {
        // a b c      g d a
        // d e f  ->  h e b
        // g h i      i f c
        List<Slot> g = Arrays.asList(s(1, 1), s(2, 1), s(3, 1), s(4, 1), s(5, 1), s(6, 1), s(7, 1), s(8, 1), s(9, 1));
        List<Slot> r = ItemMoves.rotate(g, 3);
        assertEquals(List.of(7, 4, 1, 8, 5, 2, 9, 6, 3), r.stream().map(Slot::kind).toList());
        List<Slot> back = ItemMoves.rotate(ItemMoves.rotate(ItemMoves.rotate(r, 3), 3), 3);
        assertEquals(g, back, "four turns = the start");
    }

    @Test void rotatesTwoByTwoAndKeepsHoles() {
        List<Slot> g = Arrays.asList(s(1, 5), null, s(2, 3), null);     // a . / b .
        assertEquals(Arrays.asList(s(2, 3), s(1, 5), null, null), ItemMoves.rotate(g, 2));   // b a / . .
        assertThrows(IllegalArgumentException.class, () -> ItemMoves.rotate(g, 3));
    }

    @Test void spreadsEvenlyWithTheRemainderFromTheFirstSlot() {
        List<Slot> g = Arrays.asList(s(1, 10), s(1, 0 + 1), null, s(2, 7), s(1, 0 + 1), null, null, s(2, 1), null);
        List<Slot> r = ItemMoves.spread(g);
        // kind 1: 12 over 3 slots = 4 each; kind 2: 8 over 2 = 4 each
        assertEquals(Arrays.asList(s(1, 4), s(1, 4), null, s(2, 4), s(1, 4), null, null, s(2, 4), null), r);
        List<Slot> odd = ItemMoves.spread(Arrays.asList(s(1, 10), s(1, 1), s(1, 1), s(1, 1)));   // 13 over 4
        assertEquals(List.of(4, 3, 3, 3), odd.stream().map(Slot::amount).toList());
    }

    @Test void clearFillsPartialStacksFirstAndKeepsWhatDoesNotFit() {
        List<Slot> grid = Arrays.asList(s(1, 40), s(2, 64), null, s(3, 5));
        List<Slot> inv = Arrays.asList(s(1, 60), null, s(9, 64));
        ItemMoves.Moved m = ItemMoves.clear(grid, inv);
        // kind 1: 4 into the partial 60, 36 into the empty slot; kind 2 and 3: no room left -> stay in the grid
        assertEquals(Arrays.asList(s(1, 64), s(1, 36), s(9, 64)), m.inv());
        assertEquals(Arrays.asList(null, s(2, 64), null, s(3, 5)), m.grid());
        assertEquals(ItemMoves.totals(grid, inv), ItemMoves.totals(m.grid(), m.inv()));
    }

    @Test void clearIntoAFullInventoryMovesNothing() {
        List<Slot> grid = Arrays.asList(one(4), s(1, 3));
        List<Slot> inv = Arrays.asList(s(2, 64), s(3, 64));
        ItemMoves.Moved m = ItemMoves.clear(grid, inv);
        assertEquals(grid, m.grid());
        assertEquals(inv, m.inv());
    }

    @Test void quickStackOnlyIntoContainersThatAlreadyHoldTheKind() {
        List<Slot> src = Arrays.asList(s(1, 30), s(2, 10), s(3, 5), null);
        List<Slot> a = Arrays.asList(s(1, 50), null, null);           // holds 1
        List<Slot> b = Arrays.asList(s(2, 64), s(1, 60), null);      // holds 1 and 2 (2 is full)
        ItemMoves.Stacked r = ItemMoves.quickStack(src, List.of(a, b), (c, k) -> true);
        // kind 1 (30): partial stacks first: a +14 (64), b +4 (64); then empties: a gets 12
        assertEquals(Arrays.asList(s(1, 64), s(1, 12), null), r.containers().get(0));
        // kind 2 (10): b's own empty slot
        assertEquals(Arrays.asList(s(2, 64), s(1, 64), s(2, 10)), r.containers().get(1));
        assertEquals(Arrays.asList(null, null, s(3, 5), null), r.source(), "kind 3 is in no container: it stays");
        assertArrayEquals(new int[]{26, 14}, r.itemsInto());
        assertEquals(2, r.stacksMoved());
        assertEquals(2, r.containersFilled());
    }

    @Test void quickStackRespectsWhatAContainerAccepts() {
        List<Slot> src = List.of(one(7));
        List<Slot> box = Arrays.asList(one(7), null);
        ItemMoves.Stacked r = ItemMoves.quickStack(src, List.of(box), (c, k) -> k != 7);
        assertEquals(src, r.source());
        assertEquals(0, r.stacksMoved());
    }

    @Test void neverChangesTheItems() {
        Random r = new Random(4);
        for (int run = 0; run < 4000; run++) {
            int kinds = 1 + r.nextInt(6);
            int[] max = new int[kinds];
            for (int k = 0; k < kinds; k++) max[k] = new int[]{1, 16, 64}[r.nextInt(3)];
            int w = r.nextBoolean() ? 2 : 3;
            List<Slot> grid = random(r, w * w, kinds, max);
            List<Slot> inv = random(r, 36, kinds, max);
            Map<Integer, Long> before = ItemMoves.totals(grid, inv);

            assertEquals(ItemMoves.totals(grid), ItemMoves.totals(ItemMoves.rotate(grid, w)));
            List<Slot> sp = ItemMoves.spread(grid);
            assertEquals(ItemMoves.totals(grid), ItemMoves.totals(sp));
            for (Slot x : sp) if (x != null) assertTrue(x.amount() <= x.max(), "spread past a max stack");
            for (int i = 0; i < grid.size(); i++) assertEquals(grid.get(i) == null, sp.get(i) == null, "spread used a new slot");

            ItemMoves.Moved m = ItemMoves.clear(grid, inv);
            assertEquals(before, ItemMoves.totals(m.grid(), m.inv()));
            for (Slot x : m.inv()) if (x != null) assertTrue(x.amount() <= x.max());

            List<List<Slot>> cs = new ArrayList<>();
            int n = r.nextInt(4);
            for (int c = 0; c < n; c++) cs.add(random(r, 27, kinds, max));
            ItemMoves.Stacked q = ItemMoves.quickStack(inv, cs, (c, k) -> (c + k) % 5 != 0);
            List<List<Slot>> all = new ArrayList<>(cs);
            all.add(inv);
            List<List<Slot>> after = new ArrayList<>(q.containers());
            after.add(q.source());
            assertEquals(ItemMoves.totals(all.toArray(List[]::new)), ItemMoves.totals(after.toArray(List[]::new)));
            long moved = 0;
            for (int x : q.itemsInto()) moved += x;
            long srcBefore = ItemMoves.totals(inv).values().stream().mapToLong(Long::longValue).sum();
            long srcAfter = ItemMoves.totals(q.source()).values().stream().mapToLong(Long::longValue).sum();
            assertEquals(srcBefore - srcAfter, moved, "itemsInto must count exactly what left the source");
        }
    }

    private static List<Slot> random(Random r, int size, int kinds, int[] max) {
        List<Slot> l = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            if (r.nextInt(3) == 0) { l.add(null); continue; }
            int k = r.nextInt(kinds);
            l.add(new Slot(k, 1 + r.nextInt(max[k]), max[k]));
        }
        return l;
    }
}
