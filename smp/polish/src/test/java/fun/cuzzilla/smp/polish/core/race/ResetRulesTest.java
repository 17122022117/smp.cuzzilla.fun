package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ResetRulesTest {
    @Test void arrivalCountsOnlyCarsComingRoundTheLoop() {
        var others = List.of(new ResetRules.Other(100, 20), new ResetRules.Other(190, 0), new ResetRules.Other(250, 30));
        assertEquals(5.0, ResetRules.arrival(200, 1000, others), 1e-9, "100 blocks behind at 20/s; the stopped one isn't coming");
        assertEquals(950 / 30.0, ResetRules.arrival(200, 1000, List.of(new ResetRules.Other(250, 30))), 1e-9, "just past: a lap away");
        assertEquals(Double.POSITIVE_INFINITY, ResetRules.arrival(200, 1000, List.of()));
        assertEquals(1.0, ResetRules.arrival(10, 1000, List.of(new ResetRules.Other(980, 30))), 1e-9, "across the line");
    }

    @Test void aSprintNeverWaitsForCarsAlreadyPast() {
        assertEquals(Double.POSITIVE_INFINITY, ResetRules.arrival(200, 0, List.of(new ResetRules.Other(250, 30))));
        assertEquals(2.5, ResetRules.arrival(200, 0, List.of(new ResetRules.Other(150, 20))), 1e-9);
    }

    @Test void placesWithAGapOrAfterTheCap() {
        assertFalse(ResetRules.mayPlace(1.5, 0));
        assertTrue(ResetRules.mayPlace(2.5, 0));
        assertFalse(ResetRules.mayPlace(0.5, 4.9));
        assertTrue(ResetRules.mayPlace(0.5, 5.0), "capped: placed anyway");
    }

    @Test void stuckNeedsThreeSlowSecondsAndNoContactForOne() {
        var w = new ResetRules.Watch();
        assertFalse(w.stuck(0.5, 0));
        assertFalse(w.stuck(0.5, 2.9));
        assertTrue(w.stuck(0.5, 3.0));
        assertFalse(w.stuck(0.5, 3.1), "once");
        var pile = new ResetRules.Watch();
        pile.stuck(0.2, 0);
        pile.contact(2.5);
        assertFalse(pile.stuck(0.2, 3.2), "touched another car 0.7 s ago: racing, not stuck");
        assertTrue(pile.stuck(0.2, 3.5));
        var going = new ResetRules.Watch();
        going.stuck(0.2, 0);
        assertFalse(going.stuck(1.5, 2));
        assertFalse(going.stuck(0.2, 4), "slow again from 4 s");
        assertTrue(going.stuck(0.2, 7));
    }

    @Test void wrongWayForThreeSeconds() {
        var w = new ResetRules.Watch();
        assertFalse(w.wrongWay(true, 0));
        assertFalse(w.wrongWay(false, 2), "turned round: starts again");
        assertFalse(w.wrongWay(true, 2.5));
        assertFalse(w.wrongWay(true, 5.4));
        assertTrue(w.wrongWay(true, 5.5));
    }
}
