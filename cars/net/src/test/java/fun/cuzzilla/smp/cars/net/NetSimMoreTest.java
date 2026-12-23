package fun.cuzzilla.smp.cars.net;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static fun.cuzzilla.smp.cars.net.Check.*;

/** The special cases on the simulated network: latency, corrections, crashes, handovers, cheats, cost. */
class NetSimMoreTest {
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
        Path p = Rig.report("cars-netsim-more");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    private static int straight(double t) {
        return t < 1 ? 0 : CarInput.pack(1, 0, 0, 0);
    }

    /** Flat out for a run-up, then feet off (the crash tests: what happens after the hit is the cars' own doing). */
    private static int runUp(double t) {
        return t < 1 || t > 3.8 ? 0 : CarInput.pack(1, 0, 0, 0);
    }

    /** One driver (player 1) in car 1 at the origin facing +z, one watcher (player 2). */
    private static Rig oneCar(double rtt, double loss, Bench.World world, long seed) {
        Rig rig = new Rig(seed, world);
        Rig.Client d = rig.client(1, rtt, 0.3, loss), w = rig.client(2, rtt, 0.3, loss);
        d.script = NetSimMoreTest::straight;
        rig.car(1, 0, 0, 0);
        d.start();
        w.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.watch(2, 1);
            rig.server.setDriver(1, 1, rig.ms());
        });
        return rig;
    }

    /** The worst frame-to-frame velocity change of a drawn path in a time window, m/s. */
    private static double worstDv(List<Rig.Frame> fr, double from, double to) {
        double worst = 0;
        for (int i = 2; i < fr.size(); i++) {
            Rig.Frame a = fr.get(i - 2), b = fr.get(i - 1), c = fr.get(i);
            if (a.t < from || c.t > to || c.t - b.t > 0.05 || b.t - a.t > 0.05) {
                continue;
            }
            double ax = (c.x - b.x) / (c.t - b.t) - (b.x - a.x) / (b.t - a.t), az = (c.z - b.z) / (c.t - b.t) - (b.z - a.z) / (b.t - a.t);
            worst = Math.max(worst, Math.hypot(ax, az));
        }
        return worst;
    }

    /** The last time in [from, to] a drawn path's blend offset was above eps. */
    private static double lastBlend(List<Rig.Frame> fr, double from, double to, double eps) {
        double last = from;
        for (Rig.Frame x : fr) {
            if (x.t >= from && x.t <= to && x.blend > eps) {
                last = x.t;
            }
        }
        return last;
    }

    // ------------------------------------------------------------------ input latency

    @Test void aKeyPressShowsWithinAFramePlusOneStep() {
        out("### Input latency (key press to the first frame that draws its effect)");
        out("");
        out("| frame rate | worst ms | mean ms | bound: one frame + one 120 Hz step |");
        out("|---|---|---|---|");
        Random r = new Random(7);
        for (double fps : new double[] {30, 60, 144}) {
            double worst = 0, sum = 0;
            int n = 200;
            for (int i = 0; i < n; i++) {
                double press = 1 + r.nextDouble();
                PhysCar sim = Bench.car(new Bench.World(), 0, 0, 0), idle = Bench.car(new Bench.World(), 0, 0, 0);
                sim.engine(true);
                idle.engine(true);
                Predictor p = new Predictor(1, 0, sim, PhysCar.netSpec(sim.spec()), 0, 0, sim.save());
                Predictor q = new Predictor(1, 0, idle, PhysCar.netSpec(sim.spec()), 0, 0, idle.save());   // the same car, pedal never pressed
                CarView v = new CarView(), u = new CarView();
                double seen = -1, phase = r.nextDouble() / fps;
                for (double t = phase; t < 3 && seen < 0; t += 1 / fps) {
                    p.advance(t, t >= press ? CarInput.pack(1, 0, 0, 0) : 0);
                    q.advance(t, 0);
                    p.view(v);
                    q.view(u);
                    if (v.rpm != u.rpm || v.pz != u.pz || v.vz != u.vz) {    // the picture (and the engine's sound) changed
                        seen = t;
                    }
                }
                assertTrue(seen >= press);
                worst = Math.max(worst, seen - press);
                sum += seen - press;
            }
            double bound = 1 / fps + Net.STEP;
            out(f("| %.0f fps | %.1f | %.1f | %.1f |", fps, worst * 1000, sum / n * 1000, bound * 1000));
            assertTrue(worst <= bound + 1e-9, fps + " fps: " + worst);
        }
        out("");
    }

    // ------------------------------------------------------------------ a forced correction

    @Test void aOneBlockCorrectionIsBlendedNotSnapped() {
        out("### A forced 1-block correction (the server shoves a car sideways at ~25 m/s)");
        out("");
        out("| ping | corrections | driver: offset at start | worst offset change per frame (60 fps) | gone after ms | driver's worst frame Δv (m/s) | watcher's worst frame Δv (m/s) |");
        out("|---|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new Bench.World(), 11);
            rig.net.at(6.013, () -> {
                CarView to = rig.server.car(1).now.copy();
                to.px += 1;
                rig.server.nudge(1, to, rig.ms());
            });
            rig.net.run(9);
            Rig.Client d = rig.clients.get(1L), w = rig.clients.get(2L);
            List<Rig.Frame> fr = d.drawn.get(1);
            double start = d.firstCorrectionAt, first = 0, step = 0, prev = -1;
            for (Rig.Frame x : fr) {
                if (x.t >= start - 1e-9 && x.t < start + 1) {
                    if (prev < 0) {
                        first = x.blend;
                    } else {
                        step = Math.max(step, Math.abs(x.blend - prev));
                    }
                    prev = x.blend;
                }
            }
            double gone = lastBlend(fr, start, start + 2, 0.005) - start + 1 / 60.0;
            double dDv = worstDv(fr, start - 0.2, start + 1), wDv = worstDv(w.drawn.get(1), start - 0.2, start + 1.5);
            out(f("| %.0f ms | %d | %.2f | %.3f | %.0f | %.2f | %.2f |", rtt, d.corrections, first, step, gone * 1000, dDv, wDv));
            assertEquals(1, d.corrections, "one correction, answered once");
            assertEquals(1.0, first, 0.15, "the drawn car has not moved when the body snaps");
            assertTrue(step < 0.1, "offset change per frame " + step);
            assertTrue(gone < 0.3, "gone after " + gone);
            assertTrue(dDv < 1.5, "driver frame Δv " + dDv);    // a block in 0.28 s cannot be gentler than 6/0.28² m/s²
            assertTrue(wDv < 1.5, "watcher frame Δv " + wDv);
            assertFalse(rig.server.car(1).awaitingAck(), "the driver took the correction and drives on");
            assertEquals(CarServer.DRIVEN, rig.server.car(1).mode);
        }
        out("");
    }

    // ------------------------------------------------------------------ server-owned values that change every tick

    /** The chunk-ahead governor: the top speed eases down and up again, a new S_MODS every tick, on bad links too. */
    @Test void aRampOfTheTopSpeedNeverCorrectsAnHonestDriver() {
        out("### The chunk-ahead governor ramps the top speed (a new S_MODS every tick for a second, down and up, four times)");
        out("");
        out("| ping, loss | corrections | mods sent | fastest / slowest while held (m/s) | versions still waiting at the end |");
        out("|---|---|---|---|---|");
        for (double[] c : new double[][] {{60, 0}, {250, 0}, {120, 0.05}, {250, 0.05}}) {
            Rig rig = oneCar(c[0], c[1], new Bench.World(), 21);
            rig.clients.get(1L).script = t -> CarInput.pack(1, 0, 0, 0);
            double[] scale = {1};
            int[] sent = {0};
            double[] v = {0, 99};
            for (int k = 0; k < 20 * 16; k++) {
                double t = 6 + k * 0.05;
                boolean down = (int) (k / 40) % 2 == 0;
                rig.net.at(t, () -> {
                    double low = 12.0 / 27, was = scale[0];
                    scale[0] = down ? Math.max(low, was - (1 - low) * 0.05) : Math.min(1, was + (1 - low) * 0.05);
                    if (scale[0] != was) {
                        fun.cuzzilla.smp.cars.physics.CarModifiers m = fun.cuzzilla.smp.cars.physics.CarModifiers.of(((PhysCar) rig.server.car(1).sim).state());
                        m.topSpeedScale = scale[0];
                        rig.server.setMods(1, PhysCar.modsBlob(m, false, 0), rig.ms());
                        sent[0]++;
                    }
                    double s = rig.server.car(1).now.speed();
                    v[0] = Math.max(v[0], s);
                    v[1] = Math.min(v[1], s);
                });
            }
            Rig.Client d = rig.clients.get(1L);
            double[] at22 = {0};
            rig.net.at(22, () -> at22[0] = d.sim.state().fuel);
            rig.net.run(24);
            out(f("| %.0f ms, %.0f %% | %d | %d | %.1f / %.1f | %d |", c[0], c[1] * 100, d.corrections, sent[0], v[0], v[1], rig.server.modsWaiting(1)));
            assertTrue(sent[0] > 100, "a ramp: " + sent[0]);
            assertEquals(0, d.corrections, "ping " + c[0] + " loss " + c[1]);
            double tank = ((PhysCar) rig.server.car(1).sim).state().fuel;
            // (the server's car is at the driver's last report: on a link that just lost a packet that is up to a
            // second behind the driver's own, and the tank is compared less what the engine burns in that time)
            double behind = Math.max(0, d.pred.state().seq - rig.server.car(1).now.seq) * Net.STEP, burn = (at22[0] - d.sim.state().fuel) / 2;
            assertEquals(d.sim.state().fuel, tank, 0.01 + 1.5 * behind * burn, "the same fuel on both sides, burnt during the ramps too");
            assertEquals(0, rig.server.modsWaiting(1), "every version was taken");
            assertTrue(v[1] < v[0] - 2, "it did hold the car back: " + v[0] + " / " + v[1]);
        }
        out("");
    }

    /** Values written while the server waits for the driver to take a correction must reach both sides all the same. */
    @Test void aValueWrittenDuringACorrectionIsNotLost() {
        for (double rtt : new double[] {60, 250}) {
            Rig rig = oneCar(rtt, 0, new Bench.World(), 9);
            rig.net.at(5, () -> {
                CarView to = rig.server.car(1).now.copy();
                to.px += 0.5;
                rig.server.nudge(1, to, rig.ms());
            });
            rig.net.at(5.02, () -> {
                assertTrue(rig.server.car(1).awaitingAck());
                fun.cuzzilla.smp.cars.physics.CarModifiers m = fun.cuzzilla.smp.cars.physics.CarModifiers.of(((PhysCar) rig.server.car(1).sim).state());
                m.topSpeedScale = 0.5;
                m.fuel = 3;
                rig.server.setMods(1, PhysCar.modsBlob(m, true, 0), rig.ms());
            });
            rig.net.run(12);
            fun.cuzzilla.smp.cars.physics.CarState server = ((PhysCar) rig.server.car(1).sim).state(), client = rig.clients.get(1L).sim.state();
            assertEquals(0.5, server.topSpeedScale, 0, "ping " + rtt);
            assertEquals(0.5, client.topSpeedScale, 0, "ping " + rtt);
            assertTrue(server.fuel < 3 && server.fuel > 2.5, "refuelled once: " + server.fuel);
            assertEquals(client.fuel, server.fuel, 0.01);
            assertEquals(1, rig.clients.get(1L).corrections, "only the nudge, ping " + rtt);
            assertEquals(0, rig.server.modsWaiting(1));
        }
    }

    // ------------------------------------------------------------------ the world changes under the car

    @Test void aBlockPlacedInFrontOfAMovingCar() {
        out("### A wall appears in front of a car at ~27 m/s (the server knows first; the client learns ping/2 + 50 ms later)");
        out("");
        out("| ping | wall ahead (blocks) | corrections | biggest (blocks) | blend gone after ms | the driver's own picture |");
        out("|---|---|---|---|---|---|");
        for (double rtt : new double[] {60, 120, 250}) {
            for (double ahead : new double[] {3, 6, 40}) {
                Rig rig = oneCar(rtt, 0, new Bench.World(), 5);
                Rig.Client d = rig.clients.get(1L);
                double[] hitAt = {0};
                rig.net.at(7.0, () -> {
                    double z = Math.ceil(rig.server.car(1).now.pz + ahead + Bench.NOSE);
                    rig.serverWorld.wall(-50, z, 50, z + 3);
                    rig.net.at(7.0 + rtt / 2000 + 0.05, () -> d.world.wall(-50, z, 50, z + 3));
                    hitAt[0] = z;
                });
                rig.net.run(11);
                List<Rig.Frame> fr = d.drawn.get(1);
                double start = d.firstCorrectionAt < 0 ? 7 : d.firstCorrectionAt;
                double gone = d.corrections == 0 ? 0 : lastBlend(fr, start, 11, 0.005) - start + 1 / 60.0;
                // the crash itself is a real, instant stop; what must not happen is the drawn car going THROUGH the wall
                double deepest = 0;
                for (Rig.Frame x : fr) {
                    deepest = Math.max(deepest, x.z - (hitAt[0] - Bench.NOSE));
                }
                out(f("| %.0f ms | %.0f | %d | %.2f | %.0f | drawn at most %.2f past the wall face |", rtt, ahead, d.corrections,
                        d.pred.biggestCorrection, gone * 1000, deepest));
                assertTrue(d.corrections <= 2, "corrections " + d.corrections);
                // a blend lasts 0.28 s for a block and 0.05 s more per further block, 0.7 s at most (Blend)
                double size = d.pred.biggestCorrection;
                assertTrue(gone < Math.min(0.7, 0.28 + 0.05 * Math.max(0, size - 1)) + 0.07, "gone " + gone + " for " + size + " blocks");
                if (ahead >= 40) {
                    assertEquals(0, d.corrections, "the client knew in time");
                }
                assertEquals(CarServer.DRIVEN, rig.server.car(1).mode);
                assertFalse(rig.server.car(1).awaitingAck());
                assertTrue(rig.server.car(1).now.pz <= hitAt[0] - Bench.NOSE + 0.05, "the server's car never entered the wall");
            }
        }
        out("");
    }

    // ------------------------------------------------------------------ car against car

    @Test void ramACarNobodyDrives() {
        out("### Crash: a driven car rear-ends a parked one at ~19 m/s (one simulation in the hitter's client, see \"Pushing\")");
        out("");
        out("| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | parked car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |");
        out("|---|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new Bench.World(), 3);
            rig.clients.get(1L).script = NetSimMoreTest::runUp;
            rig.car(2, 0, 45, 0);
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 2);
                rig.server.watch(2, 2);
            });
            rig.net.run(9);
            crashRow(rig, rtt, 1, 2);
        }
        out("");
    }

    @Test void ramACarSomeoneElseDrives() {
        out("### Crash: a driven car rear-ends another driver's standing car at ~19 m/s, its driver on the brake (one simulation on the server, see \"Two driven cars meeting\")");
        out("");
        out("| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | other car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |");
        out("|---|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new Bench.World(), 3);
            rig.clients.get(1L).script = NetSimMoreTest::runUp;
            rig.clients.get(2L).script = t -> CarInput.pack(0, 0.05, 0, 0);   // (not idle: this is the judged case)
            rig.car(2, 0, 45, 0);
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 2);
                rig.server.watch(2, 2);
                rig.server.setDriver(2, 2, rig.ms());
            });
            rig.net.run(9);
            crashRow(rig, rtt, 1, 2);
        }
        out("");
    }

    private static void crashRow(Rig rig, double rtt, int hitter, int other) {
        assertFalse(rig.crashes.isEmpty(), "the server saw the crash");
        assertTrue(rig.server.tows + rig.server.jointsBegun > 0, "and it happened in one simulation (the hitter's for a parked car, the server's for a driven one)");
        double at = rig.crashes.get(0)[0];
        List<Rig.Frame> ha = rig.authority.get(hitter), oa = rig.authority.get(other);
        double[] before = Rig.at(ha, at - 0.15), after = Rig.at(ha, at + 0.25), oAfter = Rig.at(oa, at + 0.25);
        double vBefore = Math.hypot(before[3], before[4]), vAfter = Math.hypot(after[3], after[4]), vOther = 0;
        for (Rig.Frame x : oa) {                         // the fastest the other car got in the 0.7 s after the hit
            if (x.t >= at && x.t <= at + 0.7) {
                vOther = Math.max(vOther, Math.hypot(x.vx, x.vz));
            }
        }
        // settled: no blend left anywhere, on any client, for either car. The hitter rolls on into the other car, whose
        // brakes hold it, so there may be more hits than one: the time counts from the last
        double last = rig.crashes.get(rig.crashes.size() - 1)[0];
        double settled = last;
        for (Rig.Client c : rig.clients.values()) {
            for (java.util.Map.Entry<Integer, List<Rig.Frame>> e : c.drawn.entrySet()) {
                double l = lastBlend(e.getValue(), at - 0.5, at + 5, 0.05);
                if (System.getenv("CARS_DEBUG") != null) {
                    System.out.println("crash at " + at + ": player " + c.id + " car " + e.getKey() + " blend until " + l + " corrections " + c.corrections);
                }
                settled = Math.max(settled, l);
            }
        }
        CarServer.Car a = rig.server.car(hitter), b = rig.server.car(other);
        Collide.Contact c = new Collide.Contact();
        double overlap = Collide.overlap(a.now, a.spec, b.now, b.spec, c) ? c.depth : 0;
        out(f("| %.0f ms | %d | %d | %.1f / %.1f | %.1f | %.0f | %.2f |", rtt, rig.crashes.size(), rig.server.crashCorrections, vAfter, vBefore, vOther,
                (settled - last) * 1000, overlap));
        assertTrue(vBefore > 10, "it was a real crash: " + vBefore);
        assertTrue(vAfter < vBefore * 0.85, "the hitter lost speed: " + vAfter);
        assertTrue(vOther > vBefore * 0.25, "the other car was sent rolling: " + vOther);
        assertTrue(vAfter + vOther < vBefore * 1.15, "no momentum from nowhere");
        assertTrue(settled - last < 1.0 + rtt / 1000, "settled after " + (settled - last));
        assertTrue(overlap < 0.1, "not left inside each other: " + overlap);
        assertTrue(rig.server.crashCorrections <= 2);
        for (Rig.Client cl : rig.clients.values()) {
            assertTrue(cl.corrections <= 3, "player " + cl.id + " corrected " + cl.corrections + "×");
        }
        assertFalse(a.awaitingAck() || b.awaitingAck());
    }

    // ------------------------------------------------------------------ handover

    @Test void gettingOutOfAndIntoARollingCarIsSeamless() {
        out("### Handover: the driver gets out at ~25 m/s (the server rolls the car on), someone else gets in while it still rolls");
        out("");
        out("| ping | first driver's worst frame Δv (m/s) | second driver's | a third watcher's | corrections |");
        out("|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new Bench.World(), 9);
            Rig.Client third = rig.client(3, rtt, 0.3, 0);
            third.start();
            rig.clients.get(2L).script = t -> CarInput.pack(0.5, 0, 0, 0);
            rig.net.at(0.6, () -> rig.server.watch(3, 1));
            rig.net.at(6.0, () -> rig.server.setDriver(1, 0, rig.ms()));
            rig.net.at(7.0, () -> rig.server.setDriver(1, 2, rig.ms()));
            rig.net.run(10);
            double a = worstDv(rig.clients.get(1L).drawn.get(1), 5.5, 9.5), b = worstDv(rig.clients.get(2L).drawn.get(1), 5.5, 9.5),
                    c = worstDv(third.drawn.get(1), 5.5, 9.5);
            int corr = rig.server.corrected;
            if (System.getenv("CARS_DEBUG3") != null && rtt == 250) {
                Rig.Frame p = null;
                for (Rig.Frame x : rig.clients.get(1L).drawn.get(1)) {
                    if (x.t > 5.9 && x.t < 7.6 && p != null) {
                        System.out.println(f("%.3f z %.3f v %.2f blend %.3f %s", x.t, x.z, (x.z - p.z) / (x.t - p.t), x.blend, x.guess ? "guess" : ""));
                    }
                    p = x;
                }
            }
            out(f("| %.0f ms | %.2f | %.2f | %.2f | %d |", rtt, a, b, c, corr));
            assertTrue(rig.server.car(1).now.speed() > 3, "still rolling under the second driver");
            assertEquals(2L, rig.server.car(1).driver);
            assertEquals(CarServer.DRIVEN, rig.server.car(1).mode);
            assertEquals(0, corr, "a handover is not a correction");
            assertTrue(a < 1.5 && b < 1.5 && c < 1.5, "no visible kink: " + a + " " + b + " " + c);   // as gentle as a 1-block blend
        }
        out("");
    }

    /**
     * A new driver's line is a round trip behind the line the server stood in with until its first report (its clock
     * starts when S_DRIVE reaches it). A watcher that waits on the stand-in line for the driver's to come up to it
     * (RemoteCar.snap, the rule for a stall's burst) waits for a line that never comes: on the screen of the driver who
     * got out the car eased to a stop for 0.4 s and started again, 1.97 / 2.63 / 2.55 m/s in a frame at ping 250 on
     * draws 2, 3 and 5 (bar 1.5; 1.13 / 1.35 / 1.41 with the wait bounded by what the stand-in line still has to draw).
     * This is draw 3's network, on draw 0.
     */
    @Test void aNewDriversLineIsNotWaitedFor() {
        Rig rig = oneCar(250, 0, new Bench.World(), 9 + 3 * 1000003L);
        Rig.Client third = rig.client(3, 250, 0.3, 0);
        third.start();
        rig.clients.get(2L).script = t -> CarInput.pack(0.5, 0, 0, 0);
        rig.net.at(0.6, () -> rig.server.watch(3, 1));
        rig.net.at(6.0, () -> rig.server.setDriver(1, 0, rig.ms()));
        rig.net.at(7.0, () -> rig.server.setDriver(1, 2, rig.ms()));
        rig.net.run(10);
        List<Rig.Frame> seen = rig.clients.get(1L).drawn.get(1);
        double a = worstDv(seen, 5.5, 9.5);
        System.out.println(f("NEWDRIVER the first driver's screen: worst frame Δv %.3f", a));
        assertEquals(0, rig.server.corrected);
        assertTrue(a < 1.5, "no visible kink on the first driver's screen: " + a);
    }

    // ------------------------------------------------------------------ cheats (the client lockdown is UX only)

    /** How far the server's car got along +z by the end. */
    private static double reach(Rig rig) {
        return rig.server.car(1).now.pz;
    }

    @Test void aModifiedClientGainsNothing() {
        out("### A modified client (the server's car is what everyone else sees and what counts)");
        out("");
        out("| cheat | honest reach in 8 s (blocks) | server's car with the cheat | fastest the server's car went (m/s) | corrections sent |");
        out("|---|---|---|---|---|");
        Rig honest = oneCar(60, 0, new Bench.World(), 1);
        honest.net.run(9);
        double fair = reach(honest);
        assertEquals(0, honest.server.corrected);

        for (boolean obeys : new boolean[] {true, false}) {
            Rig rig = oneCar(60, 0, new Bench.World(), 1);
            rig.clients.get(1L).cheatPower = 2.5;
            rig.clients.get(1L).modified = !obeys;
            rig.net.run(9);
            // The server's car is driven by the reported pedals, like the honest one. While a correction is open the
            // server steps it up to now instead of up to the last report, so at a given moment it stands up to a
            // report's age further on: never ahead of where the honest driver's own screen has the honest car.
            java.util.List<Rig.Frame> own = honest.clients.get(1L).body;
            double ownAt = own.get(own.size() - 1).z;
            cheatRow(rig, "engine ×2.5" + (obeys ? "" : ", ignores corrections"), fair, ownAt + 0.25);
        }
        {   // the same over a minute: what the cheat is ahead by does not grow with time
            Rig fairLong = oneCar(60, 0, new Bench.World(), 1), rig = oneCar(60, 0, new Bench.World(), 1);
            rig.clients.get(1L).cheatPower = 2.5;
            fairLong.net.run(61);
            rig.net.run(61);
            java.util.List<Rig.Frame> own = fairLong.clients.get(1L).body;
            cheatRow(rig, "engine ×2.5, for 60 s (honest: " + f("%.0f", reach(fairLong)) + ")", fair, own.get(own.size() - 1).z + 0.25);
        }
        {
            Rig rig = oneCar(60, 0, new Bench.World(), 1);
            rig.clients.get(1L).timeScale = 1.5;
            rig.net.run(9);
            cheatRow(rig, "car clock ×1.5", fair, fair * 1.06 + 2);
            assertTrue(rig.server.correctedWhy[Net.WHY_RATE] > 0);
        }
        {
            Rig rig = oneCar(60, 0, new Bench.World(), 1);
            rig.serverWorld.wall(-50, 30, 50, 33);        // the client's copy of the world was made before: no wall there
            rig.clients.get(1L).modified = true;
            rig.net.run(9);
            cheatRow(rig, "drives through a wall at z = 30", fair, 30 - Bench.NOSE + 0.05);
        }
        {
            Rig rig = oneCar(60, 0, new Bench.World(), 1);
            rig.clients.get(1L).modified = true;          // ignores the modifiers too: "still has fuel"
            rig.net.at(3.0, () -> rig.server.setMods(1, Bench.emptyTank(rig.sims.get(1)), rig.ms()));
            Rig coast = oneCar(60, 0, new Bench.World(), 1);
            coast.net.at(3.0, () -> coast.server.setMods(1, Bench.emptyTank(coast.sims.get(1)), coast.ms()));
            coast.net.run(9);
            assertEquals(0, coast.server.corrected, "running dry is not a correction for an honest client");
            rig.net.run(9);
            cheatRow(rig, "drives on with an empty tank (honest: rolls out at " + f("%.0f", reach(coast)) + ")", fair, reach(coast) + 18);   // at most modsGraceMs (0.85 s) of driving more, at ~20 m/s
        }
        out("");
    }

    /** Two governor ramps (down to 12, two seconds there, up again) at 6 and 14 s, or the tank emptied at 6 s. */
    private static Rig lateLink(double fakeLate, boolean tank) {
        return lateLink(fakeLate, tank, 0);
    }

    /** {@code grace}: the server's bad news (the empty tank, each ramp down) comes this much later (the honest reference). */
    private static Rig lateLink(double fakeLate, boolean tank, double grace) {
        return lateLink(fakeLate, tank, grace, 0, false);
    }

    /**
     * {@code slow}: an honest client whose reports really take this much longer (the link the cheat claims to have).
     * {@code always}: a cheat that keeps the old values and whose reports are this late from the start, for good.
     */
    private static Rig lateLink(double fakeLate, boolean tank, double grace, double slow, boolean always) {
        Rig rig = oneCar(60, 0, new Bench.World(), 1);
        rig.clients.get(1L).fakeLate = fakeLate;
        rig.clients.get(1L).up.oneWay += slow;
        rig.clients.get(1L).modified = always;
        if (tank) {
            rig.net.at(6 + grace, () -> rig.server.setMods(1, Bench.emptyTank((PhysCar) rig.server.car(1).sim), rig.ms()));
        } else {
            for (double at : new double[] {6, 14}) {
                for (int k = 1; k <= 20; k++) {
                    double low = 12.0 / 27, f = k / 20.0;
                    rig.net.at(at + grace + k * 0.05, () -> scale(rig, 1 - (1 - low) * f));
                    rig.net.at(at + 3 + k * 0.05, () -> scale(rig, low + (1 - low) * f));
                }
            }
        }
        rig.net.run(24);
        return rig;
    }

    private static void scale(Rig rig, double topSpeed) {
        fun.cuzzilla.smp.cars.physics.CarModifiers m = fun.cuzzilla.smp.cars.physics.CarModifiers.of(((PhysCar) rig.server.car(1).sim).state());
        m.topSpeedScale = topSpeed;
        rig.server.setMods(1, PhysCar.modsBlob(m, false, 0), rig.ms());
    }

    @Test void aFakedSlowLinkKeepsOldValuesOnlyBriefly() {
        out("### A modified client that never takes the server's new values and holds its reports back after each (a faked slow link), ping 60");
        out("");
        out("| faked delay | further than an honest driver per governor ramp (blocks) | further with an emptied tank (blocks) | corrections: ramps / tank |");
        out("|---|---|---|---|");
        double ramp = reach(lateLink(0, false)), tank = reach(lateLink(0, true));
        // What the trick can be worth: the server takes its own values for granted after the grace (0.85 s) whatever
        // the client says, so the most is what an honest driver gets when the same news comes a grace (and a tick)
        // later. In blocks that is the car's own matter: 12 for the sedan with an emptied tank, 33 for a 2-tonne car
        // that rolls on for longer on the speed it gained (measured on the real pack cars).
        double graceS = 0.85 + 0.1;
        double rampWorth = (reach(lateLink(0, false, graceS)) - ramp) / 2, tankWorth = reach(lateLink(0, true, graceS)) - tank;
        System.out.println(f("FAKE | the grace is worth per ramp %.2f, with an emptied tank %.2f |", rampWorth, tankWorth));
        for (double late : new double[] {0.001, 0.25, 0.45, 1, 2}) {
            Rig a = lateLink(late, false), b = lateLink(late, true);
            double perRamp = (reach(a) - ramp) / 2, withTank = reach(b) - tank;
            out(f("| %.2f s | %.1f | %.1f | %d / %d |", late, perRamp, withTank, a.server.corrected, b.server.corrected));
            // Measured beside it (2026-12-23): an honest client whose reports really are that late. It is NOT a
            // usable reference: it does worse than the cheat (0.45 s late: 5 to 7 blocks behind per ramp; 1 s late:
            // 140 behind), so "the fake gains nothing over an honest link that late" fails by the honest run's loss.
            double honestRamp = (reach(lateLink(0, false, 0, late, false)) - ramp) / 2, honestTank = reach(lateLink(0, true, 0, late, false)) - tank;
            System.out.println(f("FAKE | %.2f | fake per ramp %.2f, honest link that late %.2f | tank: fake %.2f, honest %.2f |", late, perRamp, honestRamp, withTank, honestTank));
            assertTrue(perRamp <= rampWorth + 1, "per ramp " + perRamp + ", the grace is worth " + rampWorth);
            assertTrue(withTank <= tankWorth + 1, "emptied tank " + withTank + ", the grace is worth " + tankWorth);
            if (RealPack.MODEL == null) {                    // (the sedan's own numbers, as before)
                assertTrue(perRamp <= 1, "per ramp " + perRamp);
                assertTrue(withTank <= 12, "emptied tank " + withTank);
            }
            assertTrue(a.server.corrected > 0 && b.server.corrected > 0);
        }
        // A cheat that is late for good (keeps the old values, every report this late from the start)
        for (double late : new double[] {0.45, 1}) {
            double perRamp = (reach(lateLink(0, false, 0, late, true)) - ramp) / 2, honest = (reach(lateLink(0, false, 0, late, false)) - ramp) / 2;
            System.out.println(f("FAKE | always %.2f | per ramp %.2f, honest link that late %.2f |", late, perRamp, honest));
            assertTrue(perRamp <= 1, "late for good by " + late + " s gains nothing: per ramp " + perRamp);
        }
        out("");
    }

    /**
     * What delaying bad news is worth over a minute (supervisor, 2026-12-23). Eighty seconds of honest driving, then a
     * governor ramp every 8 s for a minute (down to 12 m/s over a second, two seconds there, up again): seven ramps.
     * Against an honest driver on the same link (ping 60) with the same draws:
     * the cheat of the table above over the minute (never takes new values, holds its reports back after each);
     * a cheat that takes every lower limit as late as the grace lets it and every higher one at once;
     * the same with a claimed lateness: it runs its car clock a second ahead for half a second before the ramps
     * (the clock rule lets a client that was never late do that once in 75 s) so that every report after looks a
     * second late, and takes every lower limit that much later still.
     */
    @Test void delayingBadNewsOverAMinute() {
        out("### A modified client that takes bad news late, over a minute of seven governor ramps (ping 60; blocks ahead of an honest driver after the minute)");
        out("");
        out("| the cheat | ahead after the minute (blocks) | per ramp | corrections |");
        out("|---|---|---|---|");
        Rig honestRig = minute(0, 0, 0);
        double honest = reach(honestRig);
        List<Rig.Frame> honestBody = honestRig.clients.get(1L).body;
        String[] names = {"never takes new values, holds its reports back 0.45 s after each (the row above)", "takes each lower limit 0.75 s late, each higher one at once",
                "the same and a claimed lateness: clock 1 s ahead for half a second at 82 s, each lower limit 1.70 s late at first, less as the claim wears off",
                "claimed lateness toggled every 4 s (clock 0.12 s ahead for half a second, as often as the clock rule allows), each lower limit 0.85 s late"};
        for (int k = 0; k < 4; k++) {
            Rig rig = minute(k == 0 ? 0.45 : 0, k == 0 ? 0 : k == 1 ? 0.75 : k == 2 ? 1.7 : 0.85, k < 2 ? 0 : k);
            double ahead = reach(rig) - honest;
            out(f("| %s | %.1f | %.1f | %d |", names[k], ahead, ahead / 7, rig.server.corrected));
            System.out.println(f("MINUTE | %d | ahead %.2f | corrections %d rate %d |", k, ahead, rig.server.corrected, rig.server.correctedWhy[Net.WHY_RATE]));
            // INTERIM, NOT THE RULED BAR (docs/CARS-PLAN.md § Netcode, Open, "Bad news taken late"): the target is
            // MINUTE_AHEAD, one block a minute, and these rows miss it by what the grace is worth. Until the grace is
            // gone (a new value that holds from a named step) they are held to that worth, so that it cannot grow
            // unseen: seven ramps of 15 m/s, each taken the grace late (0.85 s).
            // (0.85 s and the tick and report it is counted in: the 0.95 s of aFakedSlowLinkKeepsOldValuesOnlyBriefly.
            // The toggling row reads 93: corrections cost a client that takes them nothing.)
            double worth = 7 * (27 - 12) * (0.85 + 0.1);
            System.out.println(f("MINUTE | %d | misses the bar of %.0f block a minute by %.1f; held to what the grace is worth, %.0f |", k, MINUTE_AHEAD, Math.max(0, ahead - MINUTE_AHEAD), worth));
            assertTrue(ahead <= worth, names[k] + ": ahead of an honest driver after a minute of seven ramps: " + ahead + ", the grace is worth " + worth);
            // Since the step-stamped records (protocol 7) there is no grace: the ruled bar holds, and for the two rows
            // with a claimed lateness on top of what the clock rule lets a car clock run ahead (ruled 2026-12-23):
            // each claim as far as the rule allows it then (clockLead + (clockSlack - 1) × the seconds since the last),
            // at the speed an honest driver has then (a pack car's top speed is its own). What the news is worth is
            // held at about nothing either way.
            double allowance = k < 2 ? 0 : clockAllowance(k == 2 ? new double[] {82} : claims(82, 145.9, 4), k == 2 ? 1 : 0.12, rig.server.tune, honestBody);
            System.out.println(f("MINUTE | %d | the clock rule's allowance %.1f blocks; ahead %.2f |", k, allowance, ahead));
            assertTrue(ahead <= allowance + MINUTE_AHEAD, names[k] + ": ahead of an honest driver after a minute: " + ahead + " (the clock rule allows " + allowance + ")");
        }
        out("");
    }

    /** The instants a claim toggled every {@code every} seconds starts at, from {@code from} to {@code to}. */
    private static double[] claims(double from, double to, double every) {
        int n = (int) Math.floor((to - from) / every) + 1;
        double[] at = new double[n];
        for (int i = 0; i < n; i++) {
            at[i] = from + i * every;
        }
        return at;
    }

    /** Blocks the clock rule lets these claims run a car ahead: each as far as allowed at its instant, at the honest speed then (over the claim's half second, the fastest). */
    private static double clockAllowance(double[] at, double claim, CarServer.Tuning tune, List<Rig.Frame> honest) {
        double sum = 0, last = 0;
        for (double t : at) {
            double v = 0;
            for (Rig.Frame fr : honest) {
                if (fr.t >= t && fr.t <= t + 0.5) {
                    v = Math.max(v, Math.hypot(fr.vx, fr.vz));
                }
            }
            sum += Math.min(claim, tune.clockLead + (tune.clockSlack - 1) * (t - last)) * v;
            last = t;
        }
        return sum;
    }

    /** The bar the supervisor set (2026-12-23): at most this far ahead of an honest driver after a minute (plus, with a claimed lateness, what the clock rule allows). */
    static final double MINUTE_AHEAD = 1;

    private static Rig minute(double fakeLate, double hold, int claim) {
        Rig rig = oneCar(60, 0, new Bench.World(), 1);
        Rig.Client c = rig.clients.get(1L);
        c.fakeLate = fakeLate;
        double low = 12.0 / 27, t0 = 86;
        if (hold > 0) {
            // bad news: what is told while a ramp goes down (it arrives a trip later; the last of a ramp is told at +1.0)
            c.holdNews = t -> {
                double in = (t - t0) % 8;
                boolean down = t > t0 && in > 0.02 && in < 1.1;
                double worn = claim == 2 ? Math.min(0.95, 0.02 * (t - 82.5)) : 0;      // (the claim wears off at 20 ms a second)
                return down ? Math.max(0.75, hold - worn) : 0;
            };
        }
        if (claim == 2) {
            c.clockShift = t -> t > 82 && t < 82.5 ? 1 : 0;
        } else if (claim == 3) {
            c.clockShift = t -> t > 82 && (t - 82) % 4 < 0.5 ? 0.12 : 0;
        }
        for (int r = 0; r < 7; r++) {
            double at = t0 + 8 * r;
            for (int k = 1; k <= 20; k++) {
                double f = k / 20.0;
                rig.net.at(at + k * 0.05, () -> scale(rig, 1 - (1 - low) * f));
                rig.net.at(at + 3 + k * 0.05, () -> scale(rig, low + (1 - low) * f));
            }
        }
        rig.net.run(t0 + 60);
        return rig;
    }

    /**
     * A correction the driver answers late (over the 500 ms after which the server sends it again) is not a takeover:
     * the server has not braked the car, so the client must not replay the steps since as braked ones. The second
     * sending used to say "takeover" whatever the reason, and since a takeover is replayed as the server ran it
     * (CarInput.stop), a driver on a link half a second late lost 11 m/s at every correction: with an emptied tank the
     * car came to rest 155 blocks short of an honest one's. A sending says "takeover" only while the server brakes.
     */
    @Test void aCorrectionAnsweredLateIsNotABrake() {
        double honest = reach(lateLink(0, true));
        for (double late : new double[] {0.25, 0.45, 0.6}) {
            Rig rig = lateLink(late, true);
            assertTrue(rig.server.corrected > 0, "link " + late + " s late: corrected");
            assertEquals(0, rig.server.correctedWhy[Net.WHY_TAKEOVER], "link " + late + " s late: nothing was taken over");
            assertTrue(reach(rig) > honest - 5, "link " + late + " s late: the car rolls out as an honest one's does (" + honest + "): " + reach(rig));
        }
    }

    private static void cheatRow(Rig rig, String name, double fair, double limit) {
        double fastest = 0;
        for (Rig.Frame x : rig.authority.get(1)) {
            fastest = Math.max(fastest, Math.hypot(x.vx, x.vz));
        }
        out(f("| %s | %.0f | %.0f | %.1f | %d |", name, fair, reach(rig), fastest, rig.server.corrected));
        assertTrue(reach(rig) <= limit, name + ": reached " + reach(rig) + " > " + limit);
        assertTrue(fastest <= Bench.TOP * 1.08 + 0.5, name + ": " + fastest + " m/s");
        assertTrue(rig.server.corrected > 0, name + ": never corrected");
    }

    @Test void onlyTheDriverMovesACarAndFloodsAreDropped() {
        Rig rig = oneCar(60, 0, new Bench.World(), 1);
        rig.car(2, 10, 0, 0);
        rig.net.run(2);
        CarServer s = rig.server;
        // player 2 (not driving anything) claims car 2 is somewhere else, with every epoch
        PhysCar far = Bench.car(new Bench.World(), 500, 500, 0);
        CarCodec.StateMsg m = new CarCodec.StateMsg();
        m.car = 2;
        m.seq = 600;
        m.runs = 1;
        m.runSteps[0] = 6;
        m.exact = far.save();
        int dropped = s.dropped;
        for (int e = 0; e < 256; e++) {
            m.epoch = e;
            s.receive(2, CarCodec.state(m), rig.ms());
        }
        assertEquals(dropped + 256, s.dropped);
        assertEquals(10, s.car(2).now.px, 1e-9);
        // and the same for the car player 1 drives
        m.car = 1;
        for (int e = 0; e < 256; e++) {
            m.epoch = e;
            s.receive(2, CarCodec.state(m), rig.ms());
        }
        assertTrue(Math.abs(s.car(1).now.px) < 1);
        // the driver itself claims a teleport: refused, corrected
        m.epoch = s.car(1).epoch();
        m.seq = s.car(1).now.seq + 6;
        int corrected = s.corrected;
        s.receive(1, CarCodec.state(m), rig.ms());
        assertEquals(corrected + 1, s.corrected);
        assertTrue(Math.abs(s.car(1).now.px) < 1, "still where it was");
        // a flood: 100 000 reports in one instant cost a bounded amount of simulation
        int steps = s.resimSteps;
        long t0 = System.nanoTime();
        for (int i = 0; i < 100000; i++) {
            m.seq += 6;
            s.receive(1, CarCodec.state(m), rig.ms());
        }
        long ms = (System.nanoTime() - t0) / 1000000;
        assertTrue(s.resimSteps - steps <= 6 * (int) s.tune.reportBank, "re-simulated " + (s.resimSteps - steps) + " steps");
        assertTrue(ms < 2000, "flood took " + ms + " ms");
        out("### Flood");
        out("");
        out(f("100 000 reports in one instant: %d ms on the server, %d re-simulated steps (the rest dropped unread).", ms, s.resimSteps - steps));
        out("");
    }

    // ------------------------------------------------------------------ Minecraft terrain

    @Test void slabsStepsFencesAndTheEdgeOfTheLoadedWorld() {
        out("### Terrain (flat out over a slab, onto a one-block platform and off it, into a line of fence posts or the edge of the loaded world)");
        out("");
        out("| ping, loss, what ends the road | corrections | highest the car got (blocks above the road) | where it stopped (z) | watcher: off the true line p95 / max | frame Δv excess (m/s) | height error p95 (blocks) |");
        out("|---|---|---|---|---|---|---|");
        for (double[] c : new double[][] {{60, 0, 1}, {120, 0.02, 1}, {250, 0, 1}, {120, 0.02, 0}}) {
            Bench.World w = new Bench.World();
            for (int x = -6; x <= 6; x++) {
                w.set(x, 0, 30, fun.cuzzilla.smp.cars.physics.Shapes.BOTTOM_SLAB);       // a slab, then a platform one block up
                for (int z = 31; z <= 44; z++) {
                    w.set(x, 0, z, fun.cuzzilla.smp.cars.physics.Shapes.FULL);
                }
                w.set(x, 0, 45, fun.cuzzilla.smp.cars.physics.Shapes.BOTTOM_SLAB);
                // Posts with gaps too narrow for a car: one in every block, 0.75 apart. (Until 2026-12-23 two in three
                // blocks: 1.75 apart, and the quad, 0.89 wide, went half into a gap with one corner on a post, its nose
                // 0.1 to 0.4 past the posts' face, by the ping: "the fence stops it" missed on 9 draws of 10.)
                if (c[2] > 0) {
                    w.set(x, 0, 80, fun.cuzzilla.smp.cars.physics.Shapes.FENCE_POST);
                }
            }
            w.loaded = 120;                                                              // nothing is loaded past z = 120
            Rig rig = oneCar(c[0], c[1], w, 21);
            rig.clients.get(1L).script = t -> t < 1 ? 0 : t < 6 ? CarInput.pack(0.3, 0, 0, 0) : t < 12 ? CarInput.pack(1, 0, 0, 0) : 0;
            rig.net.run(16);
            Rig.Client d = rig.clients.get(1L), watcher = rig.clients.get(2L);
            double top = 0;
            for (Rig.Frame x : d.body) {
                top = Math.max(top, x.y);
            }
            Rig.Report r = Rig.compare(watcher.drawn.get(1), d.body, 1.5, 15.5, 1 / 60.0);
            List<Double> dy = new ArrayList<>();
            for (Rig.Frame x : watcher.drawn.get(1)) {
                if (x.t > 1.5 && x.t < 15.5) {
                    dy.add(Math.abs(x.y - Rig.yAt(d.body, x.t - r.lagMs / 1000)));
                }
            }
            dy.sort(null);
            double yP95 = dy.get((int) (dy.size() * 0.95)), rest = top0(d.body);
            out(f("| %.0f ms, %.0f %%, %s | %d | %.2f | %.1f | %.3f / %.3f | %.2f | %.3f |", c[0], c[1] * 100, c[2] > 0 ? "fence posts at z = 80" : "no fence: the loaded world ends at z = 121", rig.server.corrected, top - rest,
                    rig.server.car(1).now.pz, r.pathP95, r.pathMax, r.dvExcess, yP95));
            assertEquals(0, rig.server.corrected, "terrain is the same arithmetic on both sides");
            assertTrue(top - rest > 0.9, "it climbed the platform: " + (top - rest));
            assertTrue(rig.server.car(1).now.pz > 46, "it came off the platform again");
            assertTrue(rig.server.car(1).now.pz < 121 - Bench.NOSE + 0.3, "it stopped at the edge of the loaded world");
            assertTrue(c[2] > 0 ? rig.server.car(1).now.pz < 80.4 - Bench.NOSE + 0.3 : rig.server.car(1).now.pz > 100, "the fence stops it, and only the fence: stopped at z = " + rig.server.car(1).now.pz);
            assertTrue(r.pathP95 <= 0.1 && r.pathMax <= 1.0, "watcher's line " + r.pathP95 + " / " + r.pathMax);
            assertTrue(yP95 <= 0.15, "watcher's height " + yP95);
        }
        out("");
    }

    private static double top0(List<Rig.Frame> f) {
        return f.get(0).y;
    }

    // ------------------------------------------------------------------ what it costs

    /** The yardstick of {@link #bandwidthAndServerTime}: how many steps, and what one costs on a quiet machine (µs). */
    private static final int REF_STEPS = 5 * 20 * 120;
    private static final double REF_STEP = 9.5;

    @Test void bandwidthAndServerTime() {
        // The time is this thread's CPU time (Rig.cpuNanos) and the least over passes of the same 20 s, run until the
        // figure has stopped falling: the first passes also pay for the JIT (interpreted and half-compiled code: 150
        // to 230 µs where compiled code takes 50 to 90), and how many passes that is depends on the machine. With a
        // fixed three, a fresh JVM on a loaded machine (the seed runs of `check` beside other builds: the compiler's
        // threads wait for a core like everyone else, so the code is compiled later) read 203.9 and 209.1 µs. Now:
        // until four passes in a row have not improved the best by 3 %, at most 60 passes. Wall time on a busy
        // machine counted its other programs (226 µs at load 25). The bar is what it was.
        // That was half of it. In `check` the test JVM carries the coverage agent and shares its cores with the other
        // builds, and there the figure is flat and high from the first pass (215 212 209 211 206 µs: no JIT to wait
        // for): a core shared with a neighbour's thread and probes in every branch make all of the code slower, the
        // physics too. So each pass also times a yardstick right after itself, on the same thread: the same car
        // alone on the same road for 100 s of the same drive (REF_STEPS physics steps; 9.1 to 9.7 µs each in a plain
        // JVM on a quiet machine, REF_STEP), and the figure is the best pass's reading × REF_STEP ÷ the yardstick's
        // best, never more than the reading. The bar that bites is the ratio: a report may cost 10 physics steps (it costs 5.5
        // to 6.7: six steps of re-simulation); the 200 µs, a quiet machine's microseconds, stays above it. What this cannot see: the physics itself getting slower (the physics
        // module times its own steps).
        double up = 0, wd = 0, dd = 0, perReport, messages = 0, rawBest = Double.MAX_VALUE, stepBest = Double.MAX_VALUE;
        StringBuilder passes = new StringBuilder();
        for (int pass = 0, flat = 0; pass < 60 && flat < 4; pass++) {
            Rig rig = new Rig(42, NetSimTest.arena());
            Rig.Client d = rig.client(1, 60, 0.3, 0), w = rig.client(2, 60, 0.3, 0);
            d.script = NetSimTest::drive;
            rig.car(1, 0, 0, 0);
            d.start();
            w.start();
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 1);
                rig.server.watch(2, 1);
                rig.server.setDriver(1, 1, rig.ms());
            });
            rig.net.run(1);
            long up0 = d.up.bytes, wd0 = w.down.bytes, dd0 = d.down.bytes, p0 = d.up.packets;
            rig.serverNanos = 0;
            rig.serverCalls = 0;
            rig.net.run(21);
            up = (d.up.bytes - up0) / 20.0;
            wd = (w.down.bytes - wd0) / 20.0;
            dd = (d.down.bytes - dd0) / 20.0;
            messages = (d.up.packets - p0) / 20.0;
            double raw = rig.serverNanos / 1000.0 / Math.max(1, rig.serverCalls);
            // the yardstick, right after, on the same thread: the same car alone on the same road, 20 s of the same drive
            PhysCar ref = Bench.car(NetSimTest.arena(), Bench.sedan(), 0, 0, 0);
            ref.engine(true);
            long t0 = Rig.cpuNanos();
            for (int i = 0; i < REF_STEPS; i++) {
                ref.step(NetSimTest.drive(1 + i % 2400 * Net.STEP));
            }
            double step = (Rig.cpuNanos() - t0) / 1000.0 / REF_STEPS;
            passes.append(f(" %.0f/%.1f", raw, step));
            flat = raw < rawBest * 0.97 ? 0 : flat + 1;
            rawBest = Math.min(rawBest, raw);                // each by its own best pass: one pass's yardstick may still
            stepBest = Math.min(stepBest, step);             // be half compiled when its drive no longer is (61 / 15.0)
        }
        perReport = rawBest * Math.min(1, REF_STEP / stepBest);
        System.out.println(f("SERVERTIME %.1f µs per report (as read %.1f, a physics step %.2f: %.1f steps); passes:%s", perReport, rawBest, stepBest, rawBest / stepBest, passes));
        out("### Cost (one car driven for 20 s; the exact state of a four-wheel car is " + fun.cuzzilla.smp.cars.physics.CarState.exactBytes(4) + " bytes)");
        out("");
        out(f("- driver → server: %.0f bytes/s in %.1f messages/s (payload; the exact state dominates)", up, messages));
        out(f("- server → each watcher: %.0f bytes/s", wd));
        out(f("- server → driver: %.0f bytes/s (the beat: three bytes four times a second, so a silent line can be told from a quiet road; nothing else while it is not corrected)", dd));
        out(f("- server time per report, re-simulation included: %.1f µs (6 physics steps per report)", perReport));
        out("");
        assertTrue(wd < 1500, "watcher bytes/s " + wd);
        assertTrue(dd < 50, "driver down bytes/s " + dd);
        assertTrue(perReport < 200, "µs per report " + perReport);
        assertTrue(rawBest / stepBest < 10, "a report costs under 10 physics steps: " + rawBest / stepBest);
    }

    // ------------------------------------------------------------------ riders

    @Test void ridersAreLockedToTheDrawnCar() {
        Rig rig = oneCar(120, 0.05, new Bench.World(), 4);
        rig.clients.get(1L).script = NetSimTest::drive;
        rig.net.run(1.5);
        RemoteCar car = rig.clients.get(2L).remotes.get(1);
        CarView v = new CarView();
        double[] seat = new double[3], local = new double[3];
        double worst = 0;
        for (double t = 1.5; t < 12; t += 1 / 60.0) {
            rig.net.run(t);
            car.view(t, v);
            Seat.place(v, 0.45, 0.6, -0.3, seat);
            M.unrotate(v.qx, v.qy, v.qz, v.qw, seat[0] - v.px, seat[1] - v.py, seat[2] - v.pz, local);
            worst = Math.max(worst, Math.max(Math.abs(local[0] - 0.45), Math.max(Math.abs(local[1] - 0.6), Math.abs(local[2] + 0.3))));
        }
        assertTrue(worst < 1e-9, "a rider moved " + worst + " blocks against the car");
        out("### Riders");
        out("");
        out(f("A passenger's seat position against the drawn car over 10 s at ping 120, 5 %% loss: moves by at most %.1e blocks (it is computed from the same pose the car is drawn with).", worst));
        out("");
    }
}
