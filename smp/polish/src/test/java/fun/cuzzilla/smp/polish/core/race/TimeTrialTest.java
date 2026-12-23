package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimeTrialTest {
    static final double DT = 1 / 20.0;

    record Run(List<Timing.Event> events, List<TimeTrial.CutNote> cuts, double t) {
    }

    static Run line(TimeTrial tt, double x0, double z0, double x1, double z1, double speed, double t, Run acc) {
        double len = Math.hypot(x1 - x0, z1 - z0);
        int n = Math.max(1, (int) Math.ceil(len / (speed * DT)));
        for (int i = 1; i <= n; i++) {
            double f = (double) i / n, x = x0 + f * (x1 - x0), z = z0 + f * (z1 - z0);
            TimeTrial.Step s = tt.pose(t + i * DT, x, z, LimitsTest.wheels(x, z));
            acc.events.addAll(s.events());
            if (s.cut() != null) acc.cuts.add(s.cut());
        }
        return new Run(acc.events, acc.cuts, t + n * DT);
    }

    static List<Timing.Event> laps(Run r) {
        return r.events().stream().filter(e -> e.kind() == Timing.Kind.LAP).toList();
    }

    /** A clean lap of the square, then one with an infield cut: the second is invalid with "track limits", said once. */
    @Test void aCutLapIsTimedButInvalid() {
        TimeTrial tt = new TimeTrial(new SquareCourse(true), null, 1.0, null, Double.NaN);
        Run r = new Run(new ArrayList<>(), new ArrayList<>(), 0);
        r = line(tt, 40, 0, 100, 0, 10, r.t(), r);
        r = line(tt, 100, 0, 100, 100, 10, r.t(), r);
        r = line(tt, 100, 100, 0, 100, 10, r.t(), r);
        r = line(tt, 0, 100, 0, 0, 10, r.t(), r);
        r = line(tt, 0, 0, 60, 0, 10, r.t(), r);                         // lap 1 done at x 50
        assertTrue(laps(r).get(0).valid());
        r = line(tt, 60, 0, 100, 40, 10, r.t(), r);                      // cut the first corner
        r = line(tt, 100, 40, 100, 100, 10, r.t(), r);
        r = line(tt, 100, 100, 0, 100, 10, r.t(), r);
        r = line(tt, 0, 100, 0, 30, 10, r.t(), r);
        r = line(tt, 0, 30, 30, 0, 10, r.t(), r);                        // and the last one
        r = line(tt, 30, 0, 60, 0, 10, r.t(), r);
        Timing.Event lap2 = laps(r).get(1);
        assertFalse(lap2.valid());
        assertEquals("track limits", lap2.invalid());
        assertEquals(1, r.cuts().size(), "the second cut on the same lap isn't said again");
        assertEquals(2, tt.limits().cuts());
        assertSame(tt.timing(), tt.timing());
    }

    @Test void aResetLapNeverCountsButTheNextOneDoes() {
        TimeTrial tt = new TimeTrial(new SquareCourse(true), null, 1.0, new double[] {0, 100, 200, 300}, 400);
        Run r = new Run(new ArrayList<>(), new ArrayList<>(), 0);
        r = line(tt, 40, 0, 100, 0, 10, r.t(), r);
        tt.reset();
        r = line(tt, 100, 10, 100, 100, 10, r.t() + 1, r);              // placed on the next edge, driving on
        r = line(tt, 100, 100, 0, 100, 10, r.t(), r);
        r = line(tt, 0, 100, 0, 0, 10, r.t(), r);
        r = line(tt, 0, 0, 100, 0, 10, r.t(), r);
        r = line(tt, 100, 0, 100, 100, 10, r.t(), r);
        r = line(tt, 100, 100, 0, 100, 10, r.t(), r);
        r = line(tt, 0, 100, 0, 0, 10, r.t(), r);
        r = line(tt, 0, 0, 60, 0, 10, r.t(), r);
        List<Timing.Event> l = laps(r);
        assertEquals("reset", l.get(0).invalid());
        assertTrue(l.get(1).valid());
        assertTrue(l.get(1).best(), "40 s beats the seeded 400");
        assertNotNull(tt.timing().bestSplits());
        assertTrue(r.cuts().isEmpty());
    }

    @Test void beforeTheFirstLineNothingIsJudged() {
        TimeTrial tt = new TimeTrial(new SquareCourse(true), null, 0.0, null, Double.NaN);
        Run r = new Run(new ArrayList<>(), new ArrayList<>(), 0);
        r = line(tt, 0, 60, 0, 40, 10, 0, r);                            // own pace on the fourth edge ...
        r = line(tt, 0, 40, 30, 0, 10, r.t(), r);                        // ... cut to the first, short of the line
        assertTrue(r.cuts().isEmpty(), "no lap running yet: nothing to invalidate");
    }
}
