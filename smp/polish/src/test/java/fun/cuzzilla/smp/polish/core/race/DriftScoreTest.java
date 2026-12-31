package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The points' rules on a straight road of 400 blocks, driven by hand-made poses (docs/DRIFT-PLAN.md § Points). */
class DriftScoreTest {
    private static final double OWN = 16;
    private final BuiltTrack t = TrackBuild.build(TrackSpec.parse("""
            id: straight
            name: Straight
            kind: proving
            mode: drift
            classes: [road]
            surface: gray_concrete
            runoff: {width: 12}
            kerbs: 0
            start: {at: 10}
            finish: {at: 380}
            grid: {slots: 1, spacing: 8, stagger: 0, pole: left}
            zones:
              - {from: 200, to: 220, side: left, depth: 4}
            centerline:
              - {x: 0, z: 0, w: 16}
              - {x: 200, z: 0}
              - {x: 400, z: 0}
            """, "straight.yml"));
    private DriftScore s = new DriftScore(t, OWN);
    private double time, x = 12, z;
    private final List<DriftScore.Event> all = new ArrayList<>();

    /** Drives along +x for so many blocks with the nose so many degrees to the right of the way. */
    private void go(double blocks, double angle, double speed) {
        double end = x + blocks;
        while (x < end) {
            x += speed * 0.05;
            pose(angle, speed, 0);
        }
    }

    private List<DriftScore.Event> pose(double angle, double speed, double hit) {
        time += 0.05;
        double yaw = -90 + angle;                                // -90 faces +x
        double[][] wheels = {{x, z}, {x, z}, {x, z}, {x, z}}, tail = {{x - 2, z - 1}, {x - 2, z + 1}};
        List<DriftScore.Event> e = s.pose(time, x, z, speed, 0, yaw, wheels, tail, hit);
        all.addAll(e);
        return e;
    }

    private double sum(DriftScore.Kind k) { return all.stream().filter(e -> e.kind() == k).mapToDouble(DriftScore.Event::value).sum(); }

    private long count(DriftScore.Kind k) { return all.stream().filter(e -> e.kind() == k).count(); }

    @Test
    void deepAndCommittedPaysCrawlingDoesNot() {
        double[] got = new double[4];
        double[][] runs = {{27, 1}, {43, 0.75}, {43, 0.5}, {43, 0.45}};
        for (int i = 0; i < runs.length; i++) {
            s = new DriftScore(t, OWN);
            x = 12;
            time = 0;
            go(20, 0, 16);
            go(100, runs[i][0], runs[i][1] * OWN);
            got[i] = s.running();
            if (got[i] > 0) got[i] -= DriftScore.SCALE * DriftScore.entryPay(runs[i][1] * OWN, runs[i][0]);             // (the way in)
        }
        assertEquals(204 * DriftScore.SCALE, got[0], 5 * DriftScore.SCALE);
        assertEquals(375 * DriftScore.SCALE, got[1], 15 * DriftScore.SCALE);
        assertEquals(250 * DriftScore.SCALE, got[2], 10 * DriftScore.SCALE);
        assertEquals(0, got[3], "under 8 blocks a second");
    }

    /** Gas and a key alone slip out this far without anybody meaning to drift. */
    @Test
    void aSlipUnderTwentyDegreesPaysNothing() {
        go(100, 19.5, 16);
        assertTrue(s.sliding());
        assertEquals(0, s.running());
        go(5, 30, 16);
        assertTrue(s.running() > 0);
    }

    /** A map's own factor (race.drift-points.maps.<id>.pay) goes in with the scale: the number on the screen has it at every moment, not only the sum; 1 is exactly as without one. */
    @Test
    void aMapsFactorIsInTheLiveNumberAndOneChangesNothing() {
        List<List<Double>> live = new ArrayList<>();
        for (double scale : new double[] {DriftScore.SCALE, DriftScore.SCALE * 1.0, DriftScore.SCALE * 0.35}) {
            s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, new DriftScore.Rules(8, 0.25, 25, new DriftScore.Grass(0.1, 0.1, 2)), scale);
            x = 12;
            time = 0;
            z = 0;
            List<Double> l = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                go(5, i == 39 ? 0 : i / 8 % 2 == 0 ? 35 : -35, 16);
                z = i > 25 && i < 29 ? 10 : 0;                       // off the road for a moment, too
                l.add(s.stake());
                l.add(s.total());
            }
            go(20, 0, 16);
            l.add(s.total());
            live.add(l);
        }
        assertEquals(live.get(0), live.get(1), "a factor of 1: to the point");
        assertTrue(live.get(0).get(20) > 1000, "a slide is running: " + live.get(0));
        for (int i = 0; i < live.get(0).size(); i++) assertEquals(0.35 * live.get(0).get(i), live.get(2).get(i), 2, "number " + i);
    }

    /** The scale moves every number alike and nothing else. */
    @Test
    void theScaleIsOnlyAFactor() {
        double[] got = new double[2], tip = new double[2];
        for (int i = 0; i < 2; i++) {
            s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, 8, i == 0 ? 40 : 60);
            x = 12;
            time = 0;
            go(60, 35, 16);
            go(40, -35, 16);
            go(20, 0, 16);
            got[i] = s.total();
            tip[i] = DriftTip.of(s.sum(), null).ordinal();
        }
        assertEquals(1.5 * got[0], got[1], 1);
        assertEquals(tip[0], tip[1]);
    }

    @Test
    void straighteningUpBanksAndADipDoesNot() {
        go(60, 35, 16);
        go(8, 2, 16);                                            // half a second
        go(30, 35, 16);
        assertEquals(0, count(DriftScore.Kind.BANKED));
        go(20, 0, 16);
        assertEquals(1, count(DriftScore.Kind.BANKED));
        assertTrue(s.total() > 300 * DriftScore.SCALE, "" + s.total());
        assertEquals(0, s.running());
    }

    @Test
    void aSwingAddsHalfAndWeavingDoesNot() {
        go(30, 30, 16);
        go(30, -30, 16);
        assertEquals(1.5, s.combo());
        for (int i = 0; i < 6; i++) go(6, i % 2 == 0 ? 30 : -30, 16);          // 0.4 s a side
        assertEquals(1.5, s.combo());
        go(30, 30, 16);
        assertEquals(2, s.combo());
        double base = s.running();
        assertEquals(Math.rint(2 * base), s.stake());
        go(20, 0, 16);
        assertEquals(Math.rint(2 * base), s.total(), 1);
    }

    @Test
    void aSpinAHitAndTheGrassLoseWhatIsNotBanked() {
        go(40, 35, 16);
        go(20, 0, 16);
        double banked = s.total();
        go(30, 35, 16);
        go(1, 120, 16);
        assertEquals(1, count(DriftScore.Kind.LOST_SPIN));
        go(10, 0, 16);
        go(20, 35, 16);
        pose(35, 16, 2);                                         // a brush
        assertEquals(0, count(DriftScore.Kind.LOST_HIT));
        pose(35, 10, 6);
        assertEquals(1, count(DriftScore.Kind.LOST_HIT));
        go(10, 0, 16);
        go(20, 35, 16);
        z = 12;
        go(1, 35, 16);
        assertEquals(1, count(DriftScore.Kind.LOST_OFF));
        assertEquals(banked, s.total(), "the banked points stay");
        DriftScore.Sum sum = s.sum();
        assertTrue(sum.lostHit() > 0 && sum.lostSpin() > 0 && sum.lostOff() > 0);
    }

    @Test
    void everyStretchPaysOnceAndOnlyForwards() {
        go(60, 35, 16);
        double got = s.running();
        x -= 40;
        s.reset();
        assertEquals(1, s.sum().lostOff() > 0 ? 1 : 0);
        go(36, 35, 16);
        assertTrue(s.running() < 0.15 * got, s.running() + " again for the same road, first " + got);   // (the way in, no more)
    }

    @Test
    void aZonePaysByHowDeepTheSlideIsInIt() {
        go(170, 0, 16);
        z = -2;                                                  // left of +x is -z; the strip begins 4 from the middle
        go(20, 35, 16);
        go(5, 35, 16);
        assertEquals(1, s.combo());
        z = -5.5;
        go(3, 35, 16);
        assertEquals(1.25, s.combo(), 0.01);
        z = -7;
        go(3, 35, 16);
        assertEquals(1.5, s.combo(), 0.01);
        go(3, 35, 16);
        assertEquals(1.5, s.combo(), 0.01);
        assertEquals(1, s.sum().zones());
    }

    @Test
    void theFinishBanksAndEndsTheRun() {
        go(340, 0, 16);
        assertFalse(s.done());
        go(40, 35, 16);
        assertTrue(s.done());
        assertEquals(1, count(DriftScore.Kind.BANKED));
        assertEquals(s.total(), sum(DriftScore.Kind.DONE));
        double was = s.total();
        go(10, 35, 16);
        assertEquals(was, s.total());
    }

    @Test
    void itSaysWhyTheNumberMovesOrDoesNot() {
        go(30, 27, 16);
        assertEquals(DriftScore.State.NONE, s.state());
        go(5, 40, 16);
        assertEquals(DriftScore.State.DEEP, s.state());
        go(3, 40, 6);
        assertEquals(DriftScore.State.SLOW, s.state());
        x -= 35;
        go(20, 30, 16);
        assertEquals(DriftScore.State.OLD_ROAD, s.state());
    }

    @Test
    void practicePaysAnywhereAndNeverEnds() {
        s = new DriftScore(t, OWN, true, DriftScore.OneSide.NEVER, 5, DriftScore.SCALE);
        z = 12;                                                  // beside the road
        go(100, 35, 16);
        double once = s.running();
        assertTrue(once > 380 * DriftScore.SCALE, "" + once);
        x = 12;
        pose(35, 16, 0);
        go(100, 35, 16);
        assertEquals(2 * once, s.running(), 0.35 * once, "the same ground again");
        x = 12;
        go(300, 0, 16);
        assertFalse(s.done());
        assertTrue(s.total() > 0);
    }

    @Test
    void theComboHasACeilingAndSaysSo() {
        s = new DriftScore(t, OWN, true, DriftScore.OneSide.NEVER, 2, DriftScore.SCALE);
        for (int i = 0; i < 2; i++) {
            go(32, i % 2 == 0 ? 40 : -40, 16);
            assertEquals(DriftScore.State.DEEP, s.state());
        }
        assertEquals(1.5, s.combo());
        go(32, 40, 16);
        assertEquals(2, s.combo());
        assertEquals(DriftScore.State.FULL, s.state());
        assertTrue(s.deep());
        go(32, -40, 16);
        assertEquals(2, s.combo());
        assertEquals(2, count(DriftScore.Kind.LINK));
    }

    /** Practice, one side held: the pay fades, the number never falls, a real swing brings it all back, wiggling doesn't. */
    @Test
    void oneSideHeldPaysLessUntilItIsSwungOver() {
        s = new DriftScore(t, OWN, true, new DriftScore.OneSide(4, 15), 5, DriftScore.SCALE);
        z = 12;
        gained(0.8, 40);                                         // (the way in pays once)
        double first = gained(3, 40), was = s.stake();
        gained(3, 40);
        assertEquals(DriftScore.State.DEEP, s.state());
        for (int i = 0; i < 8; i++) {
            double more = gained(3, i % 2 == 0 ? 40 : 24);        // (to and fro on the same side)
            assertTrue(more > 0 && s.stake() >= was, "never down");
            was = s.stake();
        }
        assertEquals(DriftScore.State.ONE_SIDE, s.state());
        assertTrue(gained(3, 40) < 0.3 * first, "after half a minute");
        for (int i = 0; i < 12; i++) gained(0.4, i % 2 == 0 ? -12 : 40);
        assertEquals(0, s.sum().links());
        assertEquals(DriftScore.State.ONE_SIDE, s.state(), "a few degrees across are no swing");
        gained(0.6, -30);
        assertEquals(1, s.sum().links());
        assertEquals(DriftScore.State.NONE, s.state());
        assertEquals(first, gained(3, -40), 0.02 * first, "full pay again");
    }

    private double gained(double seconds, double angle) {
        if (x > 340) x = 12;                                     // (the straight is only so long; one pose's step, no more)
        double was = s.running();
        go(seconds * 16, angle, 16);
        return s.running() - was;
    }

    @Test
    void theZoneIsPaintedOnTheRoad() {
        java.util.Set<Integer> rows = new java.util.TreeSet<>();
        t.forEachBlock((bx, by, bz, id) -> { if (id.equals("yellow_concrete")) rows.add(bz); });
        assertEquals(new java.util.TreeSet<>(List.of(-8, -7, -6, -5)), rows);
    }

    // ------------------------------------------------------------------ a map with rules of its own (the highways)

    private static final DriftScore.Rules HIGHWAY = new DriftScore.Rules(3, 0.25, 20, new DriftScore.Grass(0.1, 0.1, 0.5));

    @Test
    void aSwingAddsTheMapsOwnStep() {
        s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, HIGHWAY, 1);
        go(40, 35, 18);
        go(40, -35, 18);
        assertEquals(1.25, s.combo(), 1e-9);
        go(40, 35, 18);
        assertEquals(1.5, s.combo(), 1e-9);
    }

    @Test
    void aMapCanAskForDeeperSwings() {
        s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, new DriftScore.Rules(3, 0.25, 28, null), 1);
        go(5, 26, 18);
        assertEquals(DriftScore.State.NONE, s.state(), "a moment ago it began: nothing to say yet");
        for (int i = 0; i < 4; i++) go(35, i % 2 == 0 ? 26 : -26, 18);
        assertEquals(DriftScore.State.SHALLOW, s.state(), "and the screen says why");
        assertEquals(1, s.combo(), 1e-9, "26 degrees each way are no swing here");
        go(35, 30, 18);
        go(35, -30, 18);
        assertEquals(1.25, s.combo(), 1e-9);
        go(35, -26, 18);
        assertNotEquals(DriftScore.State.SHALLOW, s.state(), "this side has been held already");
        assertEquals(":x3.0:s0.25:a28.0", new DriftScore.Rules(3, 0.25, 28, null).key());
    }

    @Test
    void aSlipOntoTheGrassCostsAShareAndTheSlideGoesOn() {
        s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, HIGHWAY, 1);
        go(40, 35, 18);
        go(40, -35, 18);
        go(40, 35, 18);
        double running = s.running(), stake = s.stake();
        z = 10;                                                  // two blocks past the edge, all wheels
        pose(35, 18, 0);
        assertTrue(s.sliding());
        assertEquals(DriftScore.State.GRASS, s.state());
        assertFalse(s.deep(), "nothing is well paid out there");
        assertEquals(running * 0.9 * 0.995, s.running(), 1e-6, "a tenth at once, a tenth a second");
        assertEquals(1, s.combo(), 1e-9, "1.5 - 0.5 and no lower than 1");
        assertEquals(1, count(DriftScore.Kind.GRASS));
        assertEquals(stake - s.stake(), sum(DriftScore.Kind.GRASS), 1e-9, "the event says what the number lost");
        go(18, 35, 18);                                          // a second out there: nothing comes in
        assertEquals(running * 0.9 * Math.pow(0.995, 21), s.running(), running * 0.01);
        z = 0;
        double back = s.running();
        go(20, 35, 18);
        assertTrue(s.running() > back, "on the road again it pays again");
        assertEquals(0, sum(DriftScore.Kind.LOST_OFF));
        z = 10;
        pose(35, 18, 0);
        assertEquals(2, count(DriftScore.Kind.GRASS), "after a while on the road it is a new trip");
    }

    @Test
    void flickeringOverTheEdgeIsPaidForOnce() {
        s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, HIGHWAY, 1);
        go(40, 35, 18);
        for (int i = 0; i < 8; i++) {
            z = i % 2 == 0 ? 10 : 0;
            pose(35, 18, 0);
        }
        assertEquals(1, count(DriftScore.Kind.GRASS));
    }

    @Test
    void noSwingIsEarnedBesideTheRoad() {
        s = new DriftScore(t, OWN, false, DriftScore.OneSide.NEVER, HIGHWAY, 1);
        go(40, 35, 18);
        z = 10;
        go(40, -35, 18);
        assertEquals(1, s.combo(), 1e-9);
        assertEquals(0, count(DriftScore.Kind.LINK));
    }

    @Test
    void elsewhereTheGrassStillLosesTheSlide() {
        go(40, 35, 18);
        z = 10;
        pose(35, 18, 0);
        assertFalse(s.sliding());
        assertEquals(1, count(DriftScore.Kind.LOST_OFF));
        assertEquals(0, count(DriftScore.Kind.GRASS));
    }

    @Test
    void aMapWithoutRulesOfItsOwnKeepsItsBoardsKey() {
        assertEquals(":x8.0", new DriftScore.Rules(8).key(), "the live boards' key: another text would set every board aside");
        assertEquals(":x5.0", new DriftScore.Rules(5, 0.5, 20, null).key());
        assertEquals(":x3.0:s0.25:g0.1/0.1/0.5", HIGHWAY.key());
    }
}
