package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LimitsTest {
    static final double DT = 1 / 20.0;
    final SquareCourse c = new SquareCourse(true);

    /** The four wheels of a 2 × 4 block car pointing along +x at (x, z). */
    static double[][] wheels(double x, double z) {
        return new double[][] {{x - 2, z - 1}, {x - 2, z + 1}, {x + 2, z - 1}, {x + 2, z + 1}};
    }

    /** Drives straight from (x0,z0) to (x1,z1) at `speed`, from time t; collects cuts; returns the end time. */
    static double line(Limits l, double x0, double z0, double x1, double z1, double speed, double t, List<Limits.Cut> cuts) {
        double len = Math.hypot(x1 - x0, z1 - z0);
        int n = (int) Math.ceil(len / (speed * DT));
        for (int i = 1; i <= n; i++) {
            double f = (double) i / n, x = x0 + f * (x1 - x0), z = z0 + f * (z1 - z0);
            Limits.Cut cut = l.step(t + i * DT, x, z, wheels(x, z));
            if (cut != null) cuts.add(cut);
        }
        return t + n * DT;
    }

    @Test void cuttingAcrossTheInfieldIsCaught() {
        Limits l = new Limits(c, null, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);                // on track: the car's own pace is 10 b/s
        t = line(l, 60, 0, 100, 40, 10, t, cuts);                    // straight across the corner's infield
        line(l, 100, 40, 100, 60, 10, t, cuts);
        assertEquals(1, cuts.size());
        Limits.Cut cut = cuts.get(0);
        assertTrue(cut.saved() > 1.0, "saved " + cut.saved());
        assertTrue(cut.fromDist() < 50 && cut.toDist() > 50, "the corner (at 50 from the line) was skipped");
        assertEquals(1, l.cuts());
        assertFalse(l.off());
    }

    @Test void aSlideOntoTheRunOffGainsNothing() {
        Limits l = new Limits(c, null, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 40, 0, 10, 0, cuts);
        t = line(l, 40, 0, 45, -10, 10, t, cuts);                    // wide, all four wheels off
        assertTrue(l.off());
        t = line(l, 45, -10, 70, -10, 10, t, cuts);                  // along the gravel at the same speed
        line(l, 70, -10, 80, 0, 10, t, cuts);                        // back on
        assertTrue(cuts.isEmpty(), "lost time if anything: " + cuts);
    }

    @Test void theTracksReferenceWinsOverTheCarsOwnPace() {
        // a reference that takes 1 s per 5 blocks (slower than the car): even a slide along the edge "saves" time
        Limits l = new Limits(c, (from, len) -> len / 5.0, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 40, 0, 10, 0, cuts);
        t = line(l, 40, 0, 45, -10, 10, t, cuts);
        t = line(l, 45, -10, 70, -10, 10, t, cuts);
        line(l, 70, -10, 80, 0, 10, t, cuts);
        assertEquals(1, cuts.size());
        Limits nan = new Limits(c, (from, len) -> Double.NaN, 1.0);       // no reference for this stretch: own pace
        cuts.clear();
        t = line(nan, 5, 0, 60, 0, 10, 0, cuts);
        t = line(nan, 60, 0, 100, 40, 10, t, cuts);
        line(nan, 100, 40, 100, 60, 10, t, cuts);
        assertEquals(1, cuts.size());
    }

    @Test void aDriverSlowerThanTheReferenceIsJudgedAtTheirOwnPace() {
        // the reference does 20 b/s, the car 10: across the infield it skips ~80 blocks (4 s for the reference, 8 s
        // for this car) in 5.7 s. Against the bare reference it "lost" time; at its own pace it saved over 2 s.
        Limits l = new Limits(c, (from, len) -> len / 20.0, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);
        t = line(l, 60, 0, 100, 40, 10, t, cuts);
        line(l, 100, 40, 100, 60, 10, t, cuts);
        assertEquals(1, cuts.size(), cuts.toString());
        assertTrue(cuts.get(0).saved() > 2.0, "saved " + cuts.get(0).saved());
        // ... and the same slow car sliding along the gravel at its own speed still gains nothing
        Limits slide = new Limits(c, (from, len) -> len / 20.0, 1.0);
        cuts.clear();
        t = line(slide, 5, 0, 40, 0, 10, 0, cuts);
        t = line(slide, 40, 0, 45, -10, 10, t, cuts);
        t = line(slide, 45, -10, 70, -10, 10, t, cuts);
        line(slide, 70, -10, 80, 0, 10, t, cuts);
        assertTrue(cuts.isEmpty(), cuts.toString());
    }

    @Test void nothingIsJudgedWithoutAPace() {
        Limits l = new Limits(c, null, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 12, 0, 1, 0, cuts);                 // crawling: 1 b/s for the whole pace window
        t = line(l, 12, 0, 12, 8, 1, t, cuts);                       // off the edge at the same crawl
        t = line(l, 12, 8, 60, 30, 20, t, cuts);                     // then a dash across
        line(l, 60, 30, 100, 40, 20, t, cuts);
        assertTrue(cuts.isEmpty(), "a crawl says nothing about the pace");
    }

    @Test void comingBackBehindWhereItLeftGainsNothing() {
        Limits l = new Limits(c, null, 0.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);
        t = line(l, 60, 0, 60, -12, 10, t, cuts);
        t = line(l, 60, -12, 30, -12, 10, t, cuts);                  // backwards on the gravel
        line(l, 30, -12, 30, 0, 10, t, cuts);
        assertTrue(cuts.isEmpty());
    }

    @Test void aResetEndsTheExcursionUnjudged() {
        Limits l = new Limits(c, null, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);
        t = line(l, 60, 0, 90, 30, 10, t, cuts);
        assertTrue(l.off());
        l.teleported();
        assertFalse(l.off());
        line(l, 100, 30, 100, 60, 10, t, cuts);                      // placed back on track
        assertTrue(cuts.isEmpty());
    }

    @Test void oneWheelOnTheKerbIsOnTrack() {
        Limits l = new Limits(c, null, 1.0);
        assertFalse(l.allOff(new double[][] {{50, 6}, {50, 8}, {54, 8}, {54, 9}}), "one wheel at the kerb's edge");
        assertTrue(l.allOff(new double[][] {{50, 6.5}, {50, 8}, {54, 8}, {54, 9}}));
        assertFalse(l.allOff(new double[0][]), "no wheels: no judgement");
    }

    @Test void aCutOverTheLineWrapsTheDistance() {
        // across the infield at the start corner: from the fourth edge to the first, over the line's distance wrap
        Limits l = new Limits(c, null, 1.0);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 0, 95, 0, 40, 10, 0, cuts);
        t = line(l, 0, 40, 70, 0, 10, t, cuts);
        Limits.Cut cut = null;
        t = line(l, 70, 0, 79, 0, 10, t, cuts);
        if (!cuts.isEmpty()) cut = cuts.get(0);
        assertNotNull(cut, "caught across the wrap");
        assertTrue(cut.fromDist() > 300 && cut.toDist() < 10, cut.toString());
        assertNull(l.step(t + DT, 79.5, 0, wheels(79.5, 0)));
    }
}
