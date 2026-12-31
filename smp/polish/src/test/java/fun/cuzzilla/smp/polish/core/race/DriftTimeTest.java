package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** The time limit of a drift run (docs/DRIFT-PLAN.md § The time limit). */
class DriftTimeTest {
    private static final double FINISH = 500;

    /** Drives straight on at {@code speed} from {@code at} for {@code seconds}, twenty poses a second. */
    private static DriftTime.Now go(DriftTime d, double from, double at, double speed, double seconds) {
        DriftTime.Now n = DriftTime.Now.WAITING;
        for (int i = 0; i <= Math.round(seconds * 20); i++) n = d.pose(from + i / 20.0, 0, at + speed * i / 20.0, at + speed * i / 20.0);
        return n;
    }

    @Test
    void theClockWaitsUntilTheCarMoves() {
        DriftTime d = new DriftTime(60, FINISH);
        assertEquals(DriftTime.Now.WAITING, go(d, 100, 8, 0, 90), "standing at the start costs nothing");
        assertEquals(60, d.left());
        assertEquals(DriftTime.Now.WAITING, go(d, 190.05, 8.2, 0, 5), "nor does the car settling on its springs");
        assertEquals(DriftTime.Now.RUNNING, go(d, 195.1, 8.2, 10, 10));
        assertEquals(50, d.left(), 0.3);
    }

    @Test
    void theWayLeftNeverGrowsForWhoDrivesOn() throws Exception {
        for (String map : List.of("dockyard", "cedar_pass", "old_town")) {
            java.nio.file.Path dir = java.nio.file.Path.of("race", "tracks");
            while (!java.nio.file.Files.exists(dir)) dir = java.nio.file.Path.of("..").resolve(dir);
            BuiltTrack t = TrackBuild.build(TrackSpec.parse(java.nio.file.Files.readString(dir.resolve(map + ".yml")), map));
            double finish = t.gates(BuiltTrack.GateKind.FINISH).get(0).s();
            for (double beside : new double[] {0, 3, -3, 5, -5}) {
                long shown = -1;
                int back = 0;
                double last = Double.NaN;
                for (int i = 0; i + 1 < t.samples.size(); i++) for (int k = 0; k < 10; k++) {
                    BuiltTrack.Sample p = t.samples.get(i), q = t.samples.get(i + 1);
                    double u = k / 10.0, hx = p.hx() + (q.hx() - p.hx()) * u, hz = p.hz() + (q.hz() - p.hz()) * u;
                    double s = t.distanceAlong(p.x() + (q.x() - p.x()) * u - beside * hz, p.z() + (q.z() - p.z()) * u + beside * hx);
                    if (s < 0 || s > finish) continue;
                    if (s < last) back++;
                    last = s;
                    long now = DriftTime.steps(shown, finish - s);
                    assertTrue(shown < 0 || now <= shown, map + ", " + beside + " beside the middle, " + s + " along: " + shown + " -> " + now);
                    shown = now;
                }
                if (beside != 0) assertTrue(back > 0, "the place jumps back here, or this test says nothing");
            }
        }
    }

    @Test
    void whoDrivesBackSeesTheWayLeftGrow() {
        assertEquals(110, DriftTime.steps(-1, 100.1));
        assertEquals(100, DriftTime.steps(110, 100));
        assertEquals(100, DriftTime.steps(100, 101.9), "a step on paper");
        assertEquals(110, DriftTime.steps(100, 102.1), "really back");
        assertEquals(720, DriftTime.steps(100, 713), "put back to the start");
        assertEquals(0, DriftTime.steps(10, -3));
    }

    @Test
    void whoIsNotAtTheFinishInTimeIsOut() {
        DriftTime d = new DriftTime(30, FINISH);
        assertEquals(DriftTime.Now.RUNNING, go(d, 0, 8, 10, 29.8));
        assertEquals(DriftTime.Now.OUT, d.pose(30.3, 0, 311, 311));
        assertEquals(0, d.left());
        assertEquals(DriftTime.Now.OUT, d.pose(31, 0, 600, 600), "out stays out");
    }

    @Test
    void standingStillOrGoingBackDoesNotStopIt() {
        DriftTime d = new DriftTime(30, FINISH);
        go(d, 0, 8, 10, 10);
        go(d, 10.05, 108, 0, 10);
        assertEquals(DriftTime.Now.OUT, go(d, 20.1, 108, -5, 11));
    }

    @Test
    void theLineCountsAtTheMomentItIsCrossed() {
        // the pose after the line comes when the time is already up, but the car crossed it before
        DriftTime d = new DriftTime(30, FINISH);
        d.pose(0, 0, 8, 8);
        d.pose(0.05, 0, 9, 9);
        d.pose(29.95, 0, 499, 499);
        assertEquals(DriftTime.Now.IN, d.pose(30.05, 0, 502, 502), "crossed at 29.98");
        assertEquals(29.98, d.taken(), 0.01);
        assertEquals(DriftTime.Now.IN, d.pose(40, 0, 520, 520), "in stays in");
        DriftTime late = new DriftTime(30, FINISH);
        late.pose(0, 0, 8, 8);
        late.pose(0.05, 0, 9, 9);
        late.pose(29.95, 0, 498, 498);
        assertEquals(DriftTime.Now.OUT, late.pose(30.05, 0, 500.5, 500.5), "crossed at 30.03");
    }

    @Test
    void withoutALimitNothingRunsOut() {
        DriftTime d = new DriftTime(Double.NaN, FINISH);
        assertEquals(DriftTime.Now.RUNNING, go(d, 0, 8, 1, 400));
        assertTrue(Double.isNaN(d.left()));
        assertEquals(DriftTime.Now.IN, go(d, 401, 499, 2, 1));
        assertEquals(401.05, d.taken(), 0.01, "from the last pose at rest to the line");
    }

    @Test
    void theLimitGoesWithTheRoadAndTheCar() {
        assertEquals(90, DriftTime.limit(800, 16, 1.5, 12), "in steps of five seconds, up");
        assertEquals(DriftTime.limit(800, 16.5, 1.5, 12), DriftTime.limit(800, 20, 1.5, 12), "a fast car isn't asked for more than the others");
        assertTrue(DriftTime.limit(800, 14, 1.5, 12) > 90, "a slower car has longer");
        assertTrue(Double.isNaN(DriftTime.limit(800, 20, 0, 12)), "0: no limit");
    }

    /**
     * Somebody with late thumbs, one choice in five wrong, who hits a wall for certain and stands there for five seconds, still gets there with
     * time to spare; crawling at the slowest speed that pays doesn't. The crawl: every car on every map with a finish.
     * The slow run: the slowest car and the fastest one, one try (a minute each); -Ddrift.all: every car, -Ddrift.seeds: tries.
     */
    @Test
    void aSlowHonestRunGetsThereAndACrawlDoesNot() throws Exception {
        List<String> bad = new ArrayList<>();
        for (var p : TrackLapTest.tracks()) {
            BuiltTrack t = TrackLapTest.load(p);
            if (!t.spec.drift || t.spec.id.equals("the_lot") || !t.spec.id.matches(System.getProperty("drift.map", ".*"))) continue;
            for (String car : RaceRig.carsFor(t.spec)) {
                CarSpec spec = DriftSpec.of(RaceRig.model(car));
                double way = DriftTime.way(t), limit = DriftTime.limit(way, spec.drift.pace, DriftTime.FACTOR, DriftTime.EXTRA);
                if (way / limit < DriftScore.SLOW) bad.add(t.spec.id + ", " + car + ": crawling at " + DriftScore.SLOW + " gets there within " + limit + " s");
                if (!List.of("hippo", "thunderclap").contains(car) && !Boolean.getBoolean("drift.all")) continue;
                for (int seed = 0; seed < Integer.getInteger("drift.seeds", 1); seed++) {
                    DriftMapDriver.Run r = DriftMapDriver.drive(t, spec, DriftMapDriver.LATE, seed, DriftMapDriver.Aim.NEAT, null, null,
                            new DriftMapDriver.Trip(17, 5, way * (0.3 + 0.2 * (seed % 3))));
                    String line = String.format(Locale.ROOT, "%s, %s, try %d: %.0f s of %.0f", t.spec.id, car, seed, r.seconds(), limit);
                    System.out.println(line);
                    if (!r.finished() || r.seconds() > limit - 5) bad.add(line);
                }
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }
}
