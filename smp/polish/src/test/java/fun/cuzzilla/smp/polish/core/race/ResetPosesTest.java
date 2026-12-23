package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
