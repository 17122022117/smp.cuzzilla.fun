package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.RaceHold;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * The race start on the simulated network (polish RaceMods: hold on the grid, one release at GO): the driver floors it
 * from before the lights, the server releases at GO. Prints the effective launch (when the driver's car really starts
 * moving, after GO) at ping 20 and 250: the difference is the named limit in docs/RACING-PLAN.md § Named limit: the
 * launch step (fixed by the step-stamped S_MODS, N6). Neither driver is corrected; the held car never creeps.
 */
class RaceLaunchTest {
    private static final List<String> OUT = new ArrayList<>();
    static final double HOLD_AT = 0.7, GO = 8.0;          // held before anyone presses anything (as on the grid)

    @AfterAll static void write() throws IOException {
        Path p = Rig.report("race-launch");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    private static void mods(Rig rig, boolean held) {
        PhysCar sim = (PhysCar) rig.server.car(1).sim;
        rig.server.setMods(1, PhysCar.modsBlob(RaceHold.mods(sim.state(), held, 1, 1), false, 0), rig.ms());
    }

    /** Seconds after GO when the driver's own simulated car (the truth) first moved 1 cm past where it stood. */
    private static double launch(double rtt, double[] creep, int[] corrections) {
        Rig rig = new Rig(41, new Bench.World());
        Rig.Client d = rig.client(1, rtt, 0.3, 0), w = rig.client(2, rtt, 0.3, 0);
        d.script = t -> t < 0.9 ? 0 : CarInput.pack(1, 0, 0, 0);       // engine started, then floored all through
        rig.car(1, 0, 0, 0);
        d.start();
        w.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.watch(2, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        rig.net.at(HOLD_AT, () -> mods(rig, true));
        rig.net.at(GO, () -> mods(rig, false));
        rig.net.run(GO + 4);
        double z0 = Double.NaN, moved = Double.NaN, lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (Rig.Frame x : d.body) {
            if (x.t >= HOLD_AT + rtt / 1000 + 1 && x.t < GO) {
                if (Double.isNaN(z0)) z0 = x.z;
                lo = Math.min(lo, x.z);
                hi = Math.max(hi, x.z);
            }
            if (x.t >= GO && !Double.isNaN(z0) && Double.isNaN(moved) && x.z > z0 + 0.01) moved = x.t - GO;
        }
        creep[0] = hi - lo;
        corrections[0] = d.corrections;
        return moved;
    }

    @Test void theLaunchAfterGoAtPing20And250() {
        OUT.add("### Race start: held from the grid, released at GO (one S_MODS to every held car on the same server step)");
        OUT.add("");
        OUT.add("| ping | effective launch after GO (ms) | in car steps (120 Hz) | creep while held (blocks) | corrections |");
        OUT.add("|---|---|---|---|---|");
        double[] at = new double[2];
        double[] pings = {20, 250};
        for (int i = 0; i < 2; i++) {
            double[] creep = new double[1];
            int[] corr = new int[1];
            at[i] = launch(pings[i], creep, corr);
            OUT.add(String.format(Locale.ROOT, "| %.0f ms | %.0f | %d | %.3f | %d |", pings[i], at[i] * 1000, Math.round(at[i] * Net.STEP_HZ),
                    creep[0], corr[0]));
            assertTrue(!Double.isNaN(at[i]), "it launched, ping " + pings[i]);
            assertTrue(creep[0] < 0.02, "no creep on the grid: " + creep[0]);
            assertEquals(0, corr[0], "nobody corrected, ping " + pings[i]);
            assertTrue(at[i] < pings[i] / 2000 + 0.1, "launch at about the one-way latency: " + at[i] + " s, ping " + pings[i]);
        }
        OUT.add("");
        OUT.add(String.format(Locale.ROOT, "Difference (the named limit): %.0f ms = %d car steps.", (at[1] - at[0]) * 1000,
                Math.round((at[1] - at[0]) * Net.STEP_HZ)));
        System.out.println(String.join("\n", OUT));
        assertTrue(at[0] <= at[1], "the lower ping leaves first (that is the limit, measured)");
    }
}
