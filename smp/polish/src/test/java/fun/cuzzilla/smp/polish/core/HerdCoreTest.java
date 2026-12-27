package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Animal stacking: what a pen is (PenFill), who joins whom, whom damage meets, eggs and grazing (HerdRules). */
class HerdCoreTest {
    /** Maps drawn from above; ground at y=0, animals walk at y=1. '#' fence, 'B' a block, 'W' two blocks, 's' slab,
     *  '~' water in the ground, 'o' a hole without a floor, '?' not loaded, 'd' ground one lower, 'D' three lower. */
    private static PenFill.Grid grid(String... rows) {
        return new PenFill.Grid() {
            char at(int x, int z) {
                return z < 0 || z >= rows.length || x < 0 || x >= rows[z].length() ? ' ' : rows[z].charAt(x);
            }

            @Override public int top(int x, int y, int z) {
                char c = at(x, z);
                if (c == '?') return -1;
                int floor = switch (c) { case 'o' -> -1000; case 'd' -> -1; case 'D' -> -3; case '~' -> -4; default -> 0; };
                if (y <= floor) return 16;
                if (y == 1) return switch (c) { case '#' -> 24; case 'B', 'W', 'F' -> 16; case 's' -> 8; default -> 0; };
                if (y == 2) return switch (c) { case 'W' -> 16; case 'F' -> 24; default -> 0; };
                return y == 3 && c == 'r' ? 16 : 0;
            }

            @Override public boolean fluid(int x, int y, int z) {
                return at(x, z) == '~' && y <= 0 && y > -4;
            }
        };
    }

    private static PenFill.Pen fill(int x, int z, String... rows) {
        return PenFill.fill(grid(rows), x, 1, z, true, 100);
    }

    @Test
    void aFencedPenIsClosedAndListsItsSpots() {
        var p = fill(1, 1, "#####", "#   #", "#   #", "#####");
        assertTrue(p.closed());
        assertEquals(6, p.cells().size());
        assertEquals(new PenFill.Cell(1, 1, 1), p.cells().getFirst());
    }

    @Test
    void anOpenGateOrAFieldIsNotAPen() {
        assertFalse(fill(1, 1, "#####", "#    ", "#   #", "#####").closed());
        assertFalse(fill(0, 0, " ").closed());
    }

    @Test
    void aPenBiggerThanTheLimitIsNotOne() {
        assertFalse(PenFill.fill(grid("#######", "#     #", "#######"), 1, 1, 1, true, 4).closed());
        assertTrue(PenFill.fill(grid("#######", "#     #", "#######"), 1, 1, 1, true, 5).closed());
    }

    @Test
    void oneBlockIsAStepTwoAreAWall() {
        assertFalse(fill(1, 1, "BBB", "B B", "BBB").closed());
        assertTrue(fill(1, 1, "WWW", "W W", "WWW").closed());
        assertTrue(fill(1, 1, "FFF", "F F", "FFF").closed(), "a fence on top of a block");
    }

    @Test
    void fromASlabAFenceIsLowEnoughToJump() {
        assertFalse(fill(1, 1, "###", "#s#", "###").closed());
    }

    @Test
    void aDropIsAWayOutUnlessThePitIsClosedToo() {
        assertFalse(fill(1, 1, "#####", "#  d ", "#####").closed());
        var pit = fill(1, 1, "#####", "#  D#", "#####");
        assertTrue(pit.closed());
        assertEquals(new PenFill.Cell(3, -2, 1), pit.cells().getLast());
        assertTrue(PenFill.fill(grid("     ", " D   ", "     "), 1, -2, 1, true, 100).closed(), "from the bottom of a pit nothing leads out");
    }

    @Test
    void theUnknownIsAWayOut() {
        assertFalse(fill(1, 1, "###", "# ?", "###").closed(), "not loaded");
        assertFalse(fill(1, 1, "###", "# o", "###").closed(), "no floor");
    }

    @Test
    void waterIsSwumAcross() {
        assertFalse(fill(2, 2, "      ", " ~~~  ", " ~ ~  ", " ~~~  ").closed(), "a moat is no fence");
        assertTrue(fill(1, 1, "#####", "# ~~#", "#####").closed(), "a pond inside a fence is fine");
        var deep = PenFill.fill(grid("###", "#~#", "###"), 1, -2, 1, true, 100);
        assertTrue(deep.cells().contains(new PenFill.Cell(1, 0, 1)), "it comes up to the surface");
    }

    @Test
    void aLowRoofStopsACowNotAChicken() {
        PenFill.Grid low = new PenFill.Grid() {
            @Override public int top(int x, int y, int z) {
                if (y <= 0) return 16;
                if (z != 0 || x < 0) return y <= 3 ? 16 : 0;
                return x >= 1 && y == 2 ? 16 : 0;
            }
            @Override public boolean fluid(int x, int y, int z) { return false; }
        };
        assertTrue(PenFill.fill(low, 0, 1, 0, true, 50).closed());
        assertFalse(PenFill.fill(low, 0, 1, 0, false, 50).closed());
    }

    private static HerdRules.One one(int id, int size, double x) {
        return new HerdRules.One(id, size, true, x, 0, 0);
    }

    @Test
    void aFewAnimalsStayApart() {
        var four = List.of(one(0, 1, 0), one(1, 1, 0), one(2, 1, 0), one(3, 1, 0));
        assertEquals(List.of(), HerdRules.joins(four, 5, 32, 4));
        assertEquals(3, HerdRules.joins(four, 4, 32, 4).size());
    }

    @Test
    void aStackTakesInEvenOne() {
        assertEquals(List.of(new HerdRules.Join(7, 3)), HerdRules.joins(List.of(one(3, 1, 1), one(7, 2, 0)), 5, 32, 4));
    }

    @Test
    void whoeverWasJustBotheredWaits() {
        var l = List.of(one(0, 5, 0), new HerdRules.One(1, 1, false, 0, 0, 0));
        assertEquals(List.of(), HerdRules.joins(l, 5, 32, 4));
        var fresh = List.of(one(0, 1, 0), one(1, 1, 0), one(2, 1, 0), one(3, 1, 0), new HerdRules.One(4, 1, false, 0, 0, 0));
        assertEquals(List.of(), HerdRules.joins(fresh, 5, 32, 4), "the bothered one doesn't count for the minimum either");
    }

    @Test
    void tooFarStaysAndTooManyStartTheNext() {
        assertEquals(List.of(), HerdRules.joins(List.of(one(0, 6, 0), one(1, 1, 4.1)), 5, 32, 4));
        var l = new java.util.ArrayList<HerdRules.One>();
        for (int i = 0; i < 70; i++) l.add(one(i, 1, 0));
        var joins = HerdRules.joins(l, 5, 32, 4);
        assertEquals(67, joins.size(), "32 + 32 + 6");
        assertEquals(3, joins.stream().map(HerdRules.Join::into).distinct().count());
        assertTrue(HerdRules.joins(List.of(one(0, 20, 0), one(1, 20, 0)), 5, 32, 4).isEmpty());
    }

    @Test
    void whomDamageMeets() {
        for (String s : List.of("FALL", "LAVA", "FIRE", "DROWNING", "SUFFOCATION", "ENTITY_EXPLOSION", "ENTITY_SWEEP_ATTACK", "KILL"))
            assertTrue(HerdRules.hitsEveryone(s), s);
        for (String s : List.of("ENTITY_ATTACK", "PROJECTILE", "FIRE_TICK", "POISON", "MAGIC", "CRAMMING", "CUSTOM"))
            assertFalse(HerdRules.hitsEveryone(s), s);
    }

    @Test
    void eggsKeepVanillasRate() {
        Random r = new Random(5);
        int[] left = new int[31];
        for (int i = 0; i < left.length; i++) left[i] = r.nextInt(6000) + 6000;
        long laid = 0;
        int seconds = 20 * 60 * 60;
        for (int s = 0; s < seconds; s++) laid += HerdRules.lay(left, 20, () -> r.nextInt(6000) + 6000);
        double each = laid / 31.0, vanilla = seconds * 20 / 8999.5;
        assertEquals(vanilla, each, vanilla * 0.02);
        int[] two = {5, 400};
        assertEquals(1, HerdRules.lay(two, 20, () -> 6000));
        assertArrayEquals(new int[] {5985, 380}, two);
    }

    @Test
    void theFrontsTimerSaysHowLongItTicked() {
        assertEquals(20, HerdRules.ticked(500, 480, 20));
        assertEquals(1, HerdRules.ticked(500, 499, 20), "far from everyone it ticks less");
        assertEquals(20, HerdRules.ticked(5, 7000, 20), "it laid");
        assertEquals(0, HerdRules.ticked(5, 7000, -3));
    }

    @Test
    void grazing() {
        assertEquals(0, HerdRules.eats(0));
        assertEquals(0.001, HerdRules.eats(1), 1e-9);
        assertEquals(0.0198, HerdRules.eats(20), 1e-4);
    }

    /** A one-spot pen: fences all around the free cell 0, 0. A chicken (0.4 wide) gets its middle into the fence's block. */
    @Test
    void aChickenAgainstTheFenceStandsInThePen() {
        PenFill.Free free = (x, z) -> Math.max(Math.abs(x), Math.abs(z)) != 1;
        for (double[] at : new double[][] {{0.5, 0.5}, {-0.17, 0.5}, {1.17, 0.5}, {-0.17, -0.17}, {1.17, 1.17}, {0.5, 1.17}})
            assertEquals(new PenFill.Cell(0, 5, 0), PenFill.standing(at[0], at[1], 5, free), at[0] + " " + at[1]);
        assertEquals(new PenFill.Cell(2, 5, 0), PenFill.standing(1.83, 0.5, 5, free), "the one outside stays outside");
    }

    private static List<PenFill.Group> groups(PenFill.Grid g, PenFill.Cell... at) {
        return PenFill.groups(g, List.of(at), true, 100);
    }

    @Test
    void oneOnTheGateGetsAwayTheOnesInsideDont() {
        var g = grid("#####", "#   #", "#####");
        var in = new PenFill.Cell(1, 1, 1);
        var in2 = new PenFill.Cell(3, 1, 1);
        for (var gate : List.of(new PenFill.Cell(4, 2, 1), new PenFill.Cell(4, 1, 1)))       // on top of it; stuck in it
            assertEquals(List.of(new PenFill.Group(false, List.of(0)), new PenFill.Group(true, List.of(1, 2))), groups(g, gate, in, in2));
        assertEquals(List.of(new PenFill.Group(true, List.of(0, 1))), groups(g, in, in2));
    }

    @Test
    void aHerdInTheOpenIsOpenOneByOneAndCheap() {
        int[] looked = {0};
        var field = new PenFill.Grid() {
            @Override public int top(int x, int y, int z) { looked[0]++; return y <= 0 ? 16 : 0; }
            @Override public boolean fluid(int x, int y, int z) { return false; }
        };
        PenFill.fill(field, 0, 1, 0, true, 400);
        int one = looked[0];
        looked[0] = 0;
        var spots = new PenFill.Cell[100];
        for (int i = 0; i < 100; i++) spots[i] = new PenFill.Cell(i % 10 * 2, 1, i / 10 * 2);
        for (var g : PenFill.groups(field, List.of(spots), true, 400)) assertFalse(g.closed());
        assertTrue(looked[0] < 6 * one, "a hundred cost less than six full walks: " + looked[0] + " / " + one);
    }
}
