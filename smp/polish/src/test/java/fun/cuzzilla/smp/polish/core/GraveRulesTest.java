package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.GraveRules.Spot;
import fun.cuzzilla.smp.polish.core.GraveRules.State;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class GraveRulesTest {
    static final long P = 600_000, L = 1_800_000;

    @Test void stateBoundaries() {
        assertEquals(State.OWNER_ONLY, GraveRules.state(0, 0, P, L));
        assertEquals(State.OWNER_ONLY, GraveRules.state(0, 599_999, P, L));
        assertEquals(State.PUBLIC, GraveRules.state(0, 600_000, P, L));
        assertEquals(State.PUBLIC, GraveRules.state(0, 1_799_999, P, L));
        assertEquals(State.EXPIRED, GraveRules.state(0, 1_800_000, P, L));
        assertEquals(State.OWNER_ONLY, GraveRules.state(10_000, 0, P, L), "a clock behind the grave = brand new");
        assertThrows(IllegalArgumentException.class, () -> GraveRules.state(0, 0, P, P - 1));
        assertThrows(IllegalArgumentException.class, () -> GraveRules.state(0, 0, -1, L));
    }

    @Test void whoMayOpen() {
        assertTrue(GraveRules.mayOpen(State.OWNER_ONLY, true));
        assertFalse(GraveRules.mayOpen(State.OWNER_ONLY, false));
        assertTrue(GraveRules.mayOpen(State.PUBLIC, false));
        assertTrue(GraveRules.mayOpen(State.PUBLIC, true));
        assertFalse(GraveRules.mayOpen(State.EXPIRED, true), "an expired grave is breaking open, not openable");
    }

    @Test void countdown() {
        assertEquals(P, GraveRules.remaining(0, 0, P, L));
        assertEquals(1, GraveRules.remaining(0, P - 1, P, L));
        assertEquals(L - P, GraveRules.remaining(0, P, P, L));
        assertEquals(0, GraveRules.remaining(0, L + 5, P, L));
        assertEquals("10:00", GraveRules.mmss(600_000));
        assertEquals("0:01", GraveRules.mmss(1), "never 0:00 while time is left");
        assertEquals("0:00", GraveRules.mmss(0));
        assertEquals("0:00", GraveRules.mmss(-5));
        assertEquals("1:05", GraveRules.mmss(64_001));
    }

    @Test void placesAtTheDeathSpotWhenFree() {
        assertEquals(new Spot(5, 10, 5), GraveRules.place(5, 10, 5, -64, 319, s -> true, s -> false, null).orElseThrow());
    }

    @Test void climbsOutOfAHoleThenRingsOut() {
        Set<Spot> free = new HashSet<>(Set.of(new Spot(0, 13, 0), new Spot(1, 10, 0)));
        // straight up first (within 6)
        assertEquals(new Spot(0, 13, 0), GraveRules.place(0, 10, 0, -64, 319, free::contains, s -> false, null).orElseThrow());
        free.remove(new Spot(0, 13, 0));
        assertEquals(new Spot(1, 10, 0), GraveRules.place(0, 10, 0, -64, 319, free::contains, s -> false, null).orElseThrow());
    }

    @Test void voidDeathUsesTheLastSafeSpot() {
        Spot safe = new Spot(100, 70, -3);
        assertEquals(safe, GraveRules.place(0, -200, 0, -64, 319, s -> s.equals(safe), s -> false, safe).orElseThrow());
        // no safe spot known: clamp into the world
        assertEquals(new Spot(0, -64, 0), GraveRules.place(0, -200, 0, -64, 319, s -> true, s -> false, null).orElseThrow());
    }

    @Test void buildHeightIsClamped() {
        assertEquals(new Spot(0, 319, 0), GraveRules.place(0, 400, 0, -64, 319, s -> true, s -> false, null).orElseThrow());
    }

    @Test void liquidOnlyWhenNoDrySpotAndOtherwiseUpward() {
        assertEquals(new Spot(0, 10, 0), GraveRules.place(0, 10, 0, -64, 319, s -> false, s -> true, null).orElseThrow());
        // death spot solid & no free spot nearby: go up the column
        Spot up = new Spot(0, 30, 0);
        assertEquals(up, GraveRules.place(0, 10, 0, -64, 319, up::equals, s -> false, null).orElseThrow());
        assertTrue(GraveRules.place(0, 10, 0, -64, 319, s -> false, s -> false, null).isEmpty());
    }
}
