package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RaceStartTest {
    @Test void theLeadIsARoundTripOneResendAndAMarginCappedAtTwoSeconds() {
        assertEquals(0 + 200 + 150, RaceStart.lead(0), 1e-9);
        assertEquals(20 + 200 + 150, RaceStart.lead(20), 1e-9);              // the resend's floor: 200 ms
        assertEquals(250 + 375 + 150, RaceStart.lead(250), 1e-9);            // 1.5 round trips past 133 ms
        assertEquals(2000, RaceStart.lead(900), 1e-9);
        assertEquals(350, RaceStart.lead(Double.NaN), 1e-9);
        assertEquals(350, RaceStart.lead(-5), 1e-9);
    }

    @Test void theGridTakesItsSlowestLink() {
        assertEquals(RaceStart.lead(250), RaceStart.lead(20, 250, 60), 1e-9);
        assertEquals(350, RaceStart.lead(), 1e-9);
    }

    @Test void announcedTheLeadBeforeLightsOut() {
        assertFalse(RaceStart.announce(10.0, 11.0, 775));
        assertTrue(RaceStart.announce(10.225, 11.0, 775));
        assertFalse(RaceStart.announce(10.0, Double.NaN, 775));
    }
}
