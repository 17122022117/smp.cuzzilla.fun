package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Everything that turns a number into wire units must give the same units on the server (a JVM) and in the browser
 * (TeaVM: Math.round rounds halves away from zero there, −x of +0.0 is +0.0, isInfinite is true for NaN and a
 * comparison with a NaN may take the other branch). The sources never use those forms (NetRulesTest); here are the
 * values where they would differ: negative exact halves, 0.49999999999999994, both zeros, NaN and ±infinity. The
 * expected units are written out by Java's definition, nearest with halves up.
 */
class QuantiseTest {
    private static final double BELOW_HALF = 0.49999999999999994;

    @Test void roundIsJavasOnTheValuesWhereTheBrowsersDiffers() {
        double[] x = {-0.5, -1.5, -2.5, -1000000.5, 0.5, 1.5, 2.5, BELOW_HALF, -BELOW_HALF, 0.0, -0.0, 4503599627370497.0, -4503599627370497.0,
                9007199254740993.0, 1e300, -1e300, Double.MIN_VALUE, -Double.MIN_VALUE, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
        long[] want = {0, -1, -2, -1000000, 1, 2, 3, 0, 0, 0, 0, 4503599627370497L, -4503599627370497L,
                9007199254740992L, Long.MAX_VALUE, Long.MIN_VALUE, 0, 0, 0, Long.MAX_VALUE, Long.MIN_VALUE};
        for (int i = 0; i < x.length; i++) {
            assertEquals(want[i], M.round(x[i]), "round(" + x[i] + ")");
            assertEquals(Math.round(x[i]), M.round(x[i]), "Java's own, " + x[i]);
        }
        assertEquals(0L, Double.doubleToRawLongBits(M.neg(0.0)), "-(+0.0) is +0.0, as in the browser");
        assertEquals(0L, Double.doubleToRawLongBits(M.neg(-0.0)));
        assertTrue(M.nan(Double.NaN) && !M.finite(Double.NaN) && !M.infinite(Double.NaN), "NaN is not infinite");
        assertTrue(M.infinite(Double.NEGATIVE_INFINITY) && !M.finite(Double.POSITIVE_INFINITY) && M.finite(-0.0));
        assertTrue(M.nan(M.clamp(Double.NaN, 0, 1)), "clamp says NaN before it compares");
    }

    @Test void pedalsAndWheelPackTheSameOnBothSides() {
        // throttle and brake: k + 0.5 of 255 is a half; halves go up
        assertEquals(1, CarInput.pack(0.5 / 255, 0, 0, 0) >>> 24);
        assertEquals(0, CarInput.pack(-0.0, -0.0, -0.0, 0));
        assertEquals(0, CarInput.pack(0.0, 0.0, 0.0, 0));
        // the wheel is signed: -0.5, -1.5, -2.5 units go UP (to 0, -1, -2), where the browser's own round went down
        for (int k = 0; k < 127; k++) {
            int steer = (byte) (CarInput.pack(0, 0, -(k + 0.5) / 127, 0) >> 8);
            long units = Math.round(-(k + 0.5) / 127 * 127);      // (Java's, on the JVM this test runs on)
            assertEquals(units, steer, "wheel at -" + (k + 0.5) + " units");
            assertTrue(steer == -k || steer == -k - 1);
        }
        assertEquals(0, (byte) (CarInput.pack(0, 0, -0.5 / 127, 0) >> 8), "-0.5 units is 0 (halves up), not -1");
        // not numbers: nothing pressed; infinities: the end of the range
        assertEquals(0, CarInput.pack(Double.NaN, Double.NaN, Double.NaN, 0));
        assertEquals(CarInput.pack(1, 1, 1, 0), CarInput.pack(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0));
        assertEquals(CarInput.pack(0, 0, -1, 0), CarInput.pack(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, 0));
    }

    private static CarView there(CarView v) {
        Wire.Out o = new Wire.Out();
        CarCodec.writeView(o, v);
        CarView back = new CarView();
        CarCodec.readView(new Wire.In(o.bytes()), back);
        return back;
    }

    private static byte[] bytes(CarView v) {
        Wire.Out o = new Wire.Out();
        CarCodec.writeView(o, v);
        return o.bytes();
    }

    @Test void aViewQuantisesTheSameOnBothSides() {
        // positions in 1/4096 block: a negative coordinate exactly on a half goes up (−0.5 → 0, −1.5 → −1, −2.5 → −2)
        double[] units = {-0.5, -1.5, -2.5, -40960000.5, 0.5, 1.5, BELOW_HALF, -BELOW_HALF, 0.0, -0.0};
        long[] want = {0, -1, -2, -40960000, 1, 2, 0, 0, 0, 0};
        for (int i = 0; i < units.length; i++) {
            CarView v = new CarView();
            v.px = units[i] / 4096;                          // (a power of two: the product is exact)
            v.py = units[i] / 4096;
            v.pz = units[i] / 4096;
            v.vx = units[i] / 256;
            v.wy = units[i] / 1024;
            v.steer = units[i] / 16384;
            v.spin[0] = units[i] / 64;
            v.rpm = Math.abs(units[i]);
            CarView b = there(v);
            assertEquals(want[i], b.px * 4096, 0, "px at " + units[i] + " units");
            assertEquals(want[i], b.pz * 4096, 0, "pz at " + units[i] + " units");
            assertEquals(Math.max(-0x800000, want[i]), b.py * 4096, 0, "py at " + units[i] + " units");
            assertEquals(Math.max(-32768, want[i]), b.vx * 256, 0, "vx at " + units[i] + " units");
            assertEquals(Math.max(-32768, want[i]), b.wy * 1024, 0, "wy at " + units[i] + " units");
            assertEquals(Math.max(-32768, want[i]), b.steer * 16384, 0, "steer at " + units[i] + " units");
            assertEquals(Math.max(-32768, want[i]), b.spin[0] * 64, 0, "spin at " + units[i] + " units");
            assertEquals(Math.min(65535, Math.round(Math.abs(units[i]))), b.rpm, 0, "rpm at " + units[i]);
        }
        // suspension travel in 1/510 m: 0.5 units up (0.49999999999999994 / 510 × 510 is 0.5 again: the powers of two above carry that case)
        CarView v = new CarView();
        v.compression[0] = 0.5 / 510;
        v.compression[1] = 0.4 / 510;
        v.compression[2] = -0.0;
        v.compression[3] = 7;
        CarView b = there(v);
        assertEquals(1, Math.round(b.compression[0] * 510));
        assertEquals(0, Math.round(b.compression[1] * 510));
        assertEquals(0, Math.round(b.compression[2] * 510));
        assertEquals(255, Math.round(b.compression[3] * 510));
        // both zeros are one view on the wire
        CarView plus = new CarView(), minus = new CarView();
        minus.px = minus.py = minus.pz = minus.vx = minus.vy = minus.vz = minus.wx = minus.wy = minus.wz = minus.steer = minus.rpm = -0.0;
        minus.qx = minus.qy = minus.qz = -0.0;
        assertArrayEquals(bytes(plus), bytes(minus));
    }

    @Test void aViewThatIsNotANumberStillHasOneEncoding() {
        // A simulation never holds such a state (PhysCar.load and the core refuse it: PhysCarTest.garbageIsRefused,
        // the server drops such a report), but if a view of one were ever written, no comparison decides its bytes.
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            CarView v = new CarView();
            v.px = v.py = v.pz = v.vx = v.wy = v.steer = v.rpm = bad;
            v.spin[0] = v.compression[0] = bad;
            v.qx = bad;
            CarView b = there(v);
            boolean nan = bad != bad, up = bad > 0;
            assertEquals(nan ? 0 : up ? 0x7fffff : -0x800000, b.py * 4096, 0, "py " + bad);
            assertEquals(nan ? 0 : up ? 32767 : -32768, b.vx * 256, 0, "vx " + bad);
            assertEquals(nan ? 0 : up ? 32767 : -32768, b.spin[0] * 64, 0, "spin " + bad);
            assertEquals(nan ? 0 : up ? 65535 : 0, b.rpm, 0, "rpm " + bad);
            assertEquals(nan ? 0 : up ? 255 : 0, Math.round(b.compression[0] * 510), "compression " + bad);
            assertEquals(1, b.qw, 1e-4, "a rotation that is not a number is drawn as none");
            assertTrue(b.finite());
        }
        assertEquals(0, CarCodec.Status.fuelLevel(Double.NaN, 50));
        assertEquals(0, CarCodec.Status.fuelLevel(10, Double.NaN));
        assertEquals(0, CarCodec.Status.fuelLevel(-0.0, 50));
        assertEquals(0, CarCodec.Status.fuelLevel(Double.POSITIVE_INFINITY, 50), "not a number of litres");
        assertEquals(1, CarCodec.Status.fuelLevel(0.5 / 255 * 50 / 2, 50), "anything in the tank shows");
    }

    @Test void theRotationPacksTheSameForBothZerosAndNegativeHalves() {
        // the three kept components in 1/(16383·√2): signs flip with the largest one's sign; -0.0 and +0.0 pack alike
        long a = CarCodec.packQuat(0.0, 0.0, 0.0, 1), b = CarCodec.packQuat(-0.0, -0.0, -0.0, 1);
        assertEquals(a, b);
        assertEquals(CarCodec.packQuat(0.1, -0.2, 0.3, 0.9), CarCodec.packQuat(-0.1, 0.2, -0.3, -0.9), "q and -q are one rotation and one encoding");
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 20000; i++) {                    // q and −q: every component's units are negated before rounding
            double x = r.nextGaussian(), y = r.nextGaussian(), z = r.nextGaussian(), w = r.nextGaussian();
            long p = CarCodec.packQuat(x, y, z, w), n = CarCodec.packQuat(M.neg(x), M.neg(y), M.neg(z), M.neg(w));
            assertEquals(p, n);
        }
    }
}
