package fun.cuzzilla.smp.cars.net;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The racing server's "reset to track" (docs/RACING-PLAN.md § Needs 3, polish CarNet.place): a car that is being driven
 * is put back on a reset pose through the server's existing teleport (a correction to the driver, a jump to everyone
 * else); no new wire message. What it has to cost: exactly one correction on the driver's screen, no rate hold (the
 * driver takes it and drives on), and the watchers see one jump: nothing is drawn in the gap between where the car was
 * and where it is put (no blend through the scenery).
 */
class NetSimPlaceTest {
    private static final List<String> OUT = new ArrayList<>();

    private static void out(String line) {
        synchronized (OUT) {
            OUT.add(line);
        }
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        Path p = Rig.report("cars-netsim-place");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    static final double RESET_AT = 7.013;

    /**
     * Flat out from 1 s, then on the brake from the reset on (so the car stays where it was put and the gap stays empty:
     * feet off, an automatic creeps forward at idle and would drive back into the gap by itself).
     */
    private static int runThenStop(double t) {
        return t < 1 ? 0 : t < RESET_AT ? CarInput.pack(1, 0, 0, 0) : CarInput.pack(0, 1, 0, 0);
    }

    /**
     * Frames drawn in the gap: from the first frame that moves the car backwards (the jump: a drawn car runs behind
     * the server's by its delay, so "before" is wherever it was still drawn going forwards), every frame further than
     * {@code margin} ahead of the reset pose. 0 = the first backwards frame already stands on the reset pose and the car
     * stays there: one jump, no blend through the scenery.
     */
    private static int inGap(List<Rig.Frame> fr, double from, double to, double resetZ, double wasZ, double margin) {
        int n = 0;
        boolean jumped = false;
        double last = Double.NaN;
        for (Rig.Frame x : fr) {
            if (x.t < from || x.t > to) continue;
            if (!jumped && !Double.isNaN(last) && x.z < last - 0.5) jumped = true;
            last = x.z;
            if (jumped && x.z > resetZ + margin && x.z < wasZ) n++;
        }
        return jumped ? n : -1;
    }

    /** The watcher's frames from the reset until it shows the car at the reset pose (for a failure's message). */
    private static String around(List<Rig.Frame> fr, double from, double resetZ, double wasZ) {
        StringBuilder b = new StringBuilder(f("reset z %.2f, was %.2f;", resetZ, wasZ));
        for (Rig.Frame x : fr) {
            if (x.t < from) continue;
            b.append(f(" t=%.3f z=%.2f blend=%.2f guess=%b;", x.t, x.z, x.blend, x.guess));
            if (Math.abs(x.z - resetZ) < 1.5 && x.t > from + 0.05) break;
        }
        return b.toString();
    }

    private static List<Rig.Frame> path(double... z) {
        List<Rig.Frame> l = new ArrayList<>();
        for (int i = 0; i < z.length; i++) {
            Rig.Frame f = new Rig.Frame();
            f.t = 7 + i / 60.0;
            f.z = z[i];
            l.add(f);
        }
        return l;
    }

    /** The gap count itself: a watcher's normal delay is not a blend; any frame drawn between the old line and the pose is. */
    @Test void theGapCountCatchesABlendButNotTheDisplayDelay() {
        // drawn behind the server (its delay: 111 while the server was at 114.5), then straight onto the pose
        assertEquals(0, inGap(path(111.1, 111.6, 112.0, 112.4, 0, 0, 0), 7, 8, 0, 114.5, 3));
        // a blend through the scenery: from 112.4 back to the pose over a few frames
        assertEquals(3, inGap(path(111.1, 112.0, 112.4, 84, 56, 28, 0, 0), 7, 8, 0, 114.5, 3));
        // one frame that lands short of the pose and then crawls on to it
        assertEquals(1, inGap(path(112.0, 112.4, 40, 0), 7, 8, 0, 114.5, 3));
        // drawn back on the old line after the jump (a stale snapshot)
        assertEquals(1, inGap(path(112.0, 112.4, 0, 113, 0), 7, 8, 0, 114.5, 3));
        // never jumped at all: -1, which the main test's assertEquals(0, ...) fails
        assertEquals(-1, inGap(path(111, 112, 113, 114), 7, 8, 0, 114.5, 3));
    }

    @Test void aPlacedCarCostsOneCorrectionNoRateHoldAndWatchersSeeOneJump() {
        out("### Reset to track (a driven car at speed put back on its start pose through teleport: CarNet.place)");
        out("");
        out("| ping | distance put back (blocks) | corrections on the driver's screen | server corrections | rate holds | driver frames in the gap | watcher frames in the gap | watcher shows it after ms |");
        out("|---|---|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = new Rig(31, new Bench.World());
            Rig.Client d = rig.client(1, rtt, 0.3, 0), w = rig.client(2, rtt, 0.3, 0);
            d.script = NetSimPlaceTest::runThenStop;
            rig.car(1, 0, 0, 0);
            d.start();
            w.start();
            CarView[] pose = new CarView[1];
            byte[][] poseExact = new byte[1][], sent = new byte[1][];
            double[] wasZ = new double[1];
            int[] before = new int[2];
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 1);
                rig.server.watch(2, 1);
                rig.server.setDriver(1, 1, rig.ms());
            });
            rig.net.at(0.9, () -> {                                              // at rest on the start: the reset pose
                pose[0] = rig.server.car(1).now.copy();
                poseExact[0] = rig.server.car(1).sim.save();
            });
            rig.net.at(RESET_AT, () -> {
                wasZ[0] = rig.server.car(1).now.pz;
                before[0] = rig.server.corrected;
                before[1] = rig.server.rateHolds;
                // what polish CarNet.place does: the pose's springs, wheels stopped, on its wheels, then teleport
                fun.cuzzilla.smp.cars.physics.CarState s = ((PhysCar) rig.server.car(1).sim).state();
                fun.cuzzilla.smp.cars.physics.CarState p = fun.cuzzilla.smp.cars.physics.CarState.decode(poseExact[0]);
                System.arraycopy(p.compression, 0, s.compression, 0, Math.min(s.compression.length, p.compression.length));
                java.util.Arrays.fill(s.spin, 0);
                s.offWheels = 0;
                CarView to = new CarView();
                to.px = pose[0].px;
                to.py = pose[0].py;
                to.pz = pose[0].pz;
                to.qx = pose[0].qx;
                to.qy = pose[0].qy;
                to.qz = pose[0].qz;
                to.qw = pose[0].qw;
                rig.server.teleport(1, to, rig.ms());
                sent[0] = rig.server.car(1).sim.save();                           // the state the correction carries
            });
            rig.net.run(RESET_AT + 5);
            double resetZ = pose[0].pz, gone = wasZ[0] - resetZ;
            int serverCorr = rig.server.corrected - before[0], holds = rig.server.rateHolds - before[1];
            int dGap = inGap(d.drawn.get(1), RESET_AT, RESET_AT + 5, resetZ, wasZ[0], 3);
            int wGap = inGap(w.drawn.get(1), RESET_AT, RESET_AT + 5, resetZ, wasZ[0], 3);
            double shown = Double.NaN;
            for (Rig.Frame x : w.drawn.get(1)) {
                if (x.t > RESET_AT && Math.abs(x.z - resetZ) < 1.5) {
                    shown = (x.t - RESET_AT) * 1000;
                    break;
                }
            }
            out(f("| %.0f ms | %.1f | %d | %d | %d | %d | %d | %.0f |", rtt, gone, d.corrections, serverCorr, holds, dGap, wGap, shown));
            assertTrue(gone > 60, "it was going: " + gone);
            assertEquals(1, d.corrections, "one correction on the driver's screen, ping " + rtt);
            assertTrue(java.util.Arrays.equals(sent[0], d.lastCorrectExact),
                    "the driver loads the server's placed state bit for bit (its replay starts from the same bits), ping " + rtt);
            assertEquals(1, serverCorr, "the teleport's own correction and nothing after it, ping " + rtt);
            assertEquals(0, holds, "no rate hold, ping " + rtt);
            assertEquals(0, wGap, "the watcher sees one jump, nothing drawn in between, ping " + rtt + ": " + around(w.drawn.get(1), RESET_AT, resetZ, wasZ[0]));
            assertEquals(0, dGap, "the driver's own picture jumps too, ping " + rtt);
            assertTrue(shown < rtt / 2 + 200, "the watcher shows it soon: " + shown + " ms, ping " + rtt);
            assertFalse(rig.server.car(1).awaitingAck(), "the driver took it");
            assertEquals(CarServer.DRIVEN, rig.server.car(1).mode, "still the driver's car");
            assertTrue(rig.server.car(1).now.pz < resetZ + 3, "where it was put (or backing off it: the brake held at a stop is reverse)");
        }
        out("");
    }
}
