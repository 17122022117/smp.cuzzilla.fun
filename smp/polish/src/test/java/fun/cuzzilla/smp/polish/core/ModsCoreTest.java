package fun.cuzzilla.smp.polish.core;

import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Mod-style pack (2026-12-10): durability warning, horse stats, spawn spots, leaf decay, seats. */
class ModsCoreTest {
    @Test void durabilityWarnsAtTenPercentThenThree() {
        assertArrayEquals(new int[] {157, 3}, DurabilityWarn.thresholds(1561));      // diamond pickaxe
        assertArrayEquals(new int[] {10, 3}, DurabilityWarn.thresholds(59));         // wooden: at least 10
        assertArrayEquals(new int[] {3}, DurabilityWarn.thresholds(10));             // too small for "10 left"
        assertArrayEquals(new int[0], DurabilityWarn.thresholds(3));
        assertEquals(157, DurabilityWarn.crossed(1561, 1561 - 158, 1561 - 157));
        assertEquals(-1, DurabilityWarn.crossed(1561, 1561 - 157, 1561 - 156));      // already below: once only
        assertEquals(3, DurabilityWarn.crossed(1561, 1561 - 4, 1561 - 3));
        assertEquals(3, DurabilityWarn.crossed(59, 40, 58));                         // one big hit past both: the lower
        assertEquals(-1, DurabilityWarn.crossed(59, 10, 10));                        // no damage
        assertEquals(-1, DurabilityWarn.crossed(0, 0, 1));
        assertEquals(-1, DurabilityWarn.crossed(59, 50, 40));                        // repaired
    }

    @Test void horseNumbers() {
        assertEquals(9.49, HorseMath.blocksPerSecond(0.225), 0.01);                  // an average horse
        assertEquals(14.23, HorseMath.blocksPerSecond(0.3375), 0.01);               // the best possible
        double low = HorseMath.jumpHeight(0.4), mid = HorseMath.jumpHeight(0.7), high = HorseMath.jumpHeight(1.0);
        assertTrue(low < mid && mid < high);
        assertEquals(1.11, low, 0.05);                                               // wiki: 1.11 .. 5.29 blocks
        assertEquals(5.29, high, 0.05);
        assertEquals(0, HorseMath.jumpHeight(0), 1e-9);
        assertEquals("11.2", HorseMath.one(11.24));
    }

    @Test void spawnSpots() {
        assertEquals(SpawnSpot.Mark.ALWAYS, SpawnSpot.mark(true, true, true, 0, 0));
        assertEquals(SpawnSpot.Mark.ALWAYS, SpawnSpot.mark(true, true, true, 0, 7));
        assertEquals(SpawnSpot.Mark.NIGHT, SpawnSpot.mark(true, true, true, 0, 15));
        assertEquals(SpawnSpot.Mark.NONE, SpawnSpot.mark(true, true, true, 1, 0));   // any torch light
        assertEquals(SpawnSpot.Mark.NONE, SpawnSpot.mark(false, true, true, 0, 0));
        assertEquals(SpawnSpot.Mark.NONE, SpawnSpot.mark(true, false, true, 0, 0));
        assertEquals(SpawnSpot.Mark.NONE, SpawnSpot.mark(true, true, false, 0, 0));
    }

    @Test void leafDecay() {
        Random r = new Random(1);
        for (int i = 0; i < 500; i++) {
            int d = LeafDecay.delay(r);
            assertTrue(d >= LeafDecay.MIN_DELAY && d <= LeafDecay.MAX_DELAY, "" + d);
        }
        assertTrue(LeafDecay.loose(false, 7));
        assertFalse(LeafDecay.loose(true, 7));                                       // placed by a player
        assertFalse(LeafDecay.loose(false, 6));                                      // still near a log
        assertTrue(LeafDecay.inRadius(6, -6, 0, 6));
        assertFalse(LeafDecay.inRadius(7, 0, 0, 6));
    }

    @Test void seats() {
        assertTrue(SeatRules.seat(true, false, true));
        assertTrue(SeatRules.seat(false, true, true));
        assertFalse(SeatRules.seat(true, false, false));                             // upside-down stair
        assertFalse(SeatRules.seat(false, false, true));
        assertEquals(0f, SeatRules.yaw("NORTH"));
        assertEquals(180f, SeatRules.yaw("SOUTH"));
        assertEquals(90f, SeatRules.yaw("EAST"));
        assertEquals(-90f, SeatRules.yaw("WEST"));
        assertEquals(0f, SeatRules.yaw("UP"));
    }

    @Test void elevatorsGoToTheNearestClearStopInTheColumn() {
        var col = java.util.List.of(new ElevatorRules.Stop(64, true), new ElevatorRules.Stop(70, false),
                new ElevatorRules.Stop(75, true), new ElevatorRules.Stop(90, true), new ElevatorRules.Stop(140, true),
                new ElevatorRules.Stop(50, true));
        assertEquals(75, ElevatorRules.next(col, 64, true, 64));                    // 70 is blocked above
        assertEquals(90, ElevatorRules.next(col, 75, true, 64));
        assertEquals(Integer.MIN_VALUE, ElevatorRules.next(col, 90, true, 40));     // 140 is too far
        assertEquals(140, ElevatorRules.next(col, 90, true, 64));
        assertEquals(64, ElevatorRules.next(col, 75, false, 64));
        assertEquals(50, ElevatorRules.next(col, 64, false, 64));
        assertEquals(Integer.MIN_VALUE, ElevatorRules.next(col, 50, false, 64));
        // owner 2026-12-13: only the same placer's elevators link, never through bedrock
        var mixed = java.util.List.of(new ElevatorRules.Stop(70, true, false), new ElevatorRules.Stop(80, true, true));
        assertEquals(80, ElevatorRules.next(mixed, 64, true, 64), "someone else's elevator at 70 is skipped");
        assertEquals(Integer.MIN_VALUE, ElevatorRules.next(mixed, 64, true, 64, java.util.List.of(75)), "bedrock at 75");
        assertEquals(80, ElevatorRules.next(mixed, 64, true, 64, java.util.List.of(90, 64, 80)), "walls only count strictly between");
        assertEquals(Integer.MIN_VALUE, ElevatorRules.next(java.util.List.of(new ElevatorRules.Stop(60, true)), 130, false, 80,
                java.util.List.of(127)), "no ride down through the Nether roof");
        assertTrue(ElevatorRules.linked("a", "a"));
        assertTrue(ElevatorRules.linked(null, null), "both from before placers were recorded");
        assertFalse(ElevatorRules.linked("a", "b"));
        assertFalse(ElevatorRules.linked(null, "b"));
        assertEquals(Integer.MIN_VALUE, ElevatorRules.next(java.util.List.of(), 50, true, 64));
    }

    @Test void lightLevels() {
        assertEquals(14, LightLevels.of("torch"));
        assertEquals(15, LightLevels.of("lantern"));
        assertEquals(10, LightLevels.of("soul_torch"));
        assertEquals(15, LightLevels.of("lava_bucket"));
        assertEquals(0, LightLevels.of("dirt"));
        assertEquals(14, LightLevels.max(14, 7));
        assertEquals(0, LightLevels.max(-1, 0));
    }
}
