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

    /** Across the infield at 10 b/s; in the given ticks one wheel clips the road's edge (the edge is jagged: whole blocks). */
    static List<Limits.Cut> clipping(Limits l, java.util.function.IntPredicate clips) {
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);
        int n = 113;
        for (int i = 1; i <= n; i++) {
            double f = (double) i / n, x = 60 + 40 * f, z = 40 * f;
            double[][] w = wheels(x, z);
            if (l.allOff(w) && clips.test(i)) w[0] = new double[] {60, 0};
            Limits.Cut cut = l.step(t + i * DT, x, z, w);
            if (cut != null) cuts.add(cut);
        }
        line(l, 100, 40, 100, 60, 10, t + n * DT, cuts);
        return cuts;
    }

    @Test void aWheelThatClipsTheEdgeForATickHidesNoCut() {
        // e2e 2026-12-27: a wheel on one block of the road for one tick, just after leaving it, and the driver's own pace
        // was forgotten: the rest was judged at the reference's (twice as fast), a cut of 0.44 s became 1.27 s lost
        for (Limits.Reference ref : new Limits.Reference[] {(from, len) -> len / 20.0, null}) {
            for (int at = 1; at <= 113; at++) {
                final int k = at;
                List<Limits.Cut> cuts = clipping(new Limits(c, ref, 1.0), i -> i == k);
                assertEquals(1, cuts.size(), "one excursion, one cut, with a clip in tick " + k + ": " + cuts);
            }
        }
    }

    @Test void clippingTheEdgeAllTheWayHidesNoCut() {
        for (Limits.Reference ref : new Limits.Reference[] {(from, len) -> len / 20.0, null})
            assertEquals(1, clipping(new Limits(c, ref, 1.0), i -> i % 8 == 0).size(), "many small pieces are one cut");
    }

    /** Along the outer edge from x = 5 at 10 b/s, then {lateral z, speed, seconds} pieces; the reference does 20 b/s. */
    static List<Limits.Cut> edge(double[][] pieces) {
        Limits l = new Limits(c0, (from, len) -> len / 20.0, 0.2);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, -4, 30, -4, 10, 0, cuts), x = 30;
        for (double[] p : pieces) {
            int n = (int) Math.round(p[2] / DT);
            for (int i = 0; i < n; i++) {
                t += DT;
                x += p[1] * DT;
                Limits.Cut cut = l.step(t, x, p[0], wheels(x, p[0]));
                if (cut != null) cuts.add(cut);
            }
        }
        line(l, x, -4, x + 5, -4, 10, t, cuts);
        return cuts;
    }

    static final SquareCourse c0 = new SquareCourse(true);

    @Test void twoSmallRunsOverTheEdgeAreNotOneCut() {
        // each saves 0.15 s (15 b/s for 0.3 s, at the driver's own pace 10): nothing. Really back on in between, however short
        for (double back = DT; back < 1; back += DT)
            assertEquals(List.of(), edge(new double[][] {{-7.5, 15, 0.3}, {-5, 10, back}, {-7.5, 15, 0.3}}), "back on for " + back);
    }

    @Test void slidingAlongTheEdgeIsNoCut() {
        double[][] in = new double[60][];                          // one wheel pair in and out, tick by tick, 5 % faster than before
        for (int i = 0; i < in.length; i++) in[i] = new double[] {i % 3 == 0 ? -6.5 : -7.5, 10.5, DT};
        assertEquals(List.of(), edge(in));
    }

    @Test void aSpinThatEndsOnTheRoadIsNoCut() {
        assertEquals(List.of(), edge(new double[][] {{-7.5, 8, 0.3}, {-8, 4, 0.5}, {-6.5, 2, DT}, {-7.5, 1, 0.5}, {-7.2, 0, 1}, {-5, 3, 1}}));
    }

    @Test void pushedOffAndBackIsNoCut() {
        // shoved sideways, a jolt forward with it (13 b/s), clipping the edge on the way, then slower back
        assertEquals(List.of(), edge(new double[][] {{-7.5, 13, 0.2}, {-6.5, 13, DT}, {-8, 11, 0.4}, {-7.5, 9, 0.3}, {-5, 10, 0.5}}));
    }

    @Test void aResetForgetsTheExcursionAndItsPace() {
        Limits l = new Limits(c, (from, len) -> len / 20.0, 0.2);
        List<Limits.Cut> cuts = new ArrayList<>();
        double t = line(l, 5, 0, 60, 0, 10, 0, cuts);
        t = line(l, 60, 0, 90, 30, 10, t, cuts);                     // on the way across
        l.teleported();
        t = line(l, 30, -7.5, 36, -7.5, 15, t, cuts);                // placed by the edge, straight off and on again
        line(l, 36, -4, 60, -4, 10, t, cuts);
        assertEquals(List.of(), cuts);
    }

    /**
     * The lap the live rule missed (e2e 2026-12-27, Quarry Dash, quad, 44-64 s of a counted 155.092): off with all four
     * wheels for 48 blocks, and 40 ms after leaving a wheel clipped one block of the road. Seen or missed by where the
     * server's tick fell; it has to be seen at every one. The track is a copy: the real one may change.
     */
    @Test void theClippedCutOnQuarryDashIsCaughtAtEveryTick() throws Exception {
        BuiltTrack t;
        List<PoseTrace.Pose> path;
        try (var y = LimitsTest.class.getResourceAsStream("/race/clipped-cut-track.yml"); var p = LimitsTest.class.getResourceAsStream("/race/clipped-cut-path.txt")) {
            t = TrackBuild.build(TrackSpec.parse(new String(y.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), "quarry_dash.yml"));
            path = PoseTrace.decode(new String(p.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim());
        }
        double[][] mounts = {{0.37, -0.15}, {-0.37, -0.15}, {0.37, -1.46}, {-0.37, -1.46}};
        for (int ms = 0; ms < 50; ms += 2) {
            Limits l = new Limits(new TrackCourse(t), (from, len) -> len / 11.8, 0.2);
            List<Limits.Cut> cuts = new ArrayList<>();
            for (double at = ms / 1000.0; at < (path.size() - 1) / 10.0; at += DT) {
                int i = (int) (at * 10);
                double u = at * 10 - i;
                PoseTrace.Pose a = path.get(i), b = path.get(i + 1);
                double x = a.x() + (b.x() - a.x()) * u, z = a.z() + (b.z() - a.z()) * u;
                double yaw = Math.toRadians(a.yaw() + (((b.yaw() - a.yaw()) % 360 + 540) % 360 - 180) * u), fx = -Math.sin(yaw), fz = Math.cos(yaw);
                double[][] w = new double[4][];
                for (int k = 0; k < 4; k++) w[k] = new double[] {x + fz * mounts[k][0] + fx * mounts[k][1], z - fx * mounts[k][0] + fz * mounts[k][1]};
                Limits.Cut cut = l.step(at, x, z, w);
                if (cut != null) cuts.add(cut);
            }
            assertEquals(1, cuts.size(), "tick at " + ms + " ms: " + cuts);
            assertEquals(0.4, cuts.get(0).saved(), 0.12, "tick at " + ms + " ms");   // (one pace for the whole stretch here)
        }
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
