package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceHold;
import fun.cuzzilla.smp.polish.core.race.RaceStart;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * The race start on the simulated network as polish RaceMods does it (protocol 7): held on the grid, the release
 * stamped on lights out with CarServer.setModsAt and announced RaceStart.lead ahead. The driver floors it from before
 * the lights. At ping 20 and 250 the car moves at the same instant on its race clock (server view) and on the true
 * clock, within the clutch's first steps; nobody is corrected and the held car never creeps. Prints the table for
 * docs/RACING-PLAN.md § The start.
 */
class RaceLaunchTest {
    private static final List<String> OUT = new ArrayList<>();
    static final double HOLD_AT = 0.7, GO = 8.0;          // held before anyone presses anything (as on the grid)
    static final double STEP_MS = 1000.0 / Net.STEP_HZ;

    @AfterAll static void write() throws IOException {
        Path p = Rig.report("race-launch");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    private static byte[] blob(Rig rig, boolean held) {
        PhysCar sim = (PhysCar) rig.server.car(1).sim;
        return PhysCar.modsBlob(RaceHold.mods(sim.state(), held, 1, 1), false, 0);
    }

    /** {first move on the race clock − GO (ms), first true move − GO (ms), creep while held (blocks), corrections, lead (ms)}. */
    private static double[] launch(double rtt) {
        Rig rig = new Rig(41, new Bench.World());
        Rig.Client d = rig.client(1, rtt, 0.3, 0), w = rig.client(2, rtt, 0.3, 0);
        // floored from 2 s, long after the hold took (protocol 7: setMods holds from a step a round trip, one resend and
        // 0.15 s ahead, about 0.4 s after HOLD_AT), as on a grid where the hold comes before anyone presses anything
        d.script = t -> t < 2.0 ? 0 : CarInput.pack(1, 0, 0, 0);
        rig.car(1, 0, 0, 0);
        d.start();
        w.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.watch(2, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        rig.net.at(HOLD_AT, () -> rig.server.setMods(1, blob(rig, true), rig.ms()));
        double lead = RaceStart.lead(rtt);
        rig.net.at(GO - lead / 1000, () -> rig.server.setModsAt(1, blob(rig, false), GO * 1000, rig.ms()));
        rig.net.run(GO + 4);
        double z0 = Double.NaN, movedTrue = Double.NaN, lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (Rig.Frame x : d.body) {
            if (x.t >= HOLD_AT + rtt / 1000 + 1 && x.t < GO - 0.5) {
                if (Double.isNaN(z0)) z0 = x.z;
                lo = Math.min(lo, x.z);
                hi = Math.max(hi, x.z);
            }
            if (!Double.isNaN(z0) && Double.isNaN(movedTrue) && x.z > z0 + 0.01) movedTrue = x.t - GO;
        }
        // moving on the race clock: as NetSimRaceTest counts it (faster than 1 cm/s along the lane), from 0.5 s before GO
        int seq = d.firstStepWhere(fr -> fr.t >= GO - 0.5 && fr.vz > 0.01);
        double movedClock = rig.server.serverMs(1, seq) - GO * 1000;
        return new double[] {movedClock, movedTrue * 1000, hi - lo, d.corrections, lead};
    }

    @Test void theGridLetsGoOnOneInstantAtPing20And250() {
        OUT.add("### Race start: held from the grid, the release stamped on lights out (setModsAt), announced RaceStart.lead ahead");
        OUT.add("");
        OUT.add("| ping | lead (ms) | moving after GO, race clock (ms) | 1 cm moved after GO, true (ms) | creep while held (blocks) | corrections |");
        OUT.add("|---|---|---|---|---|---|");
        double[] pings = {20, 250};
        double[][] at = new double[2][];
        for (int i = 0; i < 2; i++) {
            at[i] = launch(pings[i]);
            OUT.add(String.format(Locale.ROOT, "| %.0f ms | %.0f | %.1f | %.1f | %.3f | %.0f |", pings[i], at[i][4], at[i][0], at[i][1], at[i][2], at[i][3]));
            assertTrue(at[i][0] >= -1e-6, "never before lights out on the race clock, ping " + pings[i] + ": " + at[i][0]);
            assertTrue(at[i][0] <= 3 * STEP_MS + 1e-6, "released at its stamped step (or the clutch's next two), ping " + pings[i] + ": " + at[i][0]);
            assertTrue(at[i][2] < 0.02, "no creep on the grid: " + at[i][2]);
            assertEquals(0, at[i][3], "nobody corrected, ping " + pings[i]);
        }
        OUT.add("");
        OUT.add(String.format(Locale.ROOT, "Difference ping 250 − ping 20: race clock %.1f ms, true %.1f ms (was 133 ms with the unstamped release).",
                at[1][0] - at[0][0], at[1][1] - at[0][1]));
        System.out.println(String.join("\n", OUT));
        assertTrue(Math.abs(at[1][0] - at[0][0]) <= 2 * STEP_MS + 1e-6, "the same instant on the race clock at both pings");
    }
}
