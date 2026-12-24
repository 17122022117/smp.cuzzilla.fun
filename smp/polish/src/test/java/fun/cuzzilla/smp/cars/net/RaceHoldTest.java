package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceHold;
import org.junit.jupiter.api.Test;

/**
 * The grid hold (polish core.race.RaceHold, sent by RaceMods) on the real physics: held with the engine running, a car
 * goes nowhere with the throttle flat for the whole of the lights, and pressing it gains nothing: at the release a car
 * that was floored and one that wasn't are in exactly the same state, and leave the line the same.
 * (In this package for Bench; it is a racing test, not one of the cars' own.)
 */
class RaceHoldTest {
    private static final int FLOOR = CarInput.pack(1, 0, 0, 0);

    private static PhysCar grid() {
        PhysCar c = Bench.car(new Bench.World(), 0, 0, 0);
        c.state().running = true;                      // the race starts the engine before the grid: no cranking at GO
        c.state().occupied = true;
        for (int i = 0; i < Net.STEP_HZ; i++) c.step(0);   // settled on its springs
        return c;
    }

    /** Where CarState.encode puts the flags byte: before the step count (a long) at the end. */
    private static int flagsAt(int length) {
        return length - 1 - 8;
    }

    private static void mods(PhysCar c, boolean held) {
        c.mods(PhysCar.modsBlob(RaceHold.mods(c.state(), held, 1, 1), false, 0));
    }

    @Test void aHeldCarStaysPutWithTheEngineRunningAndRevvingGainsNothing() {
        PhysCar floored = grid(), still = grid();
        mods(floored, true);
        mods(still, true);
        double z0 = floored.state().pz;
        for (int i = 0; i < 10 * Net.STEP_HZ; i++) {    // 3-2-1 and five lights and the longest hold: under 10 s
            floored.step(FLOOR);
            still.step(0);
        }
        assertTrue(Math.abs(floored.state().pz - z0) < 0.02, "held: moved " + (floored.state().pz - z0));
        assertTrue(floored.state().running, "the engine still runs");
        // byte for byte, but for the pedal's memory: the "creep" flag (bit 64 of the flags byte) says the pedal was down
        byte[] a = still.state().encode(), b = floored.state().encode();
        int flags = flagsAt(a.length);
        a[flags] &= ~64;
        b[flags] &= ~64;
        assertArrayEquals(a, b, "flooring it during the hold changed nothing: pose, motion, wheels, engine");
        mods(floored, false);
        mods(still, false);
        for (int i = 0; i < 2 * Net.STEP_HZ; i++) {
            floored.step(FLOOR);
            still.step(FLOOR);
        }
        assertEquals(still.state().pz, floored.state().pz, 0, "the same launch");
        assertTrue(floored.state().pz - z0 > 5, "released: it went " + (floored.state().pz - z0));
    }

    /**
     * Owner 12-24 (live): throttling and letting go during the lights pushed the car forward a bit. The tap armed the
     * automatic's idle creep, which the governor didn't cap. Taps of the throttle and of the brake (reverse), each let go,
     * must leave a held car exactly where it stood, and it must leave the line like a car nobody touched.
     */
    @Test void tapsAndLettingGoDuringTheHoldMoveNothing() {
        int back = CarInput.pack(0, 1, 0, 0);
        for (int pedal : new int[] {FLOOR, back}) {
            PhysCar tapped = grid(), still = grid();
            mods(tapped, true);
            mods(still, true);
            double x0 = tapped.state().px, z0 = tapped.state().pz, most = 0;
            for (int i = 0; i < 10 * Net.STEP_HZ; i++) {
                int t = i % 120;                           // a 0.25 s tap every second, then let go
                tapped.step(t < 30 ? pedal : 0);
                still.step(0);
                most = Math.max(most, Math.hypot(tapped.state().px - x0, tapped.state().pz - z0));
            }
            assertTrue(most < 1e-3, "held, tapped " + (pedal == FLOOR ? "throttle" : "brake") + ": moved up to " + most + " blocks");
            byte[] a = still.state().encode(), b = tapped.state().encode();
            int flags = flagsAt(a.length);
            a[flags] &= ~64;
            b[flags] &= ~64;
            assertArrayEquals(a, b, "taps during the hold changed nothing: pose, motion, wheels, engine");
        }
    }
}
