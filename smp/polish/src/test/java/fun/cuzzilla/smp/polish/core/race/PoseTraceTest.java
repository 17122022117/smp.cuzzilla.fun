package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class PoseTraceTest {
    @Test void samplesLandOnTheTenthsInterpolatedAndRoundTrip() {
        PoseTrace.Recorder r = new PoseTrace.Recorder();
        double step = 1.0 / 120 * 3;                       // reports every 3 car steps
        // driving +x at 20 b/s; the line is crossed at t = 0.51
        for (double t = 0; t < 0.52; t += step) r.pose(t, 20 * t, 64, 5, -90);
        r.start(0.51);
        for (double t = 0.52 + step; t < 3.0; t += step) r.pose(t, 20 * t, 64, 5, -90);
        List<PoseTrace.Pose> s = r.samples();
        assertTrue(s.size() >= 24 && s.size() <= 25, "about 10 a second: " + s.size());
        for (int i = 0; i < s.size(); i++) assertEquals(20 * (0.51 + i / 10.0), s.get(i).x(), 1e-6, "sample " + i);
        String enc = r.lap(2.0);
        List<PoseTrace.Pose> back = PoseTrace.decode(enc);
        assertEquals(21, back.size(), "0 .. 2.0 s");
        for (int i = 0; i < back.size(); i++) {
            assertEquals(s.get(i).x(), back.get(i).x(), 1.0 / 64 + 1e-9);
            assertEquals(64, back.get(i).y(), 1e-9);
            assertEquals(-90, back.get(i).yaw(), 0.01);
        }
        assertEquals(8 * 21, java.util.Base64.getDecoder().decode(enc).length, "8 bytes a sample");
    }

    @Test void yawTakesTheShortWayAndATeleportStopsTheTrace() {
        PoseTrace.Recorder r = new PoseTrace.Recorder();
        r.pose(0, 0, 0, 0, 170);
        r.start(0);
        r.pose(0.2, 0, 0, 0, -170);
        assertEquals(180, Math.abs(r.samples().get(1).yaw()), 1e-6, "170 → -170 goes through 180, not 0");
        r.teleported();
        assertNull(r.lap(1), "no trace after a reset");
        r.pose(1, 5, 0, 5, 0);
        assertTrue(r.samples().isEmpty());
    }
}
