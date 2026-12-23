package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ResetPosesTest {
    /** Every reset of the test loop: moved to the edge, on the inside of what comes next, still on the road, same yaw. */
    @Test void everyResetGoesToTheInsideEdgeAndStaysOnTheRoad() {
        BuiltTrack t = TrackBuildTest.loop;
        assertFalse(t.resets.isEmpty());
        int moved = 0;
        for (BuiltTrack.Pose r : t.resets) {
            BuiltTrack.Pose e = ResetPoses.edge(t, r, 1.0);
            assertTrue(t.onTrack(e.x(), e.z()), "on the road: " + e);
            assertEquals(r.yaw(), e.yaw(), 0, "facing the same way");
            assertTrue(!Double.isNaN(e.y()), "on the surface");
            BuiltTrack.Sample s = t.nearestSample(r.x(), r.z());
            double off = (e.x() - r.x()) * s.hz() - (e.z() - r.z()) * s.hx();   // + = to the left
            if (Math.abs(off) > 1e-9) {
                moved++;
                assertTrue(Math.abs(off) <= s.width() / 2 - 1.0 - ResetPoses.MARGIN + 1e-9, "inside the road's edge: " + off);
                double turn = 0;
                int i0 = t.samples.indexOf(s);
                for (int k = 0; k < 200; k++) {
                    BuiltTrack.Sample q = t.samples.get((i0 + k) % t.samples.size());
                    if (((q.s() - s.s()) % t.length + t.length) % t.length >= ResetPoses.LOOK) break;
                    turn += q.curvature();
                }
                assertEquals(turn >= 0, off > 0, "the inside of what comes next");
            }
        }
        assertTrue(moved > 0, "some were moved");
    }

    @Test void aCarTooWideForTheRoadStaysWhereTheTrackPutIt() {
        BuiltTrack t = TrackBuildTest.loop;
        BuiltTrack.Pose r = t.resets.get(0);
        BuiltTrack.Pose e = ResetPoses.edge(t, r, 100);
        assertEquals(r, e);
    }
}
