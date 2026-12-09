package fun.cuzzilla.smp.polish.core;

import static fun.cuzzilla.smp.polish.core.FinaleCurve.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class FinaleCurveTest {
    @Test void phasesFollowTheClock() {
        assertEquals(Phase.CALM, phase(DAY + 1));
        assertEquals(Phase.FADING, phase(DAY));
        assertEquals(Phase.FINAL, phase(FINAL));
        assertEquals(Phase.GATHER, phase(GATHER));
        assertEquals(Phase.BLACKOUT, phase(BLACKOUT));
        assertEquals(Phase.BLACKOUT, phase(1));
        assertEquals(Phase.OVER, phase(0));
        assertEquals(Phase.OVER, phase(-5));
    }

    @Test void theSignalOnlyEverFadesUntilTheEnd() {
        assertEquals(1.0, signal(DAY + 1));
        assertEquals(1.0, signal(DAY), 1e-9);
        assertEquals(0.7, signal(FINAL), 1e-9);
        assertEquals(0.15, signal(BLACKOUT), 1e-9);
        assertEquals(0.075, signal(BLACKOUT / 2), 1e-9);
        assertEquals(1.0, signal(0), "restored once it's over");
        double prev = 1.0;
        for (long t = DAY; t > 0; t -= 60_000) {
            double s = signal(t);
            assertTrue(s <= prev + 1e-12, "never comes back before the end: " + t);
            prev = s;
        }
    }

    @Test void eventsGetMoreFrequentAndPercentRounds() {
        assertEquals(0.0, eventRate(1.0));
        assertTrue(eventRate(0.7) < eventRate(0.15));
        assertEquals(0.05, eventRate(0), 1e-9);
        assertEquals(0.0, eventRate(2));
        assertEquals(73, percent(0.734));
        assertEquals(0, percent(-1));
        assertEquals(100, percent(3));
    }
}
