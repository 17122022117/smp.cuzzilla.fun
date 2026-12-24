package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.Gson;
import fun.cuzzilla.smp.cars.net.CarSpec;
import fun.cuzzilla.smp.cars.net.M;
import fun.cuzzilla.smp.cars.net.PhysCar;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The click boxes sit on the car however it lies: on its wheels, its roof, either side (every car of the test geometry). */
class CarClickBoxesTest {
    @SuppressWarnings("unchecked")
    private static Map<String, CarFit.Fitted> cars() {
        Map<String, String> errors = new java.util.TreeMap<>();
        var r = new InputStreamReader(CarClickBoxesTest.class.getResourceAsStream("/cars-geometry-test.json"), StandardCharsets.UTF_8);
        var m = CarFit.all(new Gson().fromJson(r, Map.class), (id, g) -> fun.cuzzilla.smp.cars.physics.CarGeometry.forCar(id, g), errors);
        assertEquals(Map.of(), errors);
        assertFalse(m.isEmpty());
        return m;
    }

    /** A turn: roll about the car's long axis first, then the heading about the world's up. */
    private static double[] turn(double yawDeg, double rollDeg) {
        return turn(yawDeg, 0, rollDeg);
    }

    /** Roll about the long axis, then pitch about the car's left axis (+ tips the nose down), then the heading. */
    private static double[] turn(double yawDeg, double pitchDeg, double rollDeg) {
        double[] yaw = new double[4], pitch = new double[4], roll = new double[4], yp = new double[4], q = new double[4];
        M.fromRotVec(0, Math.toRadians(yawDeg), 0, yaw);
        M.fromRotVec(Math.toRadians(pitchDeg), 0, 0, pitch);
        M.fromRotVec(0, 0, Math.toRadians(rollDeg), roll);
        M.mul(yaw[0], yaw[1], yaw[2], yaw[3], pitch[0], pitch[1], pitch[2], pitch[3], yp);
        M.mul(yp[0], yp[1], yp[2], yp[3], roll[0], roll[1], roll[2], roll[3], q);
        return q;
    }

    private static final double[] P = {100.5, 70.25, -40.5};

    /** The turned body's lowest and highest point in the world, and its middle. */
    private static double[] span(CarSpec n, double[] q) {
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        double[] t = new double[3];
        for (int i = 0; i < 8; i++) {
            M.rotate(q[0], q[1], q[2], q[3], n.cx + ((i & 1) == 0 ? -n.hx : n.hx), n.cy + ((i & 2) == 0 ? -n.hy : n.hy), n.cz + ((i & 4) == 0 ? -n.hz : n.hz), t);
            lo = Math.min(lo, P[1] + t[1]);
            hi = Math.max(hi, P[1] + t[1]);
        }
        M.rotate(q[0], q[1], q[2], q[3], n.cx, n.cy, n.cz, t);
        return new double[] {lo, hi, P[0] + t[0], P[1] + t[1], P[2] + t[2]};
    }

    private static double[] half(CarSpec n) {
        return new double[] {n.hx, n.hy, n.hz};
    }

    private static CarClickBoxes.Placed place(CarSpec n, double[] q) {
        var out = new CarClickBoxes.Placed(CarClickBoxes.count(half(n)));
        CarClickBoxes.place(q, P, new double[] {n.cx, n.cy, n.cz}, half(n), out);
        return out;
    }

    /** The private pack's cars, where its geometry is here (never in CI). */
    @SuppressWarnings("unchecked")
    private static Map<String, CarFit.Fitted> pack() throws Exception {
        java.io.File f = new java.io.File("../private/cars-geometry.json");
        org.junit.jupiter.api.Assumptions.assumeTrue(f.isFile(), "no private geometry here: the pack's cars skipped");
        Map<String, String> errors = new java.util.TreeMap<>();
        try (var r = java.nio.file.Files.newBufferedReader(f.toPath())) {
            var m = CarFit.all(new Gson().fromJson(r, Map.class), (id, g) -> fun.cuzzilla.smp.cars.physics.CarGeometry.forCar(id, g), errors);
            assertEquals(Map.of(), errors);
            assertFalse(m.isEmpty());
            return m;
        }
    }

    /** Does a look from the eye along d meet one of the boxes within a player's reach? */
    private static double hits(CarClickBoxes.Placed b, double[] eye, double[] d) {
        double w = b.width / 2, best = Double.POSITIVE_INFINITY;
        for (double[] at : b.at) {
            double t = GunMath.rayBox(eye[0], eye[1], eye[2], d[0], d[1], d[2], at[0] - w, at[1], at[2] - w, at[0] + w, at[1] + b.height, at[2] + w);
            if (t >= 0) {
                best = Math.min(best, t);
            }
        }
        return best;
    }

    private static final double[][] LIES = {{0, 0}, {0, 180}, {0, 90}, {0, -90}, {-90, 180}, {37, 180}, {37, 90}, {-140, -90}, {90, 0}, {211, 0}};

    @Test
    void theBoxesStayWithinTheBodyHoweverItLies() {
        for (var e : cars().entrySet()) {
            CarSpec n = PhysCar.bodySpec(e.getValue().spec());
            for (double[] lie : LIES) {
                String what = e.getKey() + " yaw " + lie[0] + " roll " + lie[1];
                double[] q = turn(lie[0], lie[1]), s = span(n, q);
                var b = place(n, q);
                int last = b.at.length - 1;
                for (double[] at : b.at) {
                    assertEquals(s[0], at[1], 1e-6, what + ": a box stands on the body's lowest point");
                    assertEquals(s[1] + CarClickBoxes.OVER, at[1] + b.height, 1e-6, what + ": and ends just over its highest");
                }
                // the row is centred on the body's middle, evenly spaced, no two boxes apart, the end ones never
                // further out than the body's own ends
                assertEquals(s[2], (b.at[0][0] + b.at[last][0]) / 2, 1e-9, what);
                assertEquals(s[4], (b.at[0][2] + b.at[last][2]) / 2, 1e-9, what);
                double step = Math.hypot(b.at[1][0] - b.at[0][0], b.at[1][2] - b.at[0][2]);
                for (int i = 1; i <= last; i++) {
                    assertEquals(step, Math.hypot(b.at[i][0] - b.at[i - 1][0], b.at[i][2] - b.at[i - 1][2]), 1e-9, what + ": evenly spaced");
                }
                assertTrue(step <= CarClickBoxes.SPACE * b.width / 2 + 1e-9, what + ": neighbours overlap");
                assertTrue(step * last / 2 <= n.hz + 1e-9, what + ": the end boxes' middles are on the body");
            }
        }
    }

    @Test
    void onItsWheelsOnTheGridTheyAreAsWideAsTheBodyAndFlushWithItsEnds() {
        for (var e : cars().entrySet()) {
            CarSpec n = PhysCar.bodySpec(e.getValue().spec());
            double[] q = turn(-90, 0), t = new double[3];
            var b = place(n, q);
            double wide = Math.max(1.2, n.hx * 2);
            assertEquals(wide, b.width, 1e-9, e.getKey());
            assertEquals(n.hy * 2 + 0.3, b.height, 1e-9, e.getKey());
            int last = b.at.length - 1;
            for (int i = 0; i <= last; i += last) {
                M.rotate(q[0], q[1], q[2], q[3], n.cx, n.cy - n.hy, n.cz + (i == 0 ? -1 : 1) * Math.max(0, n.hz - wide / 2), t);
                assertArrayEquals(new double[] {P[0] + t[0], P[1] + t[1], P[2] + t[2]}, b.at[i], 1e-9, e.getKey() + " box " + i);
            }
        }
    }

    @Test
    void onItsSideTheBoxesAreAsTallAsTheBodyIsWide() {
        for (var e : cars().entrySet()) {
            CarSpec n = PhysCar.bodySpec(e.getValue().spec());
            for (double roll : new double[] {90, -90}) {
                var b = place(n, turn(20, roll));
                assertTrue(b.width >= Math.max(1.2, n.hy * 2) - 1e-6, e.getKey() + ": no narrower than the body lying there");
                assertTrue(b.width <= Math.max(1.2, Math.max(n.hx, n.hy) * 2) + 1e-6, e.getKey() + ": no wider than the body's wider side (" + b.width + ")");
                assertEquals(n.hx * 2 + 0.3, b.height, 1e-6, e.getKey());
            }
        }
    }

    /**
     * Someone standing on the ground the car lies on, a block off its body on any side, looking at its middle from eye
     * height, clicks it: on its wheels, on its roof (where the boxes once stood in the air above it), on either side, at
     * every heading. Squares can't follow a turned body's corners exactly: the look meets a box at most 0.4 block after
     * it meets the body (supervisor ruling 2026-12-23; with three boxes it was 1.07 for the longest car).
     */
    private static double worst(Map<String, CarFit.Fitted> cars, String which) {
        double worst = 0, pitched = 0;
        java.util.Map<Integer, Integer> counts = new java.util.TreeMap<>();
        for (var e : cars.entrySet()) {
            CarSpec n = PhysCar.bodySpec(e.getValue().spec());
            counts.merge(CarClickBoxes.count(half(n)), 1, Integer::sum);
            // on its wheels, its roof, either side; and on its wheels nose up or down by 20 and 35 degrees (on a slope,
            // hung on the edge of a ravine)
            for (double[] lie : new double[][] {{0, 0}, {0, 180}, {0, 90}, {0, -90}, {20, 0}, {-20, 0}, {35, 0}, {-35, 0}}) {
                double pitch = lie[0], roll = lie[1];
                for (int yaw = 0; yaw < 360; yaw++) {
                    double[] q = turn(yaw, pitch, roll), s = span(n, q);
                    var b = place(n, q);
                    for (int deg = 0; deg < 360; deg += 15) {
                        double far = 1.0 + Math.max(n.hz, Math.max(n.hx, n.hy));
                        double[] eye = {s[2] + Math.sin(Math.toRadians(deg)) * far, s[0] + 1.62, s[4] + Math.cos(Math.toRadians(deg)) * far};
                        double[] d = {s[2] - eye[0], s[3] - eye[1], s[4] - eye[2]};
                        double l = M.len(d[0], d[1], d[2]);
                        d[0] /= l;
                        d[1] /= l;
                        d[2] /= l;
                        // the same look must meet the body itself (else it is the aim, not the boxes, that misses)
                        double[] o = new double[3], r = new double[3];
                        M.unrotate(q[0], q[1], q[2], q[3], eye[0] - P[0], eye[1] - P[1], eye[2] - P[2], o);
                        M.unrotate(q[0], q[1], q[2], q[3], d[0], d[1], d[2], r);
                        double t = GunMath.rayBox(o[0], o[1], o[2], r[0], r[1], r[2], n.cx - n.hx, n.cy - n.hy, n.cz - n.hz, n.cx + n.hx, n.cy + n.hy, n.cz + n.hz);
                        assertTrue(t >= 0, e.getKey() + ": the look meets the body");
                        double box = hits(b, eye, d);
                        worst = Math.max(worst, box - t);
                        if (pitch != 0) {
                            pitched = Math.max(pitched, box - t);
                        }
                        assertTrue(box - t <= 0.4, e.getKey() + " yaw " + yaw + " pitch " + pitch + " roll " + roll + ": a click from bearing " + deg + " meets the body at " + t + " and a box at " + box);
                    }
                }
            }
        }
        int total = 0, n = 0;
        for (var c : counts.entrySet()) {
            total += c.getKey() * c.getValue();
            n += c.getValue();
        }
        System.out.println("CLICK BOXES " + which + ": a box at most " + worst + " behind the body (pitched 20 or 35 degrees: " + pitched + "); boxes per car → cars " + counts + "; " + total + " for " + n + " cars");
        return worst;
    }

    @Test
    void anyoneBesideItClicksItAtEyeLevel() {
        worst(cars(), "test geometry");
    }

    @Test
    void anyoneBesideAPackCarClicksItAtEyeLevel() throws Exception {
        worst(pack(), "pack");
    }

    /** The first version's placement, for the record: the body's turned bottom is the top of a car on its roof. */
    @Test
    void theOldPlacementStoodAboveACarOnItsRoof() {
        for (var e : cars().entrySet()) {
            CarSpec n = PhysCar.bodySpec(e.getValue().spec());
            double[] q = turn(-90, 180), s = span(n, q), t = new double[3];
            M.rotate(q[0], q[1], q[2], q[3], n.cx, n.cy - n.hy, n.cz, t);
            assertEquals(s[1], P[1] + t[1], 1e-9, e.getKey() + ": the old position is the car's highest point");
            assertEquals(s[0], place(n, q).at[0][1], 1e-9, e.getKey() + ": the new one its lowest");
        }
    }
}
