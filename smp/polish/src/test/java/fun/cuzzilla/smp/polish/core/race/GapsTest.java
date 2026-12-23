package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class GapsTest {
    @Test void aGapIsMeasuredWhereBothCarsWere() {
        Gaps g = new Gaps();
        g.passed("a", 1, 1, 10.0);
        g.passed("a", 1, 2, 20.0);
        g.passed("b", 1, 1, 11.5);
        assertEquals(1.5, g.gap("a", "b"), 1e-9);
        g.passed("a", 1, 3, 30.0);
        assertEquals(1.5, g.gap("a", "b"), 1e-9, "changes only when the car behind passes a gate");
        g.passed("b", 1, 2, 22.25);
        assertEquals(2.25, g.gap("a", "b"), 1e-9);
        assertTrue(Double.isNaN(g.gap("b", "a")), "b never got to a's latest point");
        assertTrue(Double.isNaN(g.gap("a", "nobody")));
    }

    @Test void lapsDown() {
        Gaps g = new Gaps();
        g.passed("a", 3, 2, 100);
        g.passed("b", 2, 5, 90);
        assertEquals(0, g.lapsDown("a", "b"), "less than a lap behind");
        g.passed("b", 2, 1, 80);
        g.passed("c", 1, 2, 80);
        assertEquals(2, g.lapsDown("a", "c"));
        g.forget("a");
        assertEquals(0, g.lapsDown("a", "c"));
    }
}
