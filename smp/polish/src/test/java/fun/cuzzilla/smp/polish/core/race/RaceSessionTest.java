package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSession.Kind;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Out;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Phase;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Rules;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RaceSessionTest {
    static List<Out> of(List<Out> all, Kind k) {
        return all.stream().filter(o -> o.kind() == k).toList();
    }

    /** Ticks every 50 ms from `from` to `to`, collecting what came out. */
    static double run(RaceSession s, double from, double to, List<Out> out) {
        double t = from;
        for (; t <= to + 1e-9; t += 0.05) out.addAll(s.tick(t));
        return t;
    }

    static RaceSession formed(Rules r, double hold01) {
        RaceSession s = new RaceSession(r, 0, () -> hold01);
        s.join("a", "amy", 61.0);
        s.join("b", "bob", 60.0);
        s.join("c", "cat", Double.NaN);
        return s;
    }

    @Test void everyoneReadyGoesToTheGridEarlyInQualifyingOrder() {
        RaceSession s = formed(Rules.defaults(3).withGrid(RaceSession.Grid.QUALIFYING), 0.5);
        assertEquals(Phase.FORMING, s.phase());
        assertEquals(30, s.formingLeft(0), "forming: 30 s (car-game review)");
        assertTrue(s.ready("a", true, 5).stream().noneMatch(o -> o.kind() == Kind.GRID));
        s.ready("b", true, 5);
        List<Out> out = s.ready("c", true, 6);
        Out grid = of(out, Kind.GRID).get(0);
        assertEquals(List.of("b", "a", "c"), grid.order(), "fastest qualifier on pole, no time last");
        assertEquals(Phase.GRID, s.phase());
        assertEquals(0, s.driver("b").slot);
        assertTrue(s.join("d", "dan", 1).isEmpty(), "no joining once it's on the grid");
        assertFalse(s.canJoin("d"));
    }

    @Test void theFormingTimeStartsItOrCancelsIt() {
        RaceSession s = new RaceSession(Rules.defaults(3), 0, () -> 0.5);
        s.join("a", "amy", Double.NaN);
        s.join("a", "amy", Double.NaN);
        assertEquals(1, s.drivers().size(), "joining twice is once");
        List<Out> out = new ArrayList<>();
        run(s, 0, 61, out);
        assertTrue(s.warmUp(), "one driver is no race: a warm-up, for as long as they drive (12-27)");
        assertEquals(0, of(out, Kind.CANCELLED).size());
        run(s, 61, 121, out);
        assertEquals(1, of(out, Kind.CANCELLED).size(), "nobody drives it: off");
        assertEquals(Phase.CLOSED, s.phase());

        RaceSession t = new RaceSession(Rules.defaults(3), 0, () -> 0.5);
        t.join("a", "amy", Double.NaN);
        t.join("b", "bob", Double.NaN);
        t.ready("a", true, 1);
        out.clear();
        run(t, 0, 60.1, out);
        assertEquals(List.of("a", "b"), of(out, Kind.GRID).get(0).order(), "no times: the order they joined");
    }

    @Test void getReadyThenFiveLightsOneASecondThenARandomHoldThenGo() {
        RaceSession s = formed(Rules.defaults(3), 0.5);               // hold = 0.2 + 0.5 × 2.3 = 1.35 s
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("c", true, 0);
        List<Out> out = new ArrayList<>();
        run(s, 0, 1.9, out);
        assertTrue(of(out, Kind.GET_READY).isEmpty() && of(out, Kind.LIGHT).isEmpty(), "2 s on the grid first");
        assertTrue(Double.isNaN(s.goAt()), "lights out isn't known before the lights");
        run(s, 2.0, 4.9, out);
        assertEquals(List.of(3.0, 2.0, 1.0), of(out, Kind.GET_READY).stream().map(Out::value).toList(), "get ready: 3-2-1");
        assertTrue(of(out, Kind.LIGHT).isEmpty());
        assertEquals(0, s.lights());
        run(s, 5.0, 9.2, out);
        List<Out> lights = of(out, Kind.LIGHT);
        assertEquals(5, lights.size());
        assertEquals(List.of(1.0, 2.0, 3.0, 4.0, 5.0), lights.stream().map(Out::value).toList());
        assertEquals(5, s.lights());
        assertEquals(5.0 + 4 + 1.35, s.goAt(), 1e-9, "lights out known ahead (the release is stamped on it)");
        assertTrue(of(out, Kind.GO).isEmpty());
        run(s, 9.25, 11, out);
        Out go = of(out, Kind.GO).get(0);
        assertEquals(5.0 + 4 + 1.35, go.value(), 1e-9, "lights out exactly after the hold");
        assertEquals(go.value(), s.start(), 1e-9);
        assertEquals(Phase.RACING, s.phase());
        assertTrue(Double.isNaN(s.goAt()));
    }

    /** Car-game review: no jump start at all. The cars are held (engine running, brakes on) from the grid to GO. */
    @Test void carsAreHeldFromTheGridUntilGoAndNobodyIsPenalised() {
        RaceSession s = formed(Rules.defaults(3), 0);
        assertFalse(s.held(), "forming: free in the lobby");
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("c", true, 0);
        assertTrue(s.held(), "on the grid: held");
        List<Out> out = new ArrayList<>();
        run(s, 0, 6, out);
        assertTrue(s.held(), "during the lights: held");
        run(s, 6.05, 10, out);
        assertEquals(Phase.RACING, s.phase());
        assertFalse(s.held(), "released at GO");
        assertTrue(of(out, Kind.PENALTY).isEmpty());
        for (String d : List.of("a", "b", "c")) assertEquals(0.0, s.driver(d).penalty);
    }

    /** Drives a whole 3-lap race: a, then c 1 s behind but with a 5 s penalty, b lapped; results and places. */
    @Test void aRaceGivesResultsWithPenaltiesAndLappedCars() {
        RaceSession s = formed(Rules.defaults(3), 0);
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("c", true, 0);
        List<Out> out = new ArrayList<>();
        double t = run(s, 0, 10, out);
        double go = s.start();
        for (int w = 0; w < 3; w++) s.cut("c");                       // three warnings ...
        assertEquals(3, s.driver("c").warnings);
        List<Out> p = s.cut("c");                                     // ... then +5 s
        assertEquals(Kind.PENALTY, p.get(0).kind());
        assertEquals(5.0, s.driver("c").penalty);
        s.progress("a", 0, 2, go + 10, 100);
        List<Out> pos = s.progress("c", 0, 2, go + 10.5, 99);
        assertEquals(List.of("a", "c", "b"), of(pos, Kind.POSITIONS).get(0).order());
        assertTrue(s.progress("c", 0, 2, go + 10.5, 99).isEmpty(), "no change, nothing said");
        for (int lap = 1; lap <= 2; lap++) {
            s.lap("a", lap, 40, true, go + 40 * lap, t);
            s.lap("c", lap, 40.5, true, go + 40.5 * lap, t);
        }
        s.lap("b", 1, 50, true, go + 50, t);
        List<Out> fin = s.lap("a", 3, 40, true, go + 120, t);
        assertEquals(1, of(fin, Kind.FINISHED).size());
        assertTrue(of(fin, Kind.PLACE).isEmpty(), "c was last heard of before that: it could still have been first");
        List<Out> lapped = s.lap("b", 2, 50, true, go + 121, t);       // b crosses the line on lap 2 after the winner
        assertEquals(List.of("b"), of(lapped, Kind.PLACE).stream().map(Out::who).toList());
        assertEquals(3.0, of(lapped, Kind.PLACE).get(0).value(), "finished a lap down: behind everyone on the lead lap");
        List<Out> end = s.lap("c", 3, 40.5, true, go + 121.5, t);
        assertEquals(List.of("a 1.0", "c 2.0"), of(end, Kind.PLACE).stream().map(o -> o.who() + " " + o.value()).toList(), "every place is said before the results");
        assertTrue(of(end, Kind.PLACE).stream().allMatch(o -> end.indexOf(o) < end.indexOf(of(end, Kind.RESULTS).get(0))));
        Out res = of(end, Kind.RESULTS).get(0);
        assertEquals(List.of("a", "c", "b"), res.order());
        assertEquals(Phase.RESULTS, s.phase());
        assertEquals(1, s.finalPlace("a"));
        assertEquals(2, s.finalPlace("c"));
        assertEquals(126.5, s.driver("c").total(go), 1e-9, "121.5 + 5 s penalty");
        assertEquals(40, s.driver("a").best);
        assertTrue(s.cut("a").isEmpty() && s.lap("a", 4, 1, true, 0, 0).isEmpty(), "nothing counts after the end");
        out.clear();
        run(s, t, t + 15.1, out);
        assertEquals(1, of(out, Kind.CLOSED).size());
        assertEquals(Phase.CLOSED, s.phase());
    }

    @Test void aPenaltyCanCostAPlaceAtTheFinish() {
        RaceSession s = formed(Rules.defaults(1), 0);
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("c", true, 0);
        double t = run(s, 0, 10, new ArrayList<>());
        double go = s.start();
        for (int w = 0; w < 4; w++) s.cut("a");                       // +5 s for a
        s.lap("a", 1, 40, true, go + 40, t);
        s.lap("b", 1, 42, true, go + 42, t);
        s.leave("c", t);
        assertEquals(List.of("b", "a", "c"), s.positions(), "a crossed first, but 45 s > 42 s; c is out");
        assertEquals(1, s.finalPlace("b"));
        assertEquals(0, s.finalPlace("c"));
        assertEquals(0, s.finalPlace("ghost"));
    }

    /** A race on its way, one lap: a, b and c drove off. */
    private static RaceSession underWay() {
        RaceSession s = formed(Rules.defaults(1), 0);
        for (String d : List.of("a", "b", "c")) s.ready(d, true, 0);
        run(s, 0, 10, new ArrayList<>());
        return s;
    }

    private static List<String> places(List<Out> out) {
        return of(out, Kind.PLACE).stream().map(o -> o.who() + " " + (int) o.value()).toList();
    }

    /** Two cars over the line 14 ms apart, and the news of the first one arrives last (race-tab's gate, 2026-12-30: both were told "1st"). */
    @Test void inAPhotoFinishNobodyIsToldAPlaceThatIsTakenBack() {
        RaceSession s = underWay();
        double go = s.start(), t = go + 106;
        List<Out> out = new ArrayList<>();
        out.addAll(s.soonest("a", go + 105.40));
        out.addAll(s.soonest("b", go + 105.52));
        out.addAll(s.soonest("c", go + 90));
        out.addAll(s.lap("b", 1, 105.563, true, go + 105.563, t));
        assertEquals(1, of(out, Kind.FINISHED).size(), "that it is over, and the time, at once");
        assertTrue(places(out).isEmpty(), "a's last word is from before that");
        assertEquals(0, s.finalPlace("b"), "nothing to show yet");
        out.addAll(s.lap("a", 1, 105.549, true, go + 105.549, t + 0.2));
        assertTrue(places(out).isEmpty(), "c could be first too, as far as we know");
        out.addAll(s.soonest("c", go + 105.6));
        assertTrue(places(out).isEmpty(), "a car's clock may still be put right by some hundredths");
        out.addAll(s.soonest("c", go + 105.75));
        assertEquals(List.of("a 1", "b 2"), places(out), "best first, once each");
        assertEquals(1, s.finalPlace("a"));
        out.clear();
        out.addAll(s.soonest("c", go + 107));
        out.addAll(s.lap("c", 1, 108, true, go + 108, t + 3));
        assertEquals(List.of("c 3"), places(out));
    }

    /** A car far from the line can't be first any more, although nothing has been heard of it for seconds. */
    @Test void aDriverFarAwayHoldsNobodyUp() {
        RaceSession s = underWay();
        double go = s.start();
        List<Out> out = new ArrayList<>();
        s.soonest("b", go + 44);                                      // the last word at 38 s, 6 s from the line at best
        s.soonest("c", go + 43);
        out.addAll(s.lap("a", 1, 40, true, go + 40, go + 40.1));
        assertEquals(List.of("a 1"), places(out), "in the same moment");
    }

    /** With a penalty the place is open until whoever is behind has lost more than that. */
    @Test void aPenaltyKeepsThePlaceOpenForThatLong() {
        RaceSession s = underWay();
        double go = s.start();
        for (int w = 0; w < 4; w++) s.cut("a");                       // +5 s
        List<Out> out = new ArrayList<>();
        s.soonest("b", go + 39);
        s.soonest("c", go + 39);
        out.addAll(s.lap("a", 1, 40, true, go + 40, go + 40.1));
        out.addAll(s.soonest("b", go + 44));
        out.addAll(s.soonest("c", go + 46));
        assertTrue(places(out).isEmpty(), "b can still beat 45 s");
        out.addAll(s.lap("b", 1, 44.5, true, go + 44.5, go + 44.6));
        assertEquals(List.of("b 1", "a 2"), places(out));
    }

    /** Whoever the others wait for leaves: the places are said then. */
    @Test void aDriverWhoLeavesHoldsNobodyUp() {
        RaceSession s = underWay();
        double go = s.start();
        List<Out> out = new ArrayList<>();
        s.soonest("c", go + 60);
        out.addAll(s.lap("a", 1, 40, true, go + 40, go + 40.1));
        assertTrue(places(out).isEmpty(), "never heard of b");
        out.addAll(s.leave("b", go + 41));
        assertEquals(List.of("a 1"), places(out));
    }

    @Test void leavingIsADnfAndTheLastOneOutEndsIt() {
        RaceSession s = formed(Rules.defaults(2), 0);
        assertEquals(Kind.LEFT, s.leave("c", 1).get(0).kind(), "out of a forming race: just gone");
        assertEquals(2, s.drivers().size());
        assertTrue(s.leave("nobody", 1).isEmpty());
        s.ready("a", true, 1);
        s.ready("b", true, 1);
        assertEquals(Phase.GRID, s.phase());
        List<Out> out = s.leave("a", 2);
        assertEquals(Kind.DNF, out.get(0).kind());
        assertEquals(Phase.GRID, s.phase(), "one car still on the grid: it races alone");
        assertTrue(s.leave("a", 2).isEmpty(), "out once");
        out = s.leave("b", 2);
        assertEquals(Phase.CLOSED, s.phase(), "nobody left on the grid");
        assertEquals(1, of(out, Kind.CLOSED).size());
    }

    @Test void theWinnerStartsTheClockForEveryoneElse() {
        RaceSession s = formed(Rules.defaults(1), 0);
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("c", true, 0);
        double t = run(s, 0, 10, new ArrayList<>());
        double go = s.start();
        s.progress("b", 0, 1, go + 5, 50);
        s.progress("c", 0, 3, go + 30, 300);
        s.lap("a", 1, 40, true, go + 40, t);
        s.leave("b", go + 41);
        List<Out> out = new ArrayList<>();
        run(s, go + 41, go + 40 + 60.1, out);
        assertEquals("c", of(out, Kind.TIMED_OUT).get(0).who(), "c never got back to the line");
        assertTrue(of(out, Kind.DNF).isEmpty(), "but isn't out");
        assertEquals(List.of("a", "c", "b"), of(out, Kind.RESULTS).get(0).order(), "c went further than b");
        assertEquals(2, s.finalPlace("c"));
        assertEquals(0, s.finalPlace("b"), "b left");
    }

    @Test void aReadyGridCanAlsoComeFromSomeoneLeaving() {
        RaceSession s = formed(Rules.defaults(1), 0);
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        s.ready("b", false, 0);
        s.ready("b", true, 0);
        assertEquals(Phase.FORMING, s.phase(), "c isn't ready");
        List<Out> out = s.leave("c", 1);
        assertEquals(1, of(out, Kind.GRID).size(), "everyone left is ready");
        assertTrue(s.ready("a", false, 2).isEmpty(), "too late to un-ready");
    }

    @Test void gridOrders() {
        Rules rev = new Rules(1, 2, 8, 60, 3, 1, 0.2, 3, 3, 5, 60, 15, RaceSession.Grid.REVERSE);
        RaceSession s = formed(rev, 0);
        s.ready("a", true, 0);
        s.ready("b", true, 0);
        assertEquals(List.of("a", "c", "b"), of(s.ready("c", true, 0), Kind.GRID).get(0).order(), "slowest first, no time in the middle");
        Rules rnd = new Rules(1, 2, 8, 60, 3, 1, 0.2, 3, 3, 5, 60, 15, RaceSession.Grid.RANDOM);
        RaceSession r = formed(rnd, 0.0);                             // the source always says 0: a fixed shuffle
        r.ready("a", true, 0);
        r.ready("b", true, 0);
        assertEquals(List.of("b", "c", "a"), of(r.ready("c", true, 0), Kind.GRID).get(0).order());
        Rules two = new Rules(1, 2, 2, 60, 3, 1, 0.2, 3, 3, 5, 60, 15, RaceSession.Grid.QUALIFYING);
        RaceSession full = formed(two, 0);
        assertEquals(2, full.drivers().size(), "the grid is full at its slots");
        assertThrows(IllegalArgumentException.class, () -> new RaceSession(new Rules(0, 2, 8, 60, 3, 1, 0.2, 3, 3, 5, 60, 15,
                RaceSession.Grid.QUALIFYING), 0, () -> 0));
        assertEquals(1, s.rules().laps());
    }
}
