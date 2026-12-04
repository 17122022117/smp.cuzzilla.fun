package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GuardTest {
    @Test void itemRulesExactAndWildcards() {
        ItemRules r = new ItemRules(List.of("*_spawn_egg", "command_block*", "minecraft:TNT", " end_crystal "));
        assertTrue(r.banned("zombie_spawn_egg"));
        assertTrue(r.banned("minecraft:creeper_spawn_egg"));
        assertTrue(r.banned("command_block"));
        assertTrue(r.banned("command_block_minecart"));
        assertTrue(r.banned("TNT"));
        assertTrue(r.banned("end_crystal"));
        assertFalse(r.banned("tnt_minecart"), "exact entries don't match prefixes");
        assertFalse(r.banned("egg"));
        assertFalse(r.banned("stone"));
        assertFalse(new ItemRules(List.of("", "  ")).banned("stone"), "blank entries match nothing");
    }

    static RedstoneMeter<String> meter() {
        // 100/s sustained 3s, burst 1000, pause 30s doubling to 120s, forgiven after 600s quiet
        return new RedstoneMeter<>(new RedstoneMeter.Limits(100, 1000, 3, 30, 120, 600));
    }

    @Test void normalRedstoneNeverTrips() {
        var m = meter();
        for (long t = 0; t < 600; t++) {
            m.add("door", 60);
            if (t % 2 == 0) m.add("clock", 100); // at the limit, not over
            assertTrue(m.second(t).isEmpty());
        }
        assertFalse(m.paused("door", 600));
    }

    @Test void sustainedSpamTripsAfterSustainSeconds() {
        var m = meter();
        m.add("c", 150); assertTrue(m.second(0).isEmpty());
        m.add("c", 150); assertTrue(m.second(1).isEmpty());
        m.add("c", 150);
        var trips = m.second(2);
        assertEquals(1, trips.size());
        assertEquals(30, trips.get(0).seconds());
        assertEquals(32, trips.get(0).until());
        assertTrue(m.paused("c", 31));
        assertFalse(m.paused("c", 32));
        assertFalse(m.paused("other", 5));
    }

    @Test void aQuietSecondResetsTheStreak() {
        var m = meter();
        m.add("c", 150); m.second(0);
        m.add("c", 150); m.second(1);
        m.second(2); // quiet
        m.add("c", 150); assertTrue(m.second(3).isEmpty());
    }

    @Test void burstTripsImmediately() {
        var m = meter();
        m.add("c", 1001);
        assertEquals(1, m.second(0).size());
    }

    @Test void repeatPausesDoubleUpToMaxThenGetForgiven() {
        var m = meter();
        long t = 0;
        int[] expect = {30, 60, 120, 120};
        for (int want : expect) {
            m.add("c", 5000);
            var trips = m.second(t);
            assertEquals(1, trips.size());
            assertEquals(want, trips.get(0).seconds());
            t = trips.get(0).until();
        }
        t += 600; // long quiet period
        m.add("c", 5000);
        assertEquals(30, m.second(t).get(0).seconds());
    }

    @Test void quietChunksAreForgotten() {
        var m = meter();
        m.add("a", 5); m.add("b", 5);
        m.second(0);
        m.second(1);
        assertEquals(0, m.tracked());
    }
}
