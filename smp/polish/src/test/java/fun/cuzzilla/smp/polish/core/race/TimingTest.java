package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.Timing.Event;
import fun.cuzzilla.smp.polish.core.race.Timing.Kind;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimingTest {
    static final double DT = 1 / 20.0;   // a server tick (the physics steps finer; any spacing works)

    /** Drives along the centreline from distance d0 to d1 at `speed` b/s starting at time t0; collects every event. */
    static double drive(Timing tm, boolean circuit, double d0, double d1, double speed, double t0, List<Event> out) {
        double t = t0;
        double dir = Math.signum(d1 - d0);
        for (double d = d0; dir > 0 ? d <= d1 + 1e-9 : d >= d1 - 1e-9; d += dir * speed * DT) {
            double[] p = SquareCourse.at(circuit, d);
            out.addAll(tm.move(t, p[0], p[1]));
            t += DT;
        }
        return t - DT;
    }

    static List<Event> of(List<Event> ev, Kind k) {
        return ev.stream().filter(e -> e.kind() == k).toList();
    }

    @Test void aFlyingLapIsTimedToTheInterpolatedCrossings() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        // start 3.3 blocks before the line (off the 0.5-block step grid), two laps and a bit at 10 b/s
        drive(tm, true, -3.3, 2 * 400 + 5, 10, 0, ev);
        List<Event> starts = of(ev, Kind.LAP_START), laps = of(ev, Kind.LAP);
        assertEquals(0.33, starts.get(0).time(), 1e-9, "crossing interpolated between two ticks");
        assertEquals(2, laps.size());
        assertEquals(40.0, laps.get(0).value(), 1e-9);
        assertEquals(40.0, laps.get(1).value(), 1e-9);
        assertTrue(laps.get(0).valid() && laps.get(0).best());
        assertEquals(0.0, laps.get(1).delta(), 1e-9);
        assertFalse(laps.get(1).best(), "a tie is not a new best");
        assertEquals(6, of(ev, Kind.CHECKPOINT).size(), "gates 1..3 on each lap");
        assertEquals(2, tm.laps());
        assertEquals(40.0, tm.bestLap(), 1e-9);
        assertEquals(1, tm.expected(), "on the next lap, gate 1 is next");
    }

    @Test void sectorsSplitTheLapAndShowTheGapToTheBestLap() {
        SquareCourse c = new SquareCourse(true);
        Timing tm = new Timing(c, false);
        assertEquals(2, tm.sectors(), "gate 2 is a sector line, the finish ends the second");
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -2, 400, 10, 0, ev);                  // lap 1 at 10 b/s: sectors 20 s + 20 s
        List<Event> lap1 = of(ev, Kind.SECTOR);
        assertEquals(20.0, lap1.get(0).value(), 1e-9);
        assertEquals(20.0, lap1.get(1).value(), 1e-9);
        assertTrue(Double.isNaN(lap1.get(0).delta()), "nothing to compare with yet");
        ev.clear();
        t = drive(tm, true, 400 + 0.5, 600, 20, t + DT, ev);             // first half of lap 2 at 20 b/s
        t = drive(tm, true, 600 + 0.5, 800, 10, t + DT, ev);
        List<Event> s = of(ev, Kind.SECTOR);
        assertEquals(10.0, s.get(0).value(), 0.06);
        assertEquals(-10.0, s.get(0).delta(), 0.06, "10 s up on the best lap's first sector");
        assertTrue(s.get(0).best());
        assertEquals(-0.025, s.get(1).delta(), 1e-9, "the faster run onto the sector line: 25 ms up");
        assertTrue(s.get(1).best());
        Event cp1 = of(ev, Kind.CHECKPOINT).get(0);
        assertEquals(1, cp1.gate());
        assertEquals(-5.0, cp1.delta(), 0.06, "at gate 1 (a quarter lap): 5 s up");
        Event lap = of(ev, Kind.LAP).get(0);
        assertEquals(30.0, lap.value(), 0.06);
        assertEquals(-10.0, lap.delta(), 0.06);
        assertTrue(lap.best());
        assertEquals(-10.0, tm.lastDelta(), 0.06);
        ev.clear();
        t = drive(tm, true, 800 + 0.5, 1000, 20, t + DT, ev);           // lap 3: lap 2 again, to the millisecond
        drive(tm, true, 1000 + 0.5, 1200, 10, t + DT, ev);
        List<Event> s3 = of(ev, Kind.SECTOR);
        assertEquals(s.get(0).value(), s3.get(0).value());
        assertEquals(s.get(1).value(), s3.get(1).value());
        assertFalse(s3.get(0).best() || s3.get(1).best(), "equal, not better");
        assertFalse(of(ev, Kind.LAP).get(0).best(), "a tied lap isn't a new best either");
    }

    @Test void backwardsIsTheWrongWayAndNeverCounts() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        drive(tm, true, 10, -390, 10, 0, ev);                            // a whole lap the wrong way round
        assertEquals(1, of(ev, Kind.WRONG_WAY).size(), "said once, not at every gate");
        assertTrue(of(ev, Kind.LAP).isEmpty());
        assertTrue(of(ev, Kind.LAP_START).isEmpty());
    }

    @Test void spinningBackOverAGateTakesItBackAndTheLaterCrossingCounts() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -1, 105, 10, 0, ev);                  // over the line and gate 1 (at 100)
        assertEquals(2, tm.passed());
        t = drive(tm, true, 104, 95, 10, t + DT, ev);                    // back over gate 1
        assertEquals(1, tm.passed());
        assertEquals(1, of(ev, Kind.WRONG_WAY).size());
        t = drive(tm, true, 96, 400, 10, t + DT, ev);
        List<Event> cps = of(ev, Kind.CHECKPOINT);
        assertEquals(1, cps.get(0).gate());
        assertEquals(1, cps.get(1).gate(), "gate 1 counted again ...");
        assertTrue(cps.get(1).value() > cps.get(0).value(), "... later");
        Event lap = of(ev, Kind.LAP).get(0);
        assertTrue(lap.valid());
        assertEquals(40 + 1.9, lap.value(), 0.06, "the spin cost the time it took");
    }

    @Test void backingOverTheLineKeepsTheLapClock() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -1, 3, 10, 0, ev);
        double start = tm.lapStart();
        t = drive(tm, true, 2.5, -2, 10, t + DT, ev);
        assertEquals(0, tm.passed());
        drive(tm, true, -1.5, 3, 10, t + DT, ev);
        assertEquals(1, tm.passed());
        assertEquals(start, tm.lapStart(), "re-crossing never restarts the clock (no free restarts)");
        assertEquals(1, of(ev, Kind.LAP_START).size());
    }

    /** A cut through the infield skips gate 1: in a race the lap waits until the missed gate is crossed. */
    @Test void aMissedCheckpointHoldsTheLapInARace() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -1, 40, 10, 0, ev);                   // over the line, along the bottom edge (x 90)
        // straight across the infield to the top edge, past gate 2 (x 50 on the top edge)
        for (int i = 1; i <= 40; i++) ev.addAll(tm.move(t + i * DT, 90 - i, 2.5 * i));
        t += 40 * DT;
        for (int i = 1; i <= 30; i++) ev.addAll(tm.move(t + i * DT, 50 - i, 100));
        t += 30 * DT;
        List<Event> missed = of(ev, Kind.MISSED);
        assertEquals(1, missed.size());
        assertEquals(1, missed.get(0).gate(), "names the gate that's missing");
        assertEquals(1, tm.expected());
        drive(tm, true, 280, 400, 10, t + DT, ev);                       // on round to the line
        assertTrue(of(ev, Kind.LAP).isEmpty(), "no lap without every gate");
        assertEquals(1, missed.size(), "said once per gate");
    }

    @Test void inTimeTrialTheLineClosesALapWithMissedGatesAsInvalid() {
        Timing tm = new Timing(new SquareCourse(true), true);
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -1, 40, 10, 0, ev);
        for (int i = 1; i <= 40; i++) ev.addAll(tm.move(t + i * DT, 90 - i, 2.5 * i));
        t += 40 * DT;
        for (int i = 1; i <= 30; i++) ev.addAll(tm.move(t + i * DT, 50 - i, 100));
        t += 30 * DT;
        t = drive(tm, true, 280, 400 + 50, 10, t + DT, ev);
        List<Event> laps = of(ev, Kind.LAP);
        assertEquals(1, laps.size());
        assertFalse(laps.get(0).valid());
        assertEquals("missed checkpoint", laps.get(0).invalid());
        assertTrue(Double.isNaN(tm.bestLap()), "never a best");
        assertEquals(2, of(ev, Kind.LAP_START).size(), "the next lap started at the line");
        assertNull(tm.invalid(), "and it is clean");
    }

    @Test void anInvalidatedLapIsTimedButNeverABest() {
        Timing tm = new Timing(new SquareCourse(true), true);
        List<Event> ev = new ArrayList<>();
        tm.invalidate("before any lap");
        assertNull(tm.invalid(), "nothing to invalidate before a lap starts");
        double t = drive(tm, true, -1, 100, 10, 0, ev);
        tm.invalidate("track limits");
        tm.invalidate("reset");
        assertEquals("track limits", tm.invalid(), "the first reason stays");
        drive(tm, true, 100.5, 805, 10, t + DT, ev);
        List<Event> laps = of(ev, Kind.LAP);
        assertFalse(laps.get(0).valid());
        assertEquals("track limits", laps.get(0).invalid());
        assertTrue(laps.get(1).valid() && laps.get(1).best(), "the next lap is clean and the first best");
        assertTrue(Double.isNaN(laps.get(1).delta()));
        List<Event> s = of(ev, Kind.SECTOR);
        assertFalse(s.get(0).valid(), "an invalid lap's sectors are no bests either");
        assertFalse(s.get(0).best());
    }

    @Test void aStandingStartTimesLapOneFromTheLights() {
        Timing tm = new Timing(new SquareCourse(true), false);
        tm.startClock(5.0);                                              // lights out at t 5, car 8 blocks before the line
        List<Event> ev = new ArrayList<>();
        drive(tm, true, -8, 403, 10, 5.0, ev);
        assertTrue(of(ev, Kind.LAP_START).size() == 1, "only the start of lap 2 (lap 1 began with the lights)");
        Event lap1 = of(ev, Kind.LAP).get(0);
        assertEquals(1, lap1.lap());
        assertEquals(40.8, lap1.value(), 1e-9, "the run from the grid to the line is part of lap 1");
        assertEquals(1, tm.laps());
    }

    @Test void aSprintFinishesOnceAtItsLastGate() {
        SquareCourse c = new SquareCourse(false);
        Timing tm = new Timing(c, false);
        assertEquals(2, tm.sectors(), "gate 2 + the finish");
        List<Event> ev = new ArrayList<>();
        drive(tm, false, -5, 140, 10, 0, ev);
        List<Event> laps = of(ev, Kind.LAP);
        assertEquals(1, laps.size());
        assertEquals(10.0, laps.get(0).value(), 1e-9);
        assertEquals(3, laps.get(0).gate(), "finished at the last gate");
        assertTrue(laps.get(0).valid() && laps.get(0).best());
        assertEquals(2, of(ev, Kind.CHECKPOINT).size(), "gates 1 and 2 (the finish is the LAP)");
        assertEquals(-1, tm.expected(), "nothing left to cross");
        assertTrue(tm.move(100, 200, 0).isEmpty());
        assertEquals(2, of(ev, Kind.SECTOR).size());
        assertEquals(6.667, of(ev, Kind.SECTOR).get(0).value(), 1e-12, "official times are to the millisecond");
    }

    @Test void aTeleportIsNeverAMove() {
        Timing tm = new Timing(new SquareCourse(true), false);
        List<Event> ev = new ArrayList<>();
        double t = drive(tm, true, -1, 5, 10, 0, ev);
        tm.teleported();
        ev.addAll(tm.move(t + DT, 100, 60));                             // placed past gate 1: no crossing on the way
        ev.addAll(tm.move(t + 2 * DT, 100, 61));
        assertTrue(of(ev, Kind.CHECKPOINT).isEmpty() && of(ev, Kind.MISSED).isEmpty());
        assertEquals(1, tm.passed());
        assertTrue(tm.move(t + 2 * DT, 100, 62).isEmpty(), "a pose at the same time is ignored");
    }

    @Test void aSeededBestGivesDeltasFromTheFirstLap() {
        Timing tm = new Timing(new SquareCourse(true), false);
        tm.seedBest(50, new double[] {0, 12.5, 25, 37.5});
        tm.seedBest(-1, new double[] {0, 1, 2, 3});                      // ignored
        tm.seedBest(10, new double[] {0, 1});                            // ignored (wrong gate count)
        assertEquals(50, tm.bestLap());
        List<Event> ev = new ArrayList<>();
        drive(tm, true, -1, 401, 10, 0, ev);
        assertEquals(-2.5, of(ev, Kind.CHECKPOINT).get(0).delta(), 0.06);
        assertEquals(-5.0, of(ev, Kind.SECTOR).get(0).delta(), 0.06);
        assertEquals(-10.0, of(ev, Kind.LAP).get(0).delta(), 0.06);
        assertEquals(40, tm.bestSplits()[0], 0.06, "the best's finish slot holds the lap");
        assertEquals(0, tm.splits()[0], 1e-9, "the new lap began at the line");
        assertFalse(Double.isNaN(tm.lapTime(0)));
    }

    @Test void twoGatesOnOneMoveCountInTheirOrderAlongTheMove() {
        // a tight course: gate 0 at x 10, gate 1 at x 12, both forward +x; a sprint with the finish at x 30
        Course c = new Course() {
            final List<Gate> g = List.of(new Gate(0, 10, -5, 10, 5, 1, 0, false), new Gate(1, 12, -5, 12, 5, 1, 0, false),
                    new Gate(2, 30, -5, 30, 5, 1, 0, false));
            public List<Gate> gates() { return g; }
            public boolean circuit() { return false; }
            public double length() { return 30; }
            public boolean onTrack(double x, double z) { return true; }
            public double distanceAlong(double x, double z) { return x; }
        };
        Timing tm = new Timing(c, false);
        List<Event> ev = new ArrayList<>(tm.move(0, 9, 0));
        ev.addAll(tm.move(1, 13, 0));                                    // over both in one step
        assertEquals(Kind.LAP_START, ev.get(0).kind());
        assertEquals(0.25, ev.get(0).time(), 1e-9);
        assertEquals(Kind.CHECKPOINT, ev.get(1).kind());
        assertEquals(0.75, ev.get(1).time(), 1e-9);
        assertEquals(0.5, ev.get(1).value(), 1e-9);
    }

    @Test void aCourseNeedsOrderedGates() {
        Course one = new SquareCourse(true) {
            @Override public List<Gate> gates() { return List.of(super.gates().get(0)); }
        };
        assertThrows(IllegalArgumentException.class, () -> new Timing(one, false));
        Course shuffled = new SquareCourse(true) {
            @Override public List<Gate> gates() { return List.of(super.gates().get(1), super.gates().get(0)); }
        };
        assertThrows(IllegalArgumentException.class, () -> new Timing(shuffled, false));
    }

    @Test void gateCrossingEdges() {
        Course.Gate g = new Course.Gate(0, 0, -5, 0, 5, 1, 0, false);
        assertEquals(0.5, g.crossing(-1, 0, 1, 0), 1e-12);
        assertEquals(-0.5, g.crossing(1, 0, -1, 0), 1e-12);
        assertTrue(Double.isNaN(g.crossing(0, 0, 1, 0)), "a move starting on the plane: its previous move crossed");
        assertTrue(g.crossing(0, 0, -1, 0) < 0, "on the plane counts as past it: backing off it is backwards");
        // a pose a rounding error off the plane (gates sit on the track's sample points): exactly one of its moves crosses
        Course.Gate tilted = new Course.Gate(0, 95.185102505446, 17.652217104040663, 98.37226360792454, -18.20642207966021,
                0.9960733106583577, 0.08853225284662578, false);
        double[] p = {96.28, -0.3214}, on = {96.77868305668527, -0.2771024878097744}, q = {97.27, -0.2328};
        int hits = (Double.isNaN(tilted.crossing(p[0], p[1], on[0], on[1])) ? 0 : 1)
                + (Double.isNaN(tilted.crossing(on[0], on[1], q[0], q[1])) ? 0 : 1);
        assertEquals(1, hits);
        assertEquals(1.0, g.crossing(-1, 0, 0, 0), 1e-12, "a move ending on the plane crosses");
        assertTrue(Double.isNaN(g.crossing(-1, 6, 1, 6)), "beside the gate");
        assertTrue(Double.isNaN(g.crossing(-1, 0, -1, 3)), "parallel");
        assertTrue(Double.isNaN(g.crossing(-1, 0, -0.5, 0)), "short of it");
        Course.Gate skew = new Course.Gate(0, 0, -5, 0, 5, 0, 1, false);  // direction along the gate itself: never crossed
        assertTrue(Double.isNaN(skew.crossing(-1, 0, 1, 0)));
    }
}
