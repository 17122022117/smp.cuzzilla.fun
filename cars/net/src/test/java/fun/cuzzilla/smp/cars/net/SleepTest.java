package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Where a car nobody drives comes to rest is the simulation's business alone. The server used to put it to sleep after
 * 1000 ms of wall clock at rest: a tick that came late (a loaded machine) owed more steps at once, and the same drop
 * from the same state froze one step apart (found by the survival layer's ravine test: 233 against 234 steps). Now the
 * stepping ends after a count of the car's own steps at rest, counted step by step.
 */
class SleepTest {
    /** An empty car is thrown (2 blocks up, 8 m/s, turning) at 0.2 s; the server's ticks stall for {@code len} s from {@code at}. */
    private static byte[] rest(double at, double len, int[] steps) {
        Rig rig = new Rig(7, new Bench.World());
        rig.car(1, 0, 0, 0);
        rig.stallAt = at;
        rig.stallLen = len;
        rig.net.at(0.2, () -> {
            CarView v = new CarView();
            v.set(rig.server.car(1).now);
            v.py += 2;
            v.vz = 8;
            v.wy = 0.6;
            rig.server.nudge(1, v, rig.ms());
        });
        rig.net.run(30);
        assertEquals(CarServer.ASLEEP, rig.server.car(1).mode, "it sleeps (stall " + len + " s at " + at + ")");
        assertTrue(Math.abs(rig.server.car(1).now.pz) > 3, "after it went somewhere: " + rig.server.car(1).now.pz);
        steps[0] = rig.server.car(1).now.seq;
        return rig.sims.get(1).save();
    }

    @Test void whereACarSleepsDoesNotDependOnWhenTheTicksCame() {
        int[] plain = new int[1], other = new int[1];
        byte[] a = rest(-1, 0, plain);
        // stalls of every length, while it flies, while it rolls out, and across the second it rests before it sleeps
        for (double at : new double[] {0.5, 1.5, 2.5, 3.5, 4.5, 5.5}) {
            for (double len : new double[] {0.037, 0.13, 0.48, 0.95}) {
                byte[] b = rest(at, len, other);
                assertEquals(plain[0], other[0], "the same number of steps, stall " + len + " s at " + at);
                assertArrayEquals(a, b, "the same state, bit for bit, stall " + len + " s at " + at);
            }
            for (double early = 0.9; early < 1.1; early += 0.011) {     // (around the moment it falls asleep)
                byte[] b = rest(at + early, 0.06, other);
                assertArrayEquals(a, b, "the same state, bit for bit, stall 0.06 s at " + (at + early));
            }
        }
    }
}
