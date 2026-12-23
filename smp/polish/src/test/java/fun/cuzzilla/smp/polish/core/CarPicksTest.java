package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.net.CarPick;
import fun.cuzzilla.smp.cars.net.CarSpec;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The server's checks on a client's pick of a car as it draws it (C_PICK; docs/CARS-PLAN.md § Driving client, "Clicking
 * a car that drives past"): the point in the pick box, the reach bound, one click per press.
 */
class CarPicksTest {
    private static final double REACH = 3;                  // vanilla's entity reach in survival

    private static double[][] box() {
        CarSpec n = new CarSpec();
        n.hx = 0.9;
        n.hy = 0.7;
        n.hz = 2.3;
        n.cy = 0.2;
        double[] lo = new double[3], hi = new double[3];
        CarPick.box(n, lo, hi);
        return new double[][] {lo, hi};
    }

    /** A car at the origin facing +z, unturned: car frame = world frame. */
    private static CarPicks.Verdict judge(double[] point, double[] eye, double speed, double ping) {
        double[][] b = box();
        return CarPicks.judge(b[0], b[1], point, point, eye, REACH, speed, ping);
    }

    @Test
    void theReachIsVanillasPlusSpeedTimesTheDelayCappedAtHalfASecond() {
        assertEquals(3, CarPicks.reach(REACH, 0, 0), 1e-12, "a standing car: vanilla's reach");
        assertEquals(0.30, CarPicks.delay(0), 1e-12, "no round trip: the longest playback delay and a tick");
        assertEquals(0.36, CarPicks.delay(60), 1e-12);
        assertEquals(0.5, CarPicks.delay(250), 1e-12, "ping 250: capped");
        assertEquals(0.5, CarPicks.delay(5000), 1e-12);
        assertEquals(3 + 15 * 0.30, CarPicks.reach(REACH, 15, 0), 1e-12);
        assertEquals(3 + 15 * 0.5, CarPicks.reach(REACH, 15, 250), 1e-12);
        assertEquals(3, CarPicks.reach(REACH, -1, 250), 1e-12, "a speed below nothing adds nothing");
    }

    @Test
    void aPickFromTwelveBlocksIsRefused() {
        double[] side = {0.9, 0.3, 0};
        for (double speed : new double[] {0, 5, 10, 15}) {
            for (double ping : new double[] {0, 60, 250, 2000}) {
                assertEquals(CarPicks.Verdict.FAR, judge(side, new double[] {0.9 + 12, 0.3, 0}, speed, ping), speed + " m/s, ping " + ping);
            }
        }
        assertEquals(CarPicks.Verdict.FAR, judge(side, new double[] {0.9 + 3.2, 0.3, 0}, 0, 250), "a standing car from 3.2 blocks");
        assertEquals(CarPicks.Verdict.OK, judge(side, new double[] {0.9 + 2.9, 0.3, 0}, 0, 250), "a standing car from 2.9 blocks");
        assertEquals(CarPicks.Verdict.OK, judge(side, new double[] {0.9 + 7.4, 0.3, 0}, 15, 0), "15 m/s on a good link: 7.5 blocks");
        assertEquals(CarPicks.Verdict.FAR, judge(side, new double[] {0.9 + 7.6, 0.3, 0}, 15, 0));
    }

    @Test
    void aPointOutsideTheBoxIsRefusedAndNothingIsClamped() {
        double[] eye = {3, 1, 0};
        assertEquals(CarPicks.Verdict.OK, judge(new double[] {0.9, 0.3, 0}, eye, 10, 60), "on the side");
        assertEquals(CarPicks.Verdict.OUTSIDE, judge(new double[] {0.95, 0.3, 0}, eye, 10, 60), "five hundredths off the side");
        assertEquals(CarPicks.Verdict.OUTSIDE, judge(new double[] {0, 0.5, 2.3 + 0.75}, new double[] {0, 1, 4}, 10, 60), "the air ahead of the nose");
        assertEquals(CarPicks.Verdict.OUTSIDE, judge(new double[] {0, 1.2, 0}, new double[] {0, 3, 0}, 10, 60), "over the roof");
        assertEquals(CarPicks.Verdict.OUTSIDE, judge(new double[] {Double.NaN, 0, 0}, eye, 10, 60));
    }

    @Test
    void theReachIsMeasuredToThePointAtTheServersPose() {
        double[][] b = box();
        double[] point = {0.9, 0.3, 0};
        // the server's car has driven on 6 blocks (+z) since the picture the player clicked: the eye beside the picture
        double[] world = {0.9, 0.3, 6};
        double[] eye = {2.9, 0.3, 0};
        assertEquals(CarPicks.Verdict.OK, CarPicks.judge(b[0], b[1], point, world, eye, REACH, 15, 250), "15 m/s at ping 250: 10.5 blocks");
        assertEquals(CarPicks.Verdict.FAR, CarPicks.judge(b[0], b[1], point, world, eye, REACH, 0, 250), "the same distance with the car standing");
    }

    @Test
    void anInteractionClickAndAPickInOneTickCountOnce() {
        CarPicks.Once once = new CarPicks.Once();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertTrue(once.first(a, 1, 100), "the box click");
        assertFalse(once.first(a, 1, 100), "the pick of the same press");
        assertTrue(once.first(a, 0, 100), "an attack in the same tick is another click");
        assertTrue(once.first(b, 1, 100), "another player");
        assertTrue(once.first(a, 1, 101), "the next tick (a held click repeats every 4)");
        assertFalse(once.first(a, 0, 100 + 0), "the attack again in tick 100");
        once.forget(a);
        assertTrue(once.first(a, 1, 101), "forgotten on quit");
    }

    @Test
    void aPassingCarSeatsFromAsFarAsItsPickReaches() {
        // getting in by the boxes: the car's centre within 6 blocks of the feet; a pick the server took (point in the
        // box, within reach at the server's pose, which is up to speed x delay ahead of the picture) seats from 6 plus
        // the same allowance, so a pick that is OK is never dropped at the seat (cars/test_click_moving, ping 250)
        assertEquals(6, CarPicks.seatRange(0, 0), 1e-12, "a standing car: as by the boxes");
        assertEquals(6 + 15 * 0.5, CarPicks.seatRange(15, 250), 1e-12);
        assertEquals(6 + 10 * 0.30, CarPicks.seatRange(10, 0), 1e-12);
    }

    @Test
    void theReachUsesTheFastestTheCarWentInTheLastHalfSecond() {
        // click_moving run 8: a driverless car braking from 11 to 4 m/s was drawn 0.25 s+ in the past at the faster
        // speed; judged at its speed now, the ping-250 tail picks were refused FAR (5.3-5.7 blocks against 4.7-5.6)
        CarPicks.Recent r = new CarPicks.Recent();
        assertEquals(0, r.max(), 1e-12, "nothing yet");
        for (double s : new double[] {11, 10, 9, 8, 7, 6, 5, 4}) {
            r.add(s);
        }
        assertEquals(11, r.max(), 1e-12, "8 ticks: the 11 m/s of 0.4 s ago still counts");
        r.add(3);
        r.add(3);
        assertEquals(11, r.max(), 1e-12, "10 ticks: the 11 m/s of 0.45 s ago is the oldest kept");
        r.add(3);
        assertEquals(10, r.max(), 1e-12, "the 11th tick: only 10 ticks (0.5 s, DELAY_MAX) are kept, the oldest is gone");
        for (int i = 0; i < 10; i++) {
            r.add(2);
        }
        assertEquals(2, r.max(), 1e-12);
        assertEquals(CarPicks.TICKS_KEPT * CarPicks.TICK, CarPicks.DELAY_MAX, 1e-12, "as long as the longest delay");
    }
}
