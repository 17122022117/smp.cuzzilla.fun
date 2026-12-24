package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ResetLoopTest {
    /** Reset poses 50 blocks apart along a straight: k steps back = 50 k blocks back; 4 of them. */
    private static double[] pose(int k) {
        return k > 3 ? null : new double[] {1000 - 50 * k, 0};
    }

    @Test void stuckAgainAtTheSamePoseGoesFartherBackEachTime() {
        ResetLoop l = new ResetLoop();
        double t = 100;
        int k = l.stuck(t, ResetLoopTest::pose);
        assertEquals(0, k, "the first stuck reset: the usual pose");
        for (int want = 1; want <= 3; want++) {
            double[] p = pose(k);
            l.placed(p[0], p[1], t + 1, true);
            t += 8;                                                   // stuck again 7 s after the placement
            k = l.stuck(t, ResetLoopTest::pose);
            assertEquals(want, k, "repeat " + want);
        }
        l.placed(pose(k)[0], 0, t + 1, true);
        assertEquals(3, l.stuck(t + 8, ResetLoopTest::pose), "no pose farther back: stays on the last one");
    }

    @Test void afterTheWindowOrAnotherKindOfResetItStartsOver() {
        ResetLoop l = new ResetLoop();
        l.placed(1000, 0, 100, true);
        assertEquals(1, l.stuck(110, ResetLoopTest::pose));
        l.placed(950, 0, 111, true);
        assertEquals(0, l.stuck(111 + ResetLoop.WINDOW + 1, ResetLoopTest::pose), "long after: the usual pose");
        l.placed(1000, 0, 200, true);
        l.placed(1000, 0, 201, false);                                // a menu reset in between
        assertEquals(0, l.stuck(205, ResetLoopTest::pose));
    }

    @Test void stuckSomewhereElseIsNotALoop() {
        ResetLoop l = new ResetLoop();
        l.placed(1000, 0, 100, true);
        assertEquals(0, l.stuck(105, k -> k > 3 ? null : new double[] {1400 - 50 * k, 0}), "a later reset pose");
    }
}
