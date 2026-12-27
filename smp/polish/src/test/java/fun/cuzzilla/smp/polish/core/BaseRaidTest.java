package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.BaseRaid.Step;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BaseRaidTest {
    static final long MIN = 60_000;
    final BaseRaid r = new BaseRaid(new BaseRaid.Config(8 * MIN, 30_000, 10 * MIN, 0.5));
    long now = 1_000_000;
    Step last = Step.IDLE;

    /** Looks at it four times a second. */
    void go(long ms, boolean hitting, boolean defended) {
        for (long t = 0; t < ms && last != Step.FALLEN; t += 250) {
            now += 250;
            last = r.step(now, hitting, defended);
        }
    }

    @Test void eightMinutesOfHitting() {
        now += 250;
        assertEquals(Step.STARTED, r.step(now, true, true));
        go(8 * MIN - 500, true, true);
        assertEquals(Step.GOING, last);
        go(1000, true, true);
        assertEquals(Step.FALLEN, last);
    }

    @Test void stoppingKeepsItThirtySecondsThenItFallsSlowly() {
        go(4 * MIN, true, true);
        double p = r.progress();
        go(30_000, false, true);
        assertEquals(p, r.progress(), 1e-6);
        assertFalse(r.falling(now));
        go(60_000, false, true);
        assertTrue(r.falling(now));
        assertEquals(p - 0.5 / 8, r.progress(), 0.001);
        go(20 * MIN, false, true);
        assertFalse(r.running());
        now += 250;
        assertEquals(Step.STARTED, r.step(now, true, true), "a new raid, a new alarm");
    }

    @Test void nobodyHomeNoRaid() {
        go(5 * MIN, true, false);
        assertEquals(Step.UNDEFENDED, last);
        assertFalse(r.running());
    }

    @Test void loggingOffMidRaidGivesTenMinutes() {
        go(MIN, true, true);
        go(7 * MIN + 1000, true, false);
        assertEquals(Step.FALLEN, last);
    }

    @Test void afterTheGraceItStandsStillAndFallsBack() {
        go(MIN, true, true);
        go(9 * MIN + 30_000, false, false);
        go(29_000, true, false);
        assertEquals(0, r.running() ? 1 : 0, "it fell back to nothing in the pause and can't be started undefended");
        assertEquals(Step.UNDEFENDED, last);
    }

    @Test void hittingPastTheGraceGetsNobodyFurther() {
        go(MIN, true, true);                       // defended until here
        go(4 * MIN, false, false);
        BaseRaid slow = new BaseRaid(new BaseRaid.Config(30 * MIN, 30_000, 10 * MIN, 0.5));
        long t = 0;
        for (; t <= MIN; t += 250) slow.step(t, true, true);
        for (; t <= 11 * MIN; t += 250) assertEquals(Step.GOING, slow.step(t, true, false), "" + t);
        double p = slow.progress();
        for (; t <= 14 * MIN; t += 250) assertEquals(Step.UNDEFENDED, slow.step(t, true, false));
        assertTrue(slow.progress() < p);
        assertEquals(Step.GOING, slow.step(t, true, true), "somebody came home: it goes on from where it is");
    }

    @Test void aFrozenServerBreaksNothing() {
        go(10_000, true, true);
        double p = r.progress();
        now += 20 * MIN;
        r.step(now, true, true);
        assertTrue(r.progress() <= p + 1000.0 / (8 * MIN) + 1e-9);
    }
}
