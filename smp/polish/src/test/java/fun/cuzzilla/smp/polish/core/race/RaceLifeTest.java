package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceSession.Kind;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Out;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Phase;
import fun.cuzzilla.smp.polish.core.race.RaceSession.Rules;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** The whole life of a race, with 1, 2, 3 and 8 drivers: whatever anyone does or doesn't do, it ends, and it says who goes where. */
class RaceLifeTest {
    static final Rules RULES = new Rules(1, 2, 8, 30, 2, 1, 0.2, 2.5, 3, 5, 60, 25, RaceSession.Grid.REVERSE);

    static List<Out> of(List<Out> all, Kind k) {
        return all.stream().filter(o -> o.kind() == k).toList();
    }

    /** A race played by a script: what happened is in {@code out}. */
    static final class Play {
        final RaceSession s;
        final List<Out> out = new ArrayList<>();
        final List<String> all = new ArrayList<>();
        double t;

        Play(int drivers) {
            s = new RaceSession(RULES, 0, () -> 0.5);
            for (int i = 0; i < drivers; i++) {
                all.add("d" + i);
                out.addAll(s.join("d" + i, "driver " + i, 50 + i, 40));
            }
        }

        Play run(double seconds) {
            for (double end = t + seconds; t < end; t += 0.05) out.addAll(s.tick(t));
            return this;
        }

        Play until(Phase p) {
            for (double end = t + 1000; s.phase() != p; t += 0.05) {
                assertTrue(t < end, "never got to " + p + ", stuck in " + s.phase());
                out.addAll(s.tick(t));
            }
            return this;
        }

        Play ready() {
            for (String d : all) out.addAll(s.ready(d, true, t));
            return this;
        }

        void gate(String d, int passed) {
            out.addAll(s.progress(d, 0, passed, t, passed * 80));
        }

        void finish(String d) {
            out.addAll(s.lap(d, 1, t - s.start(), true, t, t));
        }

        void leave(String d) {
            out.addAll(s.leave(d, t));
        }

        /** Everyone drives and finishes, a second apart. */
        Play race() {
            ready().until(Phase.RACING);
            for (int g = 1; g < 5; g++) for (String d : run(8).all) gate(d, g);
            for (String d : all) run(1).finish(d);
            assertEquals(Phase.RESULTS, s.phase());
            return this;
        }

        List<String> again() {
            List<Out> a = of(out, Kind.AGAIN);
            return a.isEmpty() ? List.of() : a.get(0).order();
        }
    }

    @TestFactory List<DynamicTest> aWholeRaceThenEveryoneAgain() {
        return List.of(2, 3, 8).stream().map(n -> DynamicTest.dynamicTest(n + " drivers", () -> {
            Play p = new Play(n).race();
            assertEquals(1, of(p.out, Kind.GRID).size());
            assertEquals(n, of(p.out, Kind.GRID).get(0).order().size(), "all of them on the grid");
            assertEquals(n, of(p.out, Kind.FINISHED).size());
            for (String d : p.all) assertTrue(p.s.vote(d, RaceVote.Choice.NEXT));
            p.run(0.1);
            assertEquals(p.all, p.again(), "everyone answered: at once, all of them");
            assertEquals(1.0, of(p.out, Kind.AGAIN).get(0).value(), "the next track");
            assertEquals(Phase.CLOSED, p.s.phase());
            assertTrue(p.out.indexOf(of(p.out, Kind.AGAIN).get(0)) < p.out.indexOf(of(p.out, Kind.CLOSED).get(0)));
            // the next race the way RaceGame.again makes it: everyone joins, then everyone is ready
            Play q = new Play(n).ready();
            assertEquals(n, of(q.out, Kind.GRID).get(0).order().size());
        })).toList();
    }

    /** Owner's audit 12-27: alone in a race you opened you drive, until the next driver makes it one. */
    @Test void aloneItIsAWarmUpUntilTheNextDriver() {
        Play p = new Play(1);
        assertTrue(p.s.warmUp());
        p.ready();
        for (int i = 0; i < 10; i++) {                            // ten minutes of laps, ready or not
            p.run(60);
            p.s.alive(p.t);
        }
        assertEquals(Phase.FORMING, p.s.phase());
        assertEquals(30, p.s.formingLeft(p.t), "the clock stands still");
        p.out.addAll(p.s.join("d1", "late", Double.NaN, 40, p.t));
        assertFalse(p.s.warmUp());
        assertEquals(1, of(p.out, Kind.GATHER).size(), "to the boxes");
        assertEquals(30, p.s.formingLeft(p.t), "it forms from now, not from ten minutes ago");
        p.run(5);
        assertEquals(Phase.FORMING, p.s.phase(), "the newcomer isn't ready");
        p.leave("d1");
        assertEquals(1, of(p.out, Kind.WARM_UP).size(), "alone again: driving again");
        assertTrue(p.run(100).s.warmUp());
        p.out.addAll(p.s.join("d2", "later", Double.NaN, 40, p.t));
        p.out.addAll(p.s.ready("d2", true, p.t));
        assertEquals(Phase.GRID, p.s.phase());
        assertEquals(2, of(p.out, Kind.GRID).get(0).order().size());
    }

    @Test void theLastOneLeavingAWarmUpClosesIt() {
        Play p = new Play(1).run(100);
        p.leave("d0");
        p.run(0.1);
        assertEquals(Phase.CLOSED, p.s.phase());
        Play idle = new Play(1).run(121);
        assertEquals(1, of(idle.out, Kind.CANCELLED).size(), "nobody at the wheel for two minutes");
        assertEquals(Phase.CLOSED, idle.s.phase());
    }

    /** "Race again": everyone in it is ready, and it still waits ten seconds for whoever is late. */
    @Test void aRematchWaitsForWhoeverIsLate() {
        RaceSession s = new RaceSession(RULES, 100, () -> 0.5, 10);
        s.join("a", "amy", 50, 40, 100);
        s.join("b", "bob", 51, 40, 100);
        assertTrue(s.driver("a").ready && s.driver("b").ready, "nobody has to say so again");
        assertEquals(10, s.formingLeft(100));
        assertTrue(s.tick(109.9).isEmpty());
        assertEquals(1, of(s.join("c", "cat", 52, 40, 109.9), Kind.JOINED).size(), "late, and in");
        List<Out> out = s.tick(110);
        assertEquals(3, of(out, Kind.GRID).get(0).order().size());

        RaceSession one = new RaceSession(RULES, 100, () -> 0.5, 10);   // only one came along: a warm-up
        one.join("a", "amy", 50, 40, 100);
        assertTrue(one.tick(115).isEmpty() && one.warmUp());
        one.join("b", "bob", 51, 40, 150);
        assertTrue(one.tick(159).isEmpty(), "ten seconds from here for a third");
        assertEquals(1, of(one.tick(160.1), Kind.GRID).size());

        RaceSession wait = new RaceSession(RULES, 100, () -> 0.5, 10);   // somebody isn't ready after all
        wait.join("a", "amy", 50, 40, 100);
        wait.join("b", "bob", 51, 40, 100);
        wait.ready("b", false, 101);
        assertTrue(wait.tick(111).isEmpty());
        assertEquals(1, of(wait.ready("b", true, 112), Kind.GRID).size());
    }

    @TestFactory List<DynamicTest> theVoteDecidesWhoeverStaysSilent() {
        return List.of(2, 3, 8).stream().map(n -> DynamicTest.dynamicTest(n + " drivers", () -> {
            Play p = new Play(n).race();
            p.s.vote("d0", RaceVote.Choice.NEXT);
            p.run(24.5);
            assertEquals(Phase.RESULTS, p.s.phase(), "still time to answer");
            p.run(1);
            assertEquals(Phase.CLOSED, p.s.phase());
            assertEquals(p.all, p.again(), "the silent ones come along");
            Play none = new Play(n).race().run(26);
            assertEquals(none.all, none.again(), "nobody answered: the same track again");
            assertEquals(0.0, of(none.out, Kind.AGAIN).get(0).value());
        })).toList();
    }

    @Test void whoeverLeftDuringTheRaceOrTheVoteIsntWaitedFor() {
        Play p = new Play(3).race();
        p.leave("d1");                                            // the lobby, or the connection
        p.s.vote("d0", RaceVote.Choice.SAME);
        p.s.vote("d2", RaceVote.Choice.SAME);
        p.run(0.1);
        assertEquals(List.of("d0", "d2"), p.again());
        assertFalse(p.s.vote("d1", RaceVote.Choice.SAME));

        Play q = new Play(3).ready().until(Phase.RACING);
        for (int g = 1; g < 4; g++) for (String d : q.run(5).all) q.gate(d, g);
        q.finish("d0");
        q.leave("d0");                                            // finished, then gone, while the others still race
        q.finish("d1");
        q.finish("d2");
        assertEquals(Phase.RESULTS, q.s.phase());
        assertEquals(1, q.s.finalPlace("d0"), "their place stays");
        q.s.vote("d1", RaceVote.Choice.SAME);
        q.s.vote("d2", RaceVote.Choice.SAME);
        assertEquals(List.of("d1", "d2"), q.run(0.1).again());
    }

    /** Found with real clients 12-27: whoever was put back to the start again and again had driven, and was left behind. */
    @Test void whoeverDroveAndWasPutBackToTheStartStillComesAlong() {
        Play p = new Play(3).ready().until(Phase.RACING);
        for (int g = 1; g < 5; g++) for (String d : p.run(5).all) p.gate(d, g);
        p.gate("d2", 0);                                          // reset after reset, backwards over the gates
        p.run(20).finish("d0");
        p.finish("d1");
        p.until(Phase.RESULTS);
        assertTrue(p.s.driver("d2").timedOut);
        p.s.vote("d0", RaceVote.Choice.SAME);
        assertEquals(List.of("d0", "d1", "d2"), p.run(26).again().stream().sorted().toList());
    }

    @Test void oneLeftAfterTheRace() {
        Play asked = new Play(2).race();
        asked.leave("d0");
        asked.s.vote("d1", RaceVote.Choice.SAME);
        assertEquals(List.of("d1"), asked.run(0.1).again(), "they asked for a race: it opens, others can join");
        Play silent = new Play(2).race();
        silent.leave("d0");
        silent.run(26);
        assertEquals(List.of(), silent.again(), "nobody asked: the lobby");
        assertEquals(Phase.CLOSED, silent.s.phase());
        Play nobody = new Play(2).race();
        nobody.leave("d0");
        nobody.leave("d1");
        nobody.run(0.1);
        assertEquals(Phase.CLOSED, nobody.s.phase(), "nobody left: over at once");
        assertEquals(List.of(), nobody.again());
    }

    @Test void theOneAsleepAtTheWheelGoesToTheLobby() {
        Play p = new Play(3).ready().until(Phase.RACING);
        for (int g = 1; g < 5; g++) {
            p.run(8);
            p.gate("d0", g);
            p.gate("d1", g);
        }
        p.finish("d0");
        p.finish("d1");
        p.until(Phase.RESULTS);
        assertEquals("d2", of(p.out, Kind.TIMED_OUT).get(0).who());
        assertEquals(List.of("d0", "d1"), p.run(26).again());
    }

    @Test void aRaceNobodyDrivesEnds() {
        for (int n : new int[] {2, 3, 8}) {
            Play p = new Play(n).ready().until(Phase.RACING);
            p.run(100);
            p.gate("d1", 1);
            p.run(119);
            assertEquals(Phase.RACING, p.s.phase(), "a gate less than two minutes ago");
            p.run(2);
            assertEquals(Phase.RESULTS, p.s.phase());
            assertEquals(n, of(p.out, Kind.DNF).size());
            assertEquals(0, p.s.finalPlace("d1"), "no win for a race nobody drove");
            p.run(26);
            assertEquals(Phase.CLOSED, p.s.phase());
            assertEquals(List.of(), p.again(), "never moved, never answered: the lobby, not race after race");
        }
    }

    @Test void theTimeAfterTheWinnerFollowsTheDriversOwnCar() {
        RaceSession s = new RaceSession(RULES, 0, () -> 0.5);
        s.join("fast", "fast", 70, 70);
        s.join("slow", "slow", 100, 100);                         // 1.3 x 100 = 130 s
        s.join("short", "short", 40, 40);                         // 1.3 x 40 < 60 s
        s.join("new", "new", Double.NaN);
        for (String d : List.of("fast", "slow", "short", "new")) s.ready(d, true, 0);
        List<Out> out = new ArrayList<>();
        double t = 0;
        for (; s.phase() != Phase.RACING; t += 0.05) out.addAll(s.tick(t));
        for (String d : List.of("fast", "slow", "short", "new")) s.progress(d, 0, 1, t, 10);
        s.progress("slow", 0, 7, t, 700);
        s.progress("new", 0, 5, t, 500);
        s.progress("short", 0, 3, t, 300);
        double won = t + 70;
        out.addAll(s.lap("fast", 1, 70, true, won, won));
        for (t = won; t < won + 59.9; t += 0.05) out.addAll(s.tick(t));
        assertTrue(of(out, Kind.TIMED_OUT).isEmpty());
        for (; t < won + 129.9; t += 0.05) out.addAll(s.tick(t));
        assertEquals(List.of("short", "new"), of(out, Kind.TIMED_OUT).stream().map(Out::who).toList());
        assertEquals(Phase.RACING, s.phase(), "the slow car still has time");
        for (; t < won + 130.2; t += 0.05) out.addAll(s.tick(t));
        assertEquals(List.of("fast", "slow", "new", "short"), of(out, Kind.RESULTS).get(0).order(), "by distance");
        assertTrue(of(out, Kind.DNF).isEmpty(), "nobody is out");
        assertEquals(2, s.finalPlace("slow"));
        assertEquals(4, s.finalPlace("short"));
        assertEquals(0.7, s.driver("slow").share(1, 1000), 1e-9);
        assertEquals(0, s.driver("slow").share(1, 0), 1e-9);
    }

    /** On the grid the distance along a circuit is nearly a whole lap: before the line that is no distance at all. */
    @Test void theShareDrivenStartsAtTheLine() {
        Play p = new Play(2).ready().until(Phase.RACING);
        p.s.progress("d0", 0, 0, p.t, 990);
        assertEquals(0, p.s.driver("d0").share(3, 1000), 1e-9);
        p.s.progress("d0", 1, 5, p.t, 500);
        assertEquals(0.5, p.s.driver("d0").share(3, 1000), 1e-9);
    }

    @Test void newDriversStartInTheMiddleOfAReverseGrid() {
        double x = Double.NaN;
        assertEquals("70 ? 60", grid(60, x, 70));
        assertEquals("60 ?", grid(x, 60), "one has a time: they are on pole, not the newcomer");
        assertEquals("80 70 ? ? 60", grid(x, 60, 70, x, 80));
        assertEquals("80 70 ? ? ? ? 60 50", grid(x, x, x, x, 50, 60, 70, 80));
        assertEquals("? ?", grid(x, x));
        assertEquals("70 60 50", grid(50, 60, 70), "the owner's reverse grid");
    }

    private static String grid(double... best) {
        RaceSession s = new RaceSession(RULES, 0, () -> 0.5);
        for (int i = 0; i < best.length; i++) s.join("d" + i, "d" + i, best[i]);
        List<Out> out = new ArrayList<>();
        for (int i = 0; i < best.length; i++) out.addAll(s.ready("d" + i, true, 0));
        List<String> order = of(out, Kind.GRID).get(0).order();
        for (int i = 0; i < order.size(); i++) assertEquals(i, s.driver(order.get(i)).slot);
        return String.join(" ", order.stream().map(d -> s.driver(d).qualifying).map(q -> Double.isNaN(q) ? "?" : Integer.toString((int) (double) q)).toList());
    }

    @Test void aFreedBoxIsTakenAgainNeverSharedWhileItForms() {
        Play p = new Play(3);
        p.leave("d0");
        p.s.join("late", "late", Double.NaN);
        assertEquals(0, p.s.driver("late").box, "the box d0 left (two cars stood in d2's before)");
        assertEquals(List.of(1, 2, 0), p.s.drivers().stream().map(d -> d.box).toList());
    }

    /** Someone leaves or drops out at every moment there is: the others' race goes on, and always ends. */
    @TestFactory List<DynamicTest> leavingAtEveryPhase() {
        List<DynamicTest> tests = new ArrayList<>();
        for (int n : new int[] {1, 2, 3, 8})
            for (Phase at : List.of(Phase.FORMING, Phase.GRID, Phase.LIGHTS, Phase.RACING, Phase.RESULTS)) {
                if (n == 1 && at != Phase.FORMING) continue;      // one driver never gets further
                for (int leaving : new int[] {1, n})
                    tests.add(DynamicTest.dynamicTest(leaving + " of " + n + " in " + at, () -> leavingAt(n, at, leaving)));
            }
        return tests;
    }

    private static void leavingAt(int n, Phase at, int leaving) {
        Play p = new Play(n);
        if (at == Phase.RESULTS) p.race();
        else if (at != Phase.FORMING) p.ready().until(at);
        List<String> gone = new ArrayList<>(p.all.subList(0, leaving)), stay = new ArrayList<>(p.all.subList(leaving, n));
        for (String d : gone) p.leave(d);
        p.all.removeAll(gone);
        if (at == Phase.FORMING) p.ready();
        for (int i = 0; i < 1200 && p.s.phase() != Phase.CLOSED; i++) {
            p.run(1);
            if (p.s.phase() == Phase.RACING) for (String d : stay) p.gate(d, 1 + i / 10);
            if (p.s.phase() == Phase.RACING && i > 60) for (String d : stay) p.finish(d);
        }
        assertEquals(Phase.CLOSED, p.s.phase(), "it ends");
        assertEquals(1, of(p.out, Kind.CLOSED).size());
        for (String d : gone) assertFalse(p.again().contains(d), d + " left and isn't dragged along");
        boolean raced = !of(p.out, Kind.RESULTS).isEmpty();
        assertEquals(raced && stay.size() >= 2 ? stay : List.of(), p.again());
        if (at == Phase.FORMING && stay.size() < 2) assertEquals(1, of(p.out, Kind.CANCELLED).size());
    }
}
