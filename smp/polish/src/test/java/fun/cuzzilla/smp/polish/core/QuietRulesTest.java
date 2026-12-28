package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** When something may be put in front of a player: never in a fight, at the wheel, behind a menu, while dead. */
class QuietRulesTest {
    private static final long NOW = 1_000_000;

    @Test void aFightKeepsItAwayForTenSeconds() {
        assertEquals("fight", QuietRules.why(NOW, NOW - 1, false, false, false));
        assertEquals("fight", QuietRules.why(NOW, NOW - 9_999, false, false, false));
        assertNull(QuietRules.why(NOW, NOW - 10_000, false, false, false));
        assertNull(QuietRules.why(NOW, null, false, false, false), "never fought");
    }

    @Test void ridingAMenuAndDeathKeepItAway() {
        assertEquals("riding", QuietRules.why(NOW, null, true, false, false));
        assertEquals("menu", QuietRules.why(NOW, null, false, true, false));
        assertEquals("dead", QuietRules.why(NOW, null, true, true, true));
    }

    /** A card a hit closed before it could be read wasn't seen; one that was up long enough was. */
    @Test void aCardClosedByAHitTooSoonWasNotRead() {
        assertFalse(QuietRules.read(NOW, NOW + 3_999));
        assertTrue(QuietRules.read(NOW, NOW + 4_000));
    }
}
