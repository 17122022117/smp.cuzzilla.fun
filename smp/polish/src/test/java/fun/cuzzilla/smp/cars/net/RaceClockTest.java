package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceClock;
import fun.cuzzilla.smp.polish.core.race.RaceHold;
import fun.cuzzilla.smp.polish.core.race.RaceStart;
import org.junit.jupiter.api.Test;

/**
 * Race timing in server view (docs/RACING-PLAN.md § Timing in server view) through polish's one seam,
 * core.race.RaceClock.served over CarServer.serverMs: a driver who holds their reports back gets no earlier start
 * and no shorter run than an honest one at the same ping.
 */
class RaceClockTest {
    static final double GO = 8.0, RUN = 40;               // lights out (s); the timed run (blocks along the lane)
    static final double STEP_S = 1.0 / Net.STEP_HZ;

    @Test void servedReadsTheRaceClockInTheGamesSeconds() {
        RaceClock c = RaceClock.served(seq -> 1000.0 + seq * 1000.0 / RaceClock.STEP_HZ, () -> 500);
        assertEquals(1.5, c.seconds(0), 1e-12);
        assertEquals(2.5, c.seconds(RaceClock.STEP_HZ), 1e-12);
        assertTrue(Double.isNaN(RaceClock.served(seq -> Double.NaN, () -> 0).seconds(5)), "unknown until the driver reports");
    }

    /** {first move − GO, the run's end − GO}, seconds on the served race clock. */
    private static double[] run(double holdBack) {
        Rig rig = new Rig(77, new Bench.World());
        Rig.Client d = rig.client(1, 60, 0.3, 0);
        d.script = t -> t < 3 ? 0 : CarInput.pack(1, 0, 0, 0);
        rig.car(1, 0, 0, 0);
        double z0 = rig.server.car(1).now.pz;
        d.start();
        double up = d.up.oneWay;
        if (holdBack > 0) {
            rig.net.at(1, () -> d.up.oneWay = up + holdBack);     // its reports held back until lights out
            rig.net.at(GO, () -> d.up.oneWay = up);
        }
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        byte[][] blob = new byte[2][];
        rig.net.at(1.5, () -> {
            PhysCar sim = (PhysCar) rig.server.car(1).sim;
            blob[0] = PhysCar.modsBlob(RaceHold.mods(sim.state(), true, 1, 1), false, 0);
            blob[1] = PhysCar.modsBlob(RaceHold.mods(sim.state(), false, 1, 1), false, 0);
            rig.server.setMods(1, blob[0], rig.ms());
        });
        rig.net.at(GO - RaceStart.lead(60) / 1000, () -> rig.server.setModsAt(1, blob[1], GO * 1000, rig.ms()));
        rig.net.run(GO + 8);
        RaceClock clock = RaceClock.served(seq -> rig.server.serverMs(1, seq), () -> 0);
        // moving: as NetSimRaceTest counts it (faster than 1 cm/s along the lane), looked for from a second before GO
        int moved = d.firstStepWhere(f -> f.t >= GO - 1 && f.vz > 0.01), done = d.firstStepWhere(f -> f.z - z0 >= RUN);
        assertTrue(moved >= 0 && done >= 0, "it ran (held back " + holdBack + ")");
        return new double[] {clock.seconds(moved) - GO, clock.seconds(done) - GO};
    }

    @Test void aHeldBackClientGetsNoEarlierTimesInServerView() {
        double[] honest = run(0), held = run(1.5), half = run(0.75);
        System.out.printf(java.util.Locale.ROOT, "RACECLOCK honest start %.4f run %.4f; held back 1.5 s start %.4f run %.4f; 0.75 s start %.4f run %.4f%n",
                honest[0], honest[1], held[0], held[1], half[0], half[1]);
        assertTrue(honest[0] >= -1e-9 && honest[0] <= 3 * STEP_S + 1e-9, "honest: released at lights out on the race clock (its step or the clutch's next two): " + honest[0]);
        for (double[] c : new double[][] {held, half}) {
            assertTrue(c[0] >= -1e-9, "a held-back client never starts before lights out in server view: " + c[0]);
            assertTrue(c[1] >= honest[1] - STEP_S, "and never finishes the run sooner, to the step: " + c[1] + " / " + honest[1]);
        }
    }
}
