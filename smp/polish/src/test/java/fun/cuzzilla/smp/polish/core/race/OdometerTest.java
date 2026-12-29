package fun.cuzzilla.smp.polish.core.race;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class OdometerTest {
    /** Along x from x0 at v blocks/s for n poses of 0.05 s, from second t0; the second it ends at. */
    private static double drive(Odometer o, double t0, double x0, double v, int n, boolean counts) {
        for (int i = 0; i <= n; i++) o.pose(t0 + i * 0.05, x0 + v * i * 0.05, 0, v, counts);
        return t0 + n * 0.05;
    }

    @Test
    void addsTheWayDrivenOnce() {
        Odometer o = new Odometer();
        drive(o, 0, 0, 20, 100, true);
        assertEquals(100, o.take(), 1e-6);
        assertEquals(0, o.take(), 0, "taken once");
    }

    @Test
    void backwardsAndRoundABendCountToo() {
        Odometer o = new Odometer();
        for (int i = 0; i <= 200; i++) {
            double a = 2 * Math.PI * i / 200;
            o.pose(i * 0.05, 10 * Math.cos(a), 10 * Math.sin(a), 2 * Math.PI, true);
        }
        assertEquals(2 * Math.PI * 10, o.take(), 0.05);
    }

    @Test
    void aCarThatIsPutSomewhereDidNotDriveThere() {
        Odometer o = new Odometer();
        double t = drive(o, 0, 0, 20, 20, true);
        o.lifted();
        o.pose(t + 0.05, 21, 0, 20, true);                       // near enough that the speed alone would explain it
        assertEquals(20, o.take(), 1e-6);
        o.pose(t + 0.10, 500, 0, 20, true);                      // and nobody said so: too far for its speed
        assertEquals(0, o.take(), 1e-6);
        drive(o, t + 0.15, 501, 20, 20, true);
        assertEquals(21, o.take(), 1e-6, "from there on it counts again");
    }

    @Test
    void aGapInTheReportsKeepsTheWay() {
        Odometer o = new Odometer();
        o.pose(0, 0, 0, 20, true);
        o.pose(1, 20, 0, 20, true);
        assertEquals(20, o.take(), 1e-6);
    }

    @Test
    void onlyWhatCountsIsAddedAndNothingIsMadeUpForAfterwards() {
        Odometer o = new Odometer();
        double t = drive(o, 0, 0, 20, 100, false);
        assertEquals(0, o.take(), 0);
        drive(o, t, 100, 20, 20, true);
        assertEquals(20, o.take(), 1e-6);
        o.pose(0, 0, 0, 20, true);                               // the car's clock started again: no way from the future
        assertEquals(0, o.take(), 0);
    }
}
