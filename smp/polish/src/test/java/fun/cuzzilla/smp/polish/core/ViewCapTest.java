package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ViewCapTest {
    // the shipped defaults (config.yml view-distance)
    static ViewCap.Limits limits() {
        return new ViewCap.Limits(8, 12, 16, 40, 10, 50, 25, 15, 60, 300, 8, 20, 15);
    }

    private static final int SAMPLE = 5000;

    /** Feeds a constant sample for a while; returns the time after. */
    private static long feed(ViewCap c, double mspt, int players, double gen, long from, long forMs) {
        long t = from;
        for (; t < from + forMs; t += SAMPLE) c.sample(mspt, players, gen, t);
        return t;
    }

    @Test void startsAtNormal() {
        assertEquals(12, new ViewCap(limits()).cap());
    }

    @Test void healthyBusyServerHoldsNormal() {
        var c = new ViewCap(limits());
        feed(c, 20, 4, 0, 0, 3_600_000);         // between boost (15) and down (40): nothing moves
        assertEquals(12, c.cap());
    }

    @Test void quietServerClimbsSlowlyToTheCeilingAndNoFurther() {
        var c = new ViewCap(limits());
        long t = 0;
        int prev = c.cap();
        long first = -1;
        for (; t < 3_600_000; t += SAMPLE) {
            int v = c.sample(5, 3, 0, t);
            assertTrue(v - prev <= 1, "one step up at a time");
            if (v > prev && first < 0) first = t;
            prev = v;
        }
        assertEquals(16, c.cap(), "ceiling");
        assertTrue(first >= 60_000, "a full quiet window before the first step: " + first);
        assertEquals(ViewCap.Reason.QUIET, c.reason());
    }

    @Test void sustainedLagStepsDownFastToTheFloorAndNoFurther() {
        var c = new ViewCap(limits());
        long t = feed(c, 45, 10, 0, 0, 15_000);  // 0, 5, 10 s: the window is full at 10 s
        assertEquals(11, c.cap(), "first step after down-seconds");
        feed(c, 45, 10, 0, t, 600_000);
        assertEquals(8, c.cap(), "floor");
        assertEquals(ViewCap.Reason.LAG, c.reason());
    }

    @Test void hardLagStepsTwo() {
        var c = new ViewCap(limits());
        feed(c, 80, 10, 0, 0, 15_000);
        assertEquals(10, c.cap());
        assertEquals(ViewCap.Reason.HARD_LAG, c.reason());
        feed(c, 80, 10, 0, 15_000, 60_000);
        assertEquals(8, c.cap(), "never below the floor, even two at a time");
    }

    @Test void shortSpikesNeverLower() {
        var c = new ViewCap(limits());
        for (long t = 0; t < 600_000; t += SAMPLE) c.sample((t / SAMPLE) % 3 == 0 ? 200 : 20, 5, 0, t);
        assertEquals(12, c.cap());
    }

    @Test void noPumpingAfterAStepDown() {
        var c = new ViewCap(limits());
        long t = feed(c, 45, 5, 0, 0, 15_000);
        assertEquals(11, c.cap());
        long downAt = t - SAMPLE;
        // the server is quiet straight away: no step up until hold-seconds after the step down
        long firstUp = -1;
        for (; t < downAt + 900_000; t += SAMPLE) if (c.sample(5, 5, 0, t) > 11 && firstUp < 0) firstUp = t;
        assertTrue(firstUp - downAt >= 300_000, "held " + (firstUp - downAt) + " ms");
    }

    @Test void inTheBandNothingMoves() {
        var c = new ViewCap(limits());
        feed(c, 45, 5, 0, 0, 30_000);            // down to 10
        int v = c.cap();
        assertTrue(v < 12);
        feed(c, 30, 5, 0, 30_000, 3_600_000);    // 30: under down (40), over up (25)
        assertEquals(v, c.cap());
        feed(c, 20, 5, 0, 3_630_000, 3_600_000); // under up (25): back to normal ...
        assertEquals(12, c.cap());
        feed(c, 20, 5, 0, 7_230_000, 3_600_000); // ... but not above it (needs boost, 15)
        assertEquals(12, c.cap());
    }

    @Test void aCrowdOrNewTerrainKeepsItAtNormal() {
        var c = new ViewCap(limits());
        long t = feed(c, 5, 3, 0, 0, 3_600_000);
        assertEquals(16, c.cap());
        c.sample(5, 9, 0, t);                     // the 9th player joins
        assertEquals(12, c.cap(), "back to normal at once");
        assertEquals(ViewCap.Reason.CROWD, c.reason());
        t = feed(c, 5, 9, 0, t + SAMPLE, 3_600_000);
        assertEquals(12, c.cap(), "and stays there while crowded");
        t = feed(c, 5, 3, 0, t, 3_600_000);
        assertEquals(16, c.cap());
        c.sample(5, 3, 60, t);                    // someone flies into fresh terrain
        assertEquals(12, c.cap());
        assertEquals(ViewCap.Reason.TERRAIN, c.reason());
    }

    @Test void crowdNeverRaisesALaggingCap() {
        var c = new ViewCap(limits());
        long t = feed(c, 60, 12, 0, 0, 120_000);
        assertEquals(8, c.cap());
        c.sample(20, 12, 0, t);
        assertEquals(8, c.cap());
    }

    @Test void eachPlayerGetsTheLowerOfAskedAndCap() {
        assertEquals(12, ViewCap.forPlayer(32, 12));
        assertEquals(6, ViewCap.forPlayer(6, 12), "never more than they asked for");
        assertEquals(12, ViewCap.forPlayer(12, 12));
        assertEquals(12, ViewCap.forPlayer(0, 12), "unknown yet: the cap");
        assertEquals(12, ViewCap.forPlayer(-1, 12));
        assertEquals(2, ViewCap.forPlayer(1, 12), "Paper's minimum");
    }

    @Test void aPlayerGeneratingTerrainFastGetsTheFloor() {
        var c = new ViewCap(limits());
        assertEquals(12, c.forPlayer(32, 3.0), "a walker exploring: the cap");
        assertEquals(8, c.forPlayer(32, 30.0), "an elytra into fresh terrain: the floor");
        assertEquals(6, c.forPlayer(6, 30.0), "never more than asked for");
        c.sample(80, 3, 0, 0);
        c.sample(80, 3, 0, 10_000);
        c.sample(80, 3, 0, 20_000);
        assertEquals(8, c.cap());
        assertEquals(8, c.forPlayer(32, 30.0), "the floor is the floor");
    }

    @Test void newLimitsClampTheCap() {
        var c = new ViewCap(limits());
        feed(c, 5, 3, 0, 0, 3_600_000);
        assertEquals(16, c.cap());
        c.limits(new ViewCap.Limits(8, 10, 12, 40, 10, 50, 25, 15, 60, 300, 8, 40, 15));
        assertEquals(12, c.cap());
        assertEquals(ViewCap.Reason.CONFIG, c.reason());
    }

    @Test void badLimitsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ViewCap.Limits(10, 8, 16, 40, 10, 50, 25, 15, 60, 300, 8, 40, 15));
        assertThrows(IllegalArgumentException.class, () -> new ViewCap.Limits(8, 12, 40, 40, 10, 50, 25, 15, 60, 300, 8, 40, 15));
        assertThrows(IllegalArgumentException.class, () -> new ViewCap.Limits(1, 12, 16, 40, 10, 50, 25, 15, 60, 300, 8, 40, 15));
    }
}
