package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RaceTextTest {
    @Test void theNumbers() {
        assertEquals("1:12.4", RaceText.clock(72.49));
        assertEquals("0:58.0", RaceText.clock(58.0), "always m:ss.s");
        assertEquals("0:00.9", RaceText.clock(0.99), "the clock floors: it never shows a tenth that hasn't passed");
        assertEquals("-", RaceText.clock(Double.NaN));
        assertEquals("-0.31", RaceText.delta(-0.314));
        assertEquals("+1.20", RaceText.delta(1.2));
        assertEquals("0.00", RaceText.delta(0.004));
        assertEquals("", RaceText.delta(Double.NaN));
        assertEquals("+12.4", RaceText.gap(12.36));
        assertEquals(RaceText.Tone.GOOD, RaceText.tone(-0.01));
        assertEquals(RaceText.Tone.BAD, RaceText.tone(0.02));
        assertEquals(RaceText.Tone.EVEN, RaceText.tone(0.001));
        assertEquals("glow", RaceText.tag(RaceText.Tone.GOOD));
        assertEquals("blood", RaceText.tag(RaceText.Tone.BAD));
        assertEquals("P2", RaceText.place(2));
    }

    @Test void aPhoneNeverLosesTheLeaderOrYourOwnRow() {
        assertEquals(0, RaceText.rowRank(false, 1), "the leader");
        assertEquals(0, RaceText.rowRank(true, 7), "you, wherever you are");
        for (int place = 2; place < 8; place++) {
            assertTrue(RaceText.rowRank(false, place) > 0);
            assertTrue(RaceText.rowRank(false, place) < RaceText.rowRank(false, place + 1), "the last one goes first");
        }
        assertTrue(RaceText.rowRank(false, 15) < RaceText.ROW_BEST, "the race lap bests go before any driver");
    }
}
