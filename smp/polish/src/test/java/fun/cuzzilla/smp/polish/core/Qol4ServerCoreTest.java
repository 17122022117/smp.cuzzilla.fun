package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** QoL batch 4, server group (worker A): the pure parts. */
class Qol4ServerCoreTest {
    // ------------------------------------------------------------------ portals
    private static PortalFrame.IsPortal box(int x0, int y0, int z, int w, int h) {
        return (x, y, zz) -> zz == z && x >= x0 && x < x0 + w && y >= y0 && y < y0 + h;
    }

    @Test void portalFrameIsFoundFromAnyBlockAndKeyedByCorner() {
        var p = box(10, 64, 5, 2, 3);
        var a = PortalFrame.find("w", 10, 64, 5, 'x', p);
        var b = PortalFrame.find("w", 11, 66, 5, 'x', p);
        assertNotNull(a);
        assertEquals(a.key(), b.key());
        assertEquals("w|x|10|64|5|2|3", a.key());
        assertEquals(6, a.blocks());
        assertArrayEquals(new double[] {11.0, 64, 5.5}, a.centre());
        assertNull(PortalFrame.find("w", 9, 64, 5, 'x', p), "not a portal block");
        assertTrue(PortalFrame.intact(a, p));
        assertFalse(PortalFrame.intact(a, box(10, 64, 5, 2, 2)), "smaller now");
        assertFalse(PortalFrame.intact(a, (x, y, z) -> box(10, 64, 5, 2, 3).test(x, y, z) && !(x == 11 && y == 65)), "a hole");
        assertFalse(PortalFrame.intact(null, p));
    }

    @Test void portalAlongZAndTooBigPortals() {
        PortalFrame.IsPortal pz = (x, y, z) -> x == 3 && z >= 0 && z < 4 && y >= 0 && y < 5;
        var f = PortalFrame.find("n", 3, 2, 2, 'z', pz);
        assertEquals("n|z|3|0|0|4|5", f.key());
        assertArrayEquals(new double[] {3.5, 0, 2.0}, f.centre());
        assertNull(PortalFrame.find("n", 0, 0, 0, 'x', (x, y, z) -> z == 0 && y >= 0 && y < 30 && x >= 0 && x < 30), "over 21x21");
    }

    @Test void frameKeysParseStrictly() {
        var f = PortalFrame.Frame.parse("world_nether|z|-3|40|7|2|3");
        assertEquals('z', f.axis());
        assertEquals(-3, f.x());
        for (String bad : new String[] {null, "", "w|y|1|2|3|2|3", "w|x|1|2|3|0|3", "w|x|1|2|3|22|3", "w|x|a|2|3|2|3", "w|x|1|2|3|2"})
            assertNull(PortalFrame.Frame.parse(bad), String.valueOf(bad));
    }

    @Test void portalLinksAreLruAndRoundTrip() {
        PortalLinks l = new PortalLinks();
        for (int i = 0; i < 20; i++) l.link("w|x|" + i + "|0|0|2|3", "n|x|" + i + "|0|0|2|3");
        assertEquals(PortalLinks.MAX, l.size());
        assertNull(l.get("w|x|0|0|0|2|3"), "oldest dropped");
        assertEquals("n|x|19|0|0|2|3", l.get("w|x|19|0|0|2|3"));
        l.get("w|x|4|0|0|2|3");                                   // touch: now newest
        l.link("w|x|99|0|0|2|3", "n|x|99|0|0|2|3");
        assertNotNull(l.get("w|x|4|0|0|2|3"));
        assertNull(l.get("w|x|5|0|0|2|3"));
        l.link("a|x|0|0|0|2|3", "a|x|0|0|0|2|3");                 // a portal never links to itself
        assertNull(l.get("a|x|0|0|0|2|3"));
        l.link(null, "x");
        PortalLinks back = PortalLinks.of(new ArrayList<>(l.lines()) {{ add("junk"); add(">"); add("w|x|1|1|1|2|3>bad"); }});
        assertEquals(l.lines(), back.lines());
        l.forget("w|x|99|0|0|2|3");
        assertNull(l.get("w|x|99|0|0|2|3"));
    }

    // ------------------------------------------------------------------ slabs
    @Test void slabHalfFromTheHit() {
        assertTrue(SlabHalf.top("UP", 1.0));
        assertFalse(SlabHalf.top("DOWN", 0.0));
        assertTrue(SlabHalf.top("NORTH", 0.75));
        assertFalse(SlabHalf.top("EAST", 0.25));
        assertTrue(SlabHalf.top("WEST", 0.5));
        assertEquals(0.3, SlabHalf.frac(64.3, 64), 1e-9);
        assertEquals(1.0, SlabHalf.frac(65.0001, 64));
        assertEquals(0.0, SlabHalf.frac(63.9999, 64));
    }

    // ------------------------------------------------------------------ doors
    @Test void doorPartnersMirrorVanillaHinges() {
        // a door facing north with its hinge on the left: its partner stands east of it, hinge right
        assertArrayEquals(new int[] {1, 0}, DoorPair.partner("NORTH", "LEFT"));
        assertArrayEquals(new int[] {-1, 0}, DoorPair.partner("NORTH", "RIGHT"));
        assertArrayEquals(new int[] {0, 1}, DoorPair.partner("EAST", "LEFT"));
        assertArrayEquals(new int[] {0, -1}, DoorPair.partner("WEST", "LEFT"));
        assertArrayEquals(new int[] {1, 0}, DoorPair.partner("SOUTH", "RIGHT"));
        // the pair points back at each other
        for (String f : new String[] {"NORTH", "EAST", "SOUTH", "WEST"}) {
            int[] a = DoorPair.partner(f, "LEFT"), b = DoorPair.partner(f, "RIGHT");
            assertEquals(0, a[0] + b[0]);
            assertEquals(0, a[1] + b[1]);
            assertEquals(f, DoorPair.counterClockwise(DoorPair.clockwise(f)));
        }
        assertTrue(DoorPair.matches("NORTH", "LEFT", false, "NORTH", "RIGHT", false));
        assertFalse(DoorPair.matches("NORTH", "LEFT", false, "NORTH", "LEFT", false), "same hinge");
        assertFalse(DoorPair.matches("NORTH", "LEFT", false, "SOUTH", "RIGHT", false), "other facing");
        assertFalse(DoorPair.matches("NORTH", "LEFT", false, "NORTH", "RIGHT", true), "already open");
        assertThrows(IllegalArgumentException.class, () -> DoorPair.step("UP"));
        assertThrows(IllegalArgumentException.class, () -> DoorPair.clockwise("UP"));
    }

    // ------------------------------------------------------------------ ladders
    @Test void ladderGoesToTheBottomOfTheColumn() {
        // ladders at 70..66, air below, wall everywhere
        LadderColumn.At col = y -> y >= 66 && y <= 70 ? LadderColumn.Spot.LADDER : y >= 60 ? LadderColumn.Spot.FREE : LadderColumn.Spot.BLOCKED;
        assertEquals(65, LadderColumn.target(70, -64, col, y -> true));
        assertEquals(65, LadderColumn.target(67, -64, col, y -> true));
        assertNull(LadderColumn.target(70, -64, col, y -> y != 65), "no wall behind the spot");
        assertNull(LadderColumn.target(70, -64, y -> y >= 66 ? LadderColumn.Spot.LADDER : LadderColumn.Spot.BLOCKED, y -> true), "ground");
        assertNull(LadderColumn.target(-63, -64, y -> LadderColumn.Spot.LADDER, y -> true), "bottom of the world");
        assertNull(LadderColumn.target(200, -64, y -> y > 100 ? LadderColumn.Spot.LADDER : LadderColumn.Spot.FREE, y -> true), "too far down");
        assertEquals(136, LadderColumn.target(200, -64, y -> y > 136 ? LadderColumn.Spot.LADDER : LadderColumn.Spot.FREE, y -> true));
    }

    // ------------------------------------------------------------------ death recap
    @Test void recapSumsBySourceAndNamesTheKiller() {
        List<DeathRecap.Hit> hits = new ArrayList<>(List.of(
                new DeathRecap.Hit(1_000, "zombie", true, false, null, 3),
                new DeathRecap.Hit(5_000, "Steve", true, false, "Diamond Sword", 7),
                new DeathRecap.Hit(5_500, "fall", false, false, null, 2),
                new DeathRecap.Hit(6_000, "Steve", true, false, "Diamond Sword", 7),
                new DeathRecap.Hit(6_500, "Steve", true, false, "Diamond Sword", 1)));
        var r = DeathRecap.build(hits, 6_500);
        assertEquals("killed", r.how());
        assertEquals("Steve", r.killer());
        assertEquals("Diamond Sword", r.weapon());
        assertEquals("Steve", r.parts().get(0).source());
        assertEquals(15, r.parts().get(0).amount());
        assertEquals(3, r.parts().get(0).hits());
        assertEquals("7.5♥ Steve (3 hits, Diamond Sword)", DeathRecap.part(r.parts().get(0)));
        assertEquals("1.5♥ zombie", DeathRecap.part(r.parts().get(1)));
        assertEquals("1♥ fall", DeathRecap.part(r.parts().get(2)));
        assertEquals(5, r.timeline().size());
        assertTrue(r.timeline().get(0).startsWith("-5.5s  1.5♥  zombie"), r.timeline().get(0));
        double total = r.parts().stream().mapToDouble(DeathRecap.Part::amount).sum();
        assertEquals(20, total, 1e-9, "parts add up to the life lost");
    }

    @Test void recapDoomedSelfAndCauses() {
        var doomed = DeathRecap.build(List.of(new DeathRecap.Hit(0, "Alex", true, false, "Bow", 4),
                new DeathRecap.Hit(3_000, "fall", false, false, null, 16)), 3_000);
        assertEquals("doomed", doomed.how());
        assertEquals("Alex", doomed.killer());
        assertEquals("Bow", doomed.weapon());
        var old = DeathRecap.build(List.of(new DeathRecap.Hit(0, "Alex", true, false, "Bow", 4),
                new DeathRecap.Hit(15_000, "fall", false, false, null, 16)), 15_000);
        assertEquals("died", old.how(), "the hit was too long before the fall");
        assertEquals("fall", old.killer());
        var self = DeathRecap.build(List.of(new DeathRecap.Hit(0, "yourself", true, true, "TNT", 20)), 0);
        assertEquals("self", self.how());
        var none = DeathRecap.build(List.of(new DeathRecap.Hit(0, "x", true, false, null, 1)), 60_000);
        assertEquals("died", none.how());
        assertTrue(none.parts().isEmpty());
        List<DeathRecap.Hit> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(new DeathRecap.Hit(i * 100, "mob" + (i % 6), true, false, null, 1 + i % 6));
        var m = DeathRecap.build(many, 2_000);
        assertEquals(DeathRecap.MAX_PARTS, m.parts().size());
        assertEquals(2, m.moreSources());
        assertEquals(12, m.timeline().size());
        DeathRecap.trim(many, 21_000);
        assertEquals(10, many.size());
        assertEquals("0.5♥", DeathRecap.hearts(0.2));
        assertEquals("4♥", DeathRecap.hearts(8));
    }

    // ------------------------------------------------------------------ refill
    @Test void refillPrefersMatchingEnchantsThenDurability() {
        Map<String, Integer> eff = Map.of("efficiency", 3);
        List<Refill.Slot> slots = List.of(
                new Refill.Slot(2, "diamond_pickaxe", 1, Map.of(), 1500, false),
                new Refill.Slot(12, "diamond_pickaxe", 1, Map.of("efficiency", 3), 10, false),
                new Refill.Slot(20, "diamond_pickaxe", 1, Map.of("efficiency", 3), 900, false),
                new Refill.Slot(30, "iron_pickaxe", 1, Map.of("efficiency", 3), 200, false),
                new Refill.Slot(0, "diamond_pickaxe", 1, Map.of("efficiency", 3), 1561, false));
        assertEquals(20, Refill.forTool("diamond_pickaxe", eff, 0, slots), "the emptied slot is never its own source");
        assertEquals(2, Refill.forTool("diamond_pickaxe", Map.of(), 0, List.of(slots.get(0),
                new Refill.Slot(5, "diamond_pickaxe", 1, Map.of("silk_touch", 1), 1561, false))), "extra enchants count against");
        assertEquals(-1, Refill.forTool("netherite_axe", eff, 0, slots));
        // two equal ones: the main inventory before the hotbar
        assertEquals(10, Refill.forTool("stone_axe", Map.of(), 0, List.of(new Refill.Slot(3, "stone_axe", 1, Map.of(), 5, false),
                new Refill.Slot(10, "stone_axe", 1, Map.of(), 5, false))));
    }

    @Test void refillOfIdenticalItemsTakesTheSmallestStack() {
        List<Refill.Slot> slots = List.of(new Refill.Slot(9, "dirt", 64, Map.of(), 0, true),
                new Refill.Slot(15, "dirt", 3, Map.of(), 0, true), new Refill.Slot(16, "dirt", 3, Map.of(), 0, false),
                new Refill.Slot(4, "dirt", 3, Map.of(), 0, true));
        assertEquals(15, Refill.forSame(4, slots));
        assertEquals(15, Refill.forSame(0, slots), "main inventory first on a tie");
        assertEquals(-1, Refill.forSame(0, List.of(new Refill.Slot(0, "dirt", 5, Map.of(), 0, true))));
        assertEquals(240, Refill.order(40));
        assertEquals(103, Refill.order(3));
        // multiset: a refill is a move, never a copy
        int[] inv = new int[41];
        inv[15] = 3; inv[9] = 64;
        int src = Refill.forSame(4, slots);
        inv[4] = inv[src]; inv[src] = 0;
        assertEquals(67, java.util.Arrays.stream(inv).sum());
    }

    // ------------------------------------------------------------------ look-at lines
    @Test void lookLinesForAnimalsAndPets() {
        assertEquals(List.of("ready to breed"), LookLines.lines(new LookLines.Animal(true, 0, false, false, null)));
        assertEquals(List.of("in love"), LookLines.lines(new LookLines.Animal(true, 0, true, false, null)));
        assertEquals(List.of("breed again in 5:00"), LookLines.lines(new LookLines.Animal(true, 6000, false, false, null)));
        assertEquals(List.of("grows up in 20:00"), LookLines.lines(new LookLines.Animal(true, -24000, false, false, null)));
        assertEquals(List.of("stays a baby"), LookLines.lines(new LookLines.Animal(true, -100, false, true, null)));
        assertEquals(List.of("owner: Alex", "breed again in 0:01"), LookLines.lines(new LookLines.Animal(true, 1, false, false, "Alex")));
        assertEquals(List.of("owner: Alex"), LookLines.lines(new LookLines.Animal(false, 0, false, false, "Alex")));
        assertEquals(List.of(), LookLines.lines(new LookLines.Animal(false, 0, false, false, null)));
        assertEquals("0:00", LookLines.clock(0));
        assertEquals("1:01", LookLines.clock(1201));
    }

    @Test void frameSetsDoNotCollide() {
        Set<String> keys = new HashSet<>();
        for (int x = -3; x < 3; x++) for (int y = 0; y < 3; y++) keys.add(new PortalFrame.Frame("w", 'x', x, y, 0, 2, 3, 6).key());
        assertEquals(18, keys.size());
    }
}
