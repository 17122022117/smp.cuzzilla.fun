package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The proving ground's measurements on the shipped proving.yml, with poses whose answers are known. */
class ProvingTest {
    static BuiltTrack t;
    static final double DT = 1.0 / 120;

    @BeforeAll static void load() throws Exception {
        var p = TrackLapTest.DIR.resolve("proving.yml");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isRegularFile(p));
        t = TrackLapTest.load(p);
    }

    @Test void aStandingStartDragRunGivesTheLineTimesAndTheTrap() {
        Proving pr = new Proving(t);
        BuiltTrack.Pose pole = t.grid.get(0);
        double y = pole.y() + 0.6, z = pole.z();
        List<Proving.Result> got = new ArrayList<>();
        double time = 0;
        for (int i = 0; i < 60; i++, time += DT) got.addAll(pr.pose(time, pole.x(), y, z, 0));   // standing half a second
        assertTrue(pr.dragArmed());
        double go = time - DT, a = 5;                        // the last standing pose; then 5 b/s² flat out
        for (; got.isEmpty() && time < 60; time += DT) {
            double u = time - go;
            got.addAll(pr.pose(time, pole.x() + 0.5 * a * u * u, y, z, a * u));
        }
        assertEquals(1, got.size(), got.toString());
        Proving.Result r = got.get(0);
        assertEquals(Proving.Kind.DRAG, r.kind());
        // the strip runs along +x: each line's distance from the pole is its x minus the pole's
        java.util.function.ToDoubleFunction<BuiltTrack.Gate> from = g -> (g.x0() + g.x1()) / 2 - pole.x();
        double l100 = from.applyAsDouble(ProvingChecks.line(t, "100")), l201 = from.applyAsDouble(ProvingChecks.line(t, "201"));
        double fin = from.applyAsDouble(t.gates(BuiltTrack.GateKind.FINISH).get(0)), trap = from.applyAsDouble(ProvingChecks.line(t, "trap"));
        assertEquals(Math.sqrt(2 * l100 / a), r.values()[0], 0.002);
        assertEquals(Math.sqrt(2 * l201 / a), r.values()[1], 0.002);
        assertEquals(Math.sqrt(2 * fin / a), r.values()[2], 0.002);
        double tTrap = Math.sqrt(2 * trap / a), tFin = Math.sqrt(2 * fin / a);
        assertEquals((fin - trap) / (tFin - tTrap), r.values()[3], 0.05);
    }

    @Test void aFlyingRunIsNoDragRun() {
        Proving pr = new Proving(t);
        BuiltTrack.Pose pole = t.grid.get(0);
        List<Proving.Result> got = new ArrayList<>();
        for (double time = 0; time < 30; time += DT) got.addAll(pr.pose(time, pole.x() - 40 + 20 * time, pole.y(), pole.z(), 20));
        assertTrue(got.stream().noneMatch(r -> r.kind() == Proving.Kind.DRAG), got.toString());
    }

    @Test void theBrakingBoxMeasuresFromTheLineToTheStop() {
        Proving pr = new Proving(t);
        List<Proving.Result> got = new ArrayList<>();
        double x = 300, v = 20, time = 0;
        while (v > 0.05) {
            got.addAll(pr.pose(time, x, 1, 170.5, v));
            time += DT;
            if (x >= 350.5) v = Math.max(0, v - 10 * DT);      // the braking line's middle is x = 350.5
            x += v * DT;
        }
        got.addAll(pr.pose(time, x, 1, 170.5, 0));
        assertEquals(1, got.size(), got.toString());
        assertEquals(Proving.Kind.BRAKING, got.get(0).kind());
        assertEquals(20, got.get(0).values()[0], 0.01);
        assertEquals(20, got.get(0).values()[1], 0.3, "v² / 2a");
    }

    @Test void theSlalomIsTimedFromItsFirstToItsLastMarker() {
        Proving pr = new Proving(t);
        List<Proving.Result> got = new ArrayList<>();
        BuiltTrack.Gate start = t.gates(BuiltTrack.GateKind.START).get(0);
        double sx = (start.x0() + start.x1()) / 2;
        for (double time = 0; time < 20; time += DT) got.addAll(pr.pose(time, sx + 470 + 10 * time, 1, 0, 10));
        var sl = got.stream().filter(r -> r.kind() == Proving.Kind.SLALOM).toList();
        assertEquals(1, sl.size(), got.toString());
        assertEquals((616 - 520 + 16) / 10.0, sl.get(0).values()[0], 0.01);
    }
}
