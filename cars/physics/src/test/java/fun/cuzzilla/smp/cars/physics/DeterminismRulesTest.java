package fun.cuzzilla.smp.cars.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The browser-equal rules (CARS-PLAN § Physics "Determinism"): the source scan, the helpers, the door. */
class DeterminismRulesTest {
    /** Where trigonometry is allowed: built once on one side, never inside the step. */
    static final Set<String> SETUP_ONLY = Set.of("Quat.java#fromYawDegrees", "Quat.java#axisAngle", "CarGeometry.java#*");

    static Path mainSources() {
        for (Path d = Path.of("").toAbsolutePath(); d != null; d = d.getParent()) {
            Path p = d.resolve("cars/physics/src/main/java");
            if (Files.isDirectory(p)) return p;
        }
        throw new IllegalStateException("cars/physics/src/main/java not found");
    }

    @Test
    void thePhysicsSourcesUseNoFormTheBrowserComputesDifferently() throws Exception {
        List<String> bad = SourceRules.scan(mainSources(), SETUP_ONLY);
        bad.forEach(b -> System.out.println("  " + b));
        assertTrue(bad.isEmpty(), bad.size() + " banned forms, first: " + (bad.isEmpty() ? "" : bad.get(0)));
    }

    @Test
    void theScanCatchesEachBannedForm() throws Exception {
        Path dir = Files.createTempDirectory("rules");
        Files.writeString(dir.resolve("X.java"), """
                class X {
                    double a(double x, double y) { return -x + y * -y; }          // 2 unary
                    double b(double x) { return x - 1 + -1.5 + (-2) - -.5; }       // literals only: fine
                    long c(double x) { return Math.round(x); }                     // round
                    boolean d(double x) { return Double.isInfinite(x) || Double.isNaN(x); }   // 2 library
                    double e(double x) { return StrictMath.sin(x); }               // trig outside setup
                    static double setup(double x) { return StrictMath.cos(x); }    // allowed (setup-only)
                    String f() { return "-x Math.round"; }                         // a string: fine
                    double g(double x) { return x > 0 ? -x : x; }                  // unary after ?
                }
                """);
        List<String> bad = SourceRules.scan(dir, Set.of("X.java#setup"));
        bad.forEach(b -> System.out.println("  " + b));
        assertEquals(7, bad.size(), String.valueOf(bad));
    }

    @Test
    void theHelpersGiveJavasAnswersAndTheBrowsersZero() {
        // neg: 0.0 − x, so −(+0.0) is +0.0 on both sides
        assertEquals(0L, Double.doubleToRawLongBits(M.neg(0.0)));
        assertEquals(Double.doubleToRawLongBits(0.0), Double.doubleToRawLongBits(M.neg(-0.0)));
        assertEquals(-2.5, M.neg(2.5));
        assertEquals(Double.NEGATIVE_INFINITY, M.neg(Double.POSITIVE_INFINITY));
        // round: Java's definition, bit for bit, on the awkward inputs
        double[] xs = {0, -0.0, 0.5, -0.5, 1.5, -1.5, 2.5, -2.5, 0.49999999999999994, -0.49999999999999994, 4503599627370495.5,
                4503599627370497.0, -4503599627370495.5, 9.007199254740993E15, 1e19, -1e19, Double.MAX_VALUE, -Double.MAX_VALUE,
                Double.MIN_VALUE, -Double.MIN_VALUE, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
                Long.MAX_VALUE, Long.MIN_VALUE, 123.4999999, -123.5000001, 2.675, -2.675};
        for (double x : xs) assertEquals(Math.round(x), M.round(x), "round " + x);
        float[] fs = {0.5f, -0.5f, 1.5f, -1.5f, -2.5f, 0.49999997f, 3e9f, -3e9f, Float.NaN, Float.POSITIVE_INFINITY, 8388609.5f};
        for (float x : fs) assertEquals(Math.round(x), M.round(x), "round " + x);
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 200_000; i++) {
            double x = (r.nextDouble() - 0.5) * Math.pow(2, r.nextInt(70) - 10);
            double h = Math.floor(x) + (r.nextBoolean() ? 0.5 : 0);   // exact halves too
            assertEquals(Math.round(x), M.round(x), "round " + x);
            assertEquals(Math.round(h), M.round(h), "round " + h);
        }
        // finite / nan / infinite with == only
        assertTrue(M.finite(1) && M.finite(-0.0) && !M.finite(Double.NaN) && !M.finite(Double.NEGATIVE_INFINITY));
        assertTrue(M.nan(Double.NaN) && !M.nan(Double.POSITIVE_INFINITY));
        assertTrue(M.infinite(Double.NEGATIVE_INFINITY) && !M.infinite(Double.NaN) && !M.infinite(5));
    }

    @Test
    void noNaNOrInfinityGetsThroughTheDoor() {
        CarSpec spec = CarSpec.sedan();
        CarSim sim = new CarSim(spec, Surfaces.standard());
        World w = new GridWorld(Surfaces.ROAD);
        double[] bad = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
        for (double x : bad) {
            // state: every field poisoned in turn; one step later the state is finite and sane, and a clean twin
            // poisoned the same way gives the same bits (the step never compared a NaN)
            for (int field = 0; field < 22; field++) {
                CarState s = CarState.spawn(spec, new Vec3(0, 0, 0), 0, 40);
                poison(s, field, x);
                sim.tick(s, CarInput.of(0.5, 0, 0.2, false), w);
                assertTrue(s.sane(spec), "field " + field + " = " + x + " left the state insane");
                CarState t = CarState.spawn(spec, new Vec3(0, 0, 0), 0, 40);
                poison(t, field, x);
                sim.tick(t, CarInput.of(0.5, 0, 0.2, false), w);
                assertEquals(java.util.Arrays.toString(s.encode()), java.util.Arrays.toString(t.encode()));
            }
            // input: refused as 0
            CarInput in = CarInput.of(x, x, x, false);
            assertEquals(0, in.throttle01());
            assertEquals(0, in.brake01());
            assertEquals(0, in.steer11());
            // push: ignored
            CarState s = CarState.spawn(spec, new Vec3(0, 0, 0), 0, 40);
            sim.tick(s, CarInput.NONE, w, new Vec3(x, 0, x));
            assertTrue(s.sane(spec));
            // spec: refused
            CarSpec bent = CarSpec.sedan();
            bent.mu = x;
            assertFalse(accepts(bent), "a spec with mu = " + x);
            CarSpec bentWheel = CarSpec.sedan();
            bentWheel.wheels[0].damper = x;
            assertFalse(accepts(bentWheel), "a spec with a wheel's damper = " + x);
        }
        // huge input is clamped, not wrapped
        assertEquals(1.0, CarInput.of(1e300, 0, 0, false).throttle01());
        assertEquals(-1.0, CarInput.of(0, 0, -1e300, false).steer11());
    }

    private static boolean accepts(CarSpec s) {
        try {
            s.validate();
            return true;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private static void poison(CarState s, int field, double x) {
        switch (field) {
            case 0 -> s.px = x; case 1 -> s.py = x; case 2 -> s.pz = x;
            case 3 -> s.vx = x; case 4 -> s.vy = x; case 5 -> s.vz = x;
            case 6 -> s.qw = x; case 7 -> s.qx = x; case 8 -> s.qy = x; case 9 -> s.qz = x;
            case 10 -> s.wx = x; case 11 -> s.wy = x; case 12 -> s.wz = x;
            case 13 -> s.spin[0] = x; case 14 -> s.compression[1] = x; case 15 -> s.wear[2] = x;
            case 16 -> s.steer = x; case 17 -> s.engineSpeed = x; case 18 -> s.fuel = x;
            case 19 -> s.powerScale = x; case 20 -> s.topSpeedScale = x; default -> s.shiftTimer = x;
        }
    }
}
