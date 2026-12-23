package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The box a click on a car is judged against, and the look into it (docs/CARS-PLAN.md § Driving client, C_PICK). */
class CarPickTest {
    private static CarSpec body() {
        CarSpec n = new CarSpec();
        n.hx = 0.9;
        n.hy = 0.7;
        n.hz = 2.3;
        n.cx = 0;
        n.cy = 0.2;
        n.cz = -0.3;
        return n;
    }

    @Test
    void theBoxIsTheBodysReachingDownToTheWheels() {
        double[] lo = new double[3], hi = new double[3];
        CarPick.box(body(), lo, hi);
        assertEquals(-0.9, lo[0], 1e-12);
        assertEquals(0.2 - 0.7 - 0.4, lo[1], 1e-12);
        assertEquals(-0.3 - 2.3, lo[2], 1e-12);
        assertEquals(0.9, hi[0], 1e-12);
        assertEquals(0.9, hi[1], 1e-12);
        assertEquals(2.0, hi[2], 1e-12);
    }

    @Test
    void insideIsTheBoxGiveOrTakeAWireUnitAndNeverANaN() {
        double[] lo = new double[3], hi = new double[3];
        CarPick.box(body(), lo, hi);
        assertTrue(CarPick.inside(lo, hi, 0.9, 0, 0), "on the left side");
        assertTrue(CarPick.inside(lo, hi, 0.9 + 0.005, 0, 0), "half a hundredth outside: the wire's rounding");
        assertFalse(CarPick.inside(lo, hi, 0.95, 0, 0), "five hundredths outside");
        assertFalse(CarPick.inside(lo, hi, 0, 0, 2.0 + 0.75), "the air ahead of the nose");
        assertFalse(CarPick.inside(lo, hi, Double.NaN, 0, 0));
        assertFalse(CarPick.inside(lo, hi, 0, Double.POSITIVE_INFINITY, 0));
    }

    @Test
    void aLookAcrossAStandingCarMeetsItsSideAndOneOverItsRoofMissesIt() {
        double[] lo = new double[3], hi = new double[3], at = new double[3];
        CarPick.box(body(), lo, hi);
        // the car at (10, 64, 20) facing +z (no turn); the eye 2 blocks to its left (+x), looking right (-x)
        double t = CarPick.look(12.9, 64.5, 20.5, -1, 0, 0, 10, 64, 20, 0, 0, 0, 1, lo, hi, at);
        assertEquals(2.0, t, 1e-9);
        assertEquals(0.9, at[0], 1e-9);
        assertEquals(0.5, at[1], 1e-9);
        assertEquals(0.5, at[2], 1e-9);
        assertEquals(-1, CarPick.look(12.9, 66, 20.5, -1, 0, 0, 10, 64, 20, 0, 0, 0, 1, lo, hi, at), 0, "over the roof");
        assertEquals(-1, CarPick.look(12.9, 64.5, 20.5, 1, 0, 0, 10, 64, 20, 0, 0, 0, 1, lo, hi, at), 0, "looking away");
    }

    @Test
    void aTurnedCarIsMetInItsOwnFrameAndTheWorldPointComesBack() {
        double[] lo = new double[3], hi = new double[3], at = new double[3], w = new double[3];
        CarPick.box(body(), lo, hi);
        // turned 90 degrees about y: its nose (+z) points to world +x; the eye ahead of the nose looking back at it
        double s = Math.sqrt(0.5);
        double t = CarPick.look(15, 64.5, 20, -1, 0, 0, 10, 64, 20, 0, s, 0, s, lo, hi, at);
        assertEquals(3.0, t, 1e-9, "the nose is 2 blocks ahead of the centre of mass");
        assertEquals(2.0, at[2], 1e-9);
        CarPick.world(at[0], at[1], at[2], 10, 64, 20, 0, s, 0, s, w);
        assertEquals(12, w[0], 1e-9);
        assertEquals(64.5, w[1], 1e-9);
        assertEquals(20, w[2], 1e-9);
    }

    @Test
    void anEyeInsideTheBoxMeetsItAtOnceAndARayAlongAFaceIsJudgedBySlab() {
        double[] lo = new double[3], hi = new double[3], at = new double[3];
        CarPick.box(body(), lo, hi);
        assertEquals(0, CarPick.look(10, 64.3, 20, 1, 0, 0, 10, 64, 20, 0, 0, 0, 1, lo, hi, at), 1e-12);
        assertEquals(-1, CarPick.ray(5, 0, 0, 0, 0, 1, lo, hi), 0, "parallel to z, outside in x");
        assertTrue(CarPick.ray(0, 0, -9, 0, 0, 1, lo, hi) > 0, "parallel to x and y, inside both slabs");
        assertEquals(-1, CarPick.ray(Double.NaN, 0, -9, 0, 0, 1, lo, hi), 0);
    }

    @Test
    void thePointSurvivesTheWire() {
        byte[] m = CarCodec.pick(7, Net.PICK_USE, 0.9, 0.512345, -2.4);
        Wire.In in = new Wire.In(m);
        assertEquals(Net.C_PICK, in.u8());
        assertEquals(7, in.varint());
        assertEquals(Net.PICK_USE, in.u8());
        double x = in.i24() / 4096.0, y = in.i24() / 4096.0, z = in.i24() / 4096.0;
        double[] lo = new double[3], hi = new double[3];
        CarPick.box(body(), lo, hi);
        assertTrue(CarPick.inside(lo, hi, x, y, z), "a point on the box's face is still in it after the wire: " + x + " " + y + " " + z);
        assertEquals(0.512345, y, 1.0 / 8192);
    }
}
