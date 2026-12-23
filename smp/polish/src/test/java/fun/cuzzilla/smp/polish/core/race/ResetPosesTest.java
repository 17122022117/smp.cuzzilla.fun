package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ResetPosesTest {
    private static double offset(BuiltTrack.Sample s, BuiltTrack.Pose p) {
        return (p.x() - s.x()) * s.hz() - (p.z() - s.z()) * s.hx();        // + = left of the centreline
    }

    /** Every reset of the test loop: on the edge farthest from the line, on the road, the same yaw. */
    @Test void everyResetGoesToTheEdgeFarthestFromTheLine() {
        BuiltTrack t = TrackBuildTest.loop;
        assertFalse(t.resets.isEmpty());
        int n = (int) Math.ceil(t.length / 2);
        double[] lat = new double[n];
        for (int i = 0; i < n; i++) lat[i] = 2.5 * Math.sin(i / 3.0);        // weaving left and right of the centre
        ResetPoses.Line line = ResetPoses.sampled(2, lat, true);
        int left = 0, right = 0;
        for (BuiltTrack.Pose r : t.resets) {
            BuiltTrack.Pose e = ResetPoses.edge(t, r, 1.0, line);
            BuiltTrack.Sample s = t.nearestSample(r.x(), r.z());
            assertTrue(t.onTrack(e.x(), e.z()), "on the road: " + e);
            assertEquals(r.yaw(), e.yaw(), 0);
            assertFalse(Double.isNaN(e.y()));
            double off = offset(s, e), room = s.width() / 2 - 1.0 - ResetPoses.MARGIN;
            assertEquals(room, Math.abs(off), 1e-6, "at the edge, half width + 0.5 inside");
            assertTrue(line.lateral(s.s()) >= 0 ? off < 0 : off > 0, "on the far side from the line");
            if (off > 0) left++;
            else right++;
        }
        assertTrue(left > 0 && right > 0, "both sides used as the line weaves: " + left + " / " + right);
    }

    @Test void noLineOrNoRoomKeepsTheTracksPose() {
        BuiltTrack t = TrackBuildTest.loop;
        BuiltTrack.Pose r = t.resets.get(0);
        assertEquals(r, ResetPoses.edge(t, r, 1.0, null));
        assertEquals(r, ResetPoses.edge(t, r, 100, s -> 0));
    }

    @Test void theSampledLineInterpolatesWrapsAndClamps() {
        ResetPoses.Line c = ResetPoses.sampled(2, new double[] {0, 1, 2, 3}, true);
        assertEquals(0.5, c.lateral(1), 1e-9);
        assertEquals(1.5, c.lateral(7), 1e-9, "between the last and the first: wraps");
        assertEquals(0.5, c.lateral(9), 1e-9, "a lap on");
        ResetPoses.Line p = ResetPoses.sampled(2, new double[] {0, 1, 2, 3}, false);
        assertEquals(3, p.lateral(50), 1e-9);
        assertEquals(0, p.lateral(-5), 1e-9);
    }

    @Test void theResetAfterTheLastGatePassed() {
        BuiltTrack t = TrackBuildTest.loop;
        assertEquals(t.resets.get(0), ResetPoses.after(t, 0), "past the line: the reset after the line");
        int last = t.gates.stream().filter(g -> g.order() >= 0).mapToInt(BuiltTrack.Gate::order).max().orElseThrow();
        assertEquals(t.resets.get(t.resets.size() - 1), ResetPoses.after(t, last));
        for (int o = 0; o <= last; o++) {
            BuiltTrack.Pose p = ResetPoses.after(t, o);
            BuiltTrack.Gate g = t.gates.get(o);
            double back = t.distanceAlong(p.x(), p.z()) - g.s();
            if (back < -t.length / 2) back += t.length;
            assertTrue(back > 0 && back < 80, "gate " + o + ": the reset is just past it (" + back + ")");
        }
        assertNull(ResetPoses.after(t, -1));
    }

    @Test void backStepsAlongTheResetPosesNeverOverTheLine() {
        BuiltTrack t = TrackBuildTest.loop;
        int n = t.resets.size(), last = t.gates.stream().mapToInt(BuiltTrack.Gate::order).max().getAsInt();
        assertTrue(n >= 3, "the loop has resets to step back over");
        assertEquals(ResetPoses.after(t, last), ResetPoses.back(t, last, 0));
        assertEquals(t.resets.get(n - 2), ResetPoses.back(t, last, 1));
        assertEquals(t.resets.get(0), ResetPoses.back(t, last, n - 1));
        assertNull(ResetPoses.back(t, last, n), "none before the first reset pose");
        assertNull(ResetPoses.back(t, 0, 1), "never back over the line into the previous lap");
    }

        @Test void aFlyingLapStartsFarEnoughBeforeTheLine() {
        BuiltTrack t = TrackBuildTest.loop;
        BuiltTrack.Pose p = ResetPoses.flying(t, 40);
        double back = t.length - t.distanceAlong(p.x(), p.z());
        assertTrue(back >= 40, "at least 40 blocks: " + back);
        for (BuiltTrack.Pose r : t.resets) {
            double b = t.length - t.distanceAlong(r.x(), r.z());
            assertTrue(b < 40 || b >= back, "the nearest one that far");
        }
        assertNotNull(ResetPoses.flying(t, 1e9), "none that far: the farthest");
    }
}
