package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

class RaceClockTest {
    @Test void anchoredMapsStepsByTheStepRate() {
        RaceClock.Anchored c = new RaceClock.Anchored();
        assertFalse(c.anchored());
        c.anchor(1200, 50.0);
        assertEquals(50.0, c.seconds(1200), 1e-12);
        assertEquals(51.0, c.seconds(1320), 1e-12);
        c.anchor(1320, 52.0);                       // re-anchored at GO
        assertEquals(52.5, c.seconds(1380), 1e-12);
    }

    /**
     * Server view (cars supervisor's rule): a car whose first reports arrive 1.5 s late (held back) gets the same lap
     * time as an honest one and the same start relative to GO. Needs CarNet.serverMs (N6): the interim anchor takes
     * the late arrival as the truth, so this can't pass until then.
     */
    @Disabled("needs CarNet.serverMs (cars N6): the interim RaceClock.Anchored maps by the anchor pose's arrival "
            + "(RACING-PLAN § Named limit: the timing clock)")
    @Test void aHeldBackClientGetsTheSameTimesInServerView() {
        // honest: step 0 reported at server t = 10.0; held back: the same step reported at 11.5 (1.5 s late), the rest
        // on time. Both cross the line at step 1200 (10 s of driving after GO at server t = 10.0).
        RaceClock honest = clockFor(0, 10.0), held = clockFor(0, 11.5);
        double go = 10.0;
        assertEquals(honest.seconds(1200) - go, held.seconds(1200) - go, 1.0 / RaceClock.STEP_HZ,
                "the same race time relative to GO in server view");
    }

    /** Replace with a RaceClock over CarNet.serverMs once it exists. */
    private static RaceClock clockFor(int seq, double arrival) {
        RaceClock.Anchored c = new RaceClock.Anchored();
        c.anchor(seq, arrival);
        return c;
    }
}
