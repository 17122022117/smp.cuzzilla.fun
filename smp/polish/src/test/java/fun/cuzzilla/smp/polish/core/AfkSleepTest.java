package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AfkSleepTest {
    @Test void afkAfterTheThresholdOnly() {
        var t = new AfkTracker<String>(300_000);
        assertFalse(t.afk("a", 0), "unknown = not afk");
        t.active("a", 1_000);
        assertFalse(t.afk("a", 300_999));
        assertTrue(t.afk("a", 301_000), "exactly the threshold counts");
        t.active("a", 400_000);
        assertFalse(t.afk("a", 400_001));
        t.active("a", 10); // a late, older event never moves activity backwards
        assertFalse(t.afk("a", 400_001));
        t.forget("a");
        assertFalse(t.afk("a", 9_999_999));
        assertEquals(300_000, t.thresholdMs());
        assertThrows(IllegalArgumentException.class, () -> new AfkTracker<String>(0));
    }

    @Test void neededIsThirtyPercentOfTheAwakeRoundedUpAtLeastOne() {
        assertEquals(1, SleepMath.needed(0, 30));
        assertEquals(1, SleepMath.needed(1, 30));
        assertEquals(1, SleepMath.needed(3, 30));
        assertEquals(2, SleepMath.needed(4, 30));
        assertEquals(3, SleepMath.needed(10, 30));
        assertEquals(4, SleepMath.needed(11, 30));
        assertEquals(20, SleepMath.needed(20, 100));
        assertThrows(IllegalArgumentException.class, () -> SleepMath.needed(-1, 30));
        assertThrows(IllegalArgumentException.class, () -> SleepMath.needed(3, 101));
        assertThrows(IllegalArgumentException.class, () -> SleepMath.needed(3, -1));
    }

    @Test void ruleMakesVanillaNeedExactlyOurNumber() {
        for (int pct : new int[]{0, 1, 30, 50, 99, 100})
            for (int active = 1; active <= 100; active++)
                for (int nonAfk = 0; nonAfk <= active; nonAfk++) {
                    int r = SleepMath.rule(active, nonAfk, pct);
                    assertTrue(r >= 0 && r <= 100);
                    assertEquals(SleepMath.needed(nonAfk, pct), SleepMath.vanillaNeeded(active, r),
                            "active=" + active + " nonAfk=" + nonAfk + " pct=" + pct + " rule=" + r);
                }
    }

    @Test void afkPlayersReallyStopCounting() {
        // 10 online, 6 away: vanilla at 30% would need 3; we need ceil(0.3*4)=2
        assertEquals(3, SleepMath.vanillaNeeded(10, 30));
        assertEquals(2, SleepMath.vanillaNeeded(10, SleepMath.rule(10, 4, 30)));
    }

    @Test void edgeCases() {
        assertEquals(30, SleepMath.rule(0, 0, 30), "empty world keeps the configured value");
        assertThrows(IllegalArgumentException.class, () -> SleepMath.rule(3, 4, 30));
        assertThrows(IllegalArgumentException.class, () -> SleepMath.rule(-1, 0, 30));
    }
}
