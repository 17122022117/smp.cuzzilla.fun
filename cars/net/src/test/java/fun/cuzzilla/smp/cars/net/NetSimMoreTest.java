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

import static org.junit.jupiter.api.Assertions.*;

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
        Path p = Path.of("build/reports/cars-netsim-more.md");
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
    private static Rig oneCar(double rtt, double loss, ToyCar.World world, long seed) {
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
                ToyCar sim = new ToyCar(new ToyCar.World());
                Predictor p = new Predictor(1, 0, sim, new CarSpec(), 0, 0, sim.save());
                CarView v = new CarView();
                double seen = -1, phase = r.nextDouble() / fps;
                for (double t = phase; t < 3 && seen < 0; t += 1 / fps) {
                    p.advance(t, t >= press ? CarInput.pack(1, 0, 0, 0) : 0);
                    p.view(v);
                    if (Math.abs(v.pz) > 1e-12) {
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
            Rig rig = oneCar(rtt, 0, new ToyCar.World(), 11);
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

    // ------------------------------------------------------------------ the world changes under the car

    @Test void aBlockPlacedInFrontOfAMovingCar() {
        out("### A wall appears in front of a car at ~27 m/s (the server knows first; the client learns ping/2 + 50 ms later)");
        out("");
        out("| ping | wall ahead (blocks) | corrections | biggest (blocks) | blend gone after ms | the driver's own picture |");
        out("|---|---|---|---|---|---|");
        for (double rtt : new double[] {60, 120, 250}) {
            for (double ahead : new double[] {3, 6, 40}) {
                Rig rig = oneCar(rtt, 0, new ToyCar.World(), 5);
                Rig.Client d = rig.clients.get(1L);
                double[] hitAt = {0};
                rig.net.at(7.0, () -> {
                    double z = rig.server.car(1).now.pz + ahead + ToyCar.RADIUS;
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
                    deepest = Math.max(deepest, x.z - (hitAt[0] - ToyCar.RADIUS));
                }
                out(f("| %.0f ms | %.0f | %d | %.2f | %.0f | drawn at most %.2f past the wall face |", rtt, ahead, d.corrections,
                        d.pred.biggestCorrection, gone * 1000, deepest));
                assertTrue(d.corrections <= 2, "corrections " + d.corrections);
                assertTrue(gone < 0.35, "gone " + gone);
                if (ahead >= 40) {
                    assertEquals(0, d.corrections, "the client knew in time");
                }
                assertEquals(CarServer.DRIVEN, rig.server.car(1).mode);
                assertFalse(rig.server.car(1).awaitingAck());
                assertTrue(rig.server.car(1).now.pz <= hitAt[0] - ToyCar.RADIUS + 0.05, "the server's car never entered the wall");
            }
        }
        out("");
    }

    // ------------------------------------------------------------------ car against car

    @Test void ramACarNobodyDrives() {
        out("### Crash: a driven car rear-ends a parked one (server-simulated) at ~11 m/s");
        out("");
        out("| ping | crash corrections | hitter 0.25 s after / before (m/s) | parked car, fastest after (m/s) | settled after ms | overlap left (blocks) |");
        out("|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new ToyCar.World(), 3);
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
        out("### Crash: a driven car rear-ends another driver's standing car at ~11 m/s (both clients predict, the server judges)");
        out("");
        out("| ping | crash corrections | hitter 0.25 s after / before (m/s) | other car, fastest after (m/s) | settled after ms | overlap left (blocks) |");
        out("|---|---|---|---|---|---|");
        for (double rtt : new double[] {20, 60, 120, 250}) {
            Rig rig = oneCar(rtt, 0, new ToyCar.World(), 3);
            rig.clients.get(1L).script = NetSimMoreTest::runUp;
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
        double at = rig.crashes.get(0)[0];
        List<Rig.Frame> ha = rig.authority.get(hitter), oa = rig.authority.get(other);
        double[] before = Rig.at(ha, at - 0.15), after = Rig.at(ha, at + 0.25), oAfter = Rig.at(oa, at + 0.25);
        double vBefore = Math.hypot(before[3], before[4]), vAfter = Math.hypot(after[3], after[4]), vOther = 0;
        for (Rig.Frame x : oa) {                         // the fastest the other car got in the 0.7 s after the hit
            if (x.t >= at && x.t <= at + 0.7) {
                vOther = Math.max(vOther, Math.hypot(x.vx, x.vz));
            }
        }
        // settled: no blend left anywhere, on any client, for either car
        double settled = at;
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
        out(f("| %.0f ms | %d | %.1f / %.1f | %.1f | %.0f | %.2f |", rtt, rig.server.crashCorrections, vAfter, vBefore, vOther,
                (settled - at) * 1000, overlap));
        assertTrue(vBefore > 10, "it was a real crash: " + vBefore);
        assertTrue(vAfter < vBefore * 0.85, "the hitter lost speed: " + vAfter);
        assertTrue(vOther > vBefore * 0.25, "the other car was sent rolling: " + vOther);
        assertTrue(vAfter + vOther < vBefore * 1.15, "no momentum from nowhere");
        assertTrue(settled - at < 1.0 + rtt / 1000, "settled after " + (settled - at));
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
            Rig rig = oneCar(rtt, 0, new ToyCar.World(), 9);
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
            out(f("| %.0f ms | %.2f | %.2f | %.2f | %d |", rtt, a, b, c, corr));
            assertTrue(rig.server.car(1).now.speed() > 3, "still rolling under the second driver");
            assertEquals(2L, rig.server.car(1).driver);
            assertEquals(CarServer.DRIVEN, rig.server.car(1).mode);
            assertEquals(0, corr, "a handover is not a correction");
            assertTrue(a < 1.5 && b < 1.5 && c < 1.5, "no visible kink: " + a + " " + b + " " + c);   // as gentle as a 1-block blend
        }
        out("");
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
        Rig honest = oneCar(60, 0, new ToyCar.World(), 1);
        honest.net.run(9);
        double fair = reach(honest);
        assertEquals(0, honest.server.corrected);

        for (boolean obeys : new boolean[] {true, false}) {
            Rig rig = oneCar(60, 0, new ToyCar.World(), 1);
            rig.clients.get(1L).cheatPower = 2.5;
            rig.clients.get(1L).modified = !obeys;
            rig.net.run(9);
            cheatRow(rig, "engine ×2.5" + (obeys ? "" : ", ignores corrections"), fair, fair + 1.0);
        }
        {
            Rig rig = oneCar(60, 0, new ToyCar.World(), 1);
            rig.clients.get(1L).timeScale = 1.5;
            rig.net.run(9);
            cheatRow(rig, "car clock ×1.5", fair, fair * 1.06 + 2);
            assertTrue(rig.server.correctedWhy[Net.WHY_RATE] > 0);
        }
        {
            Rig rig = oneCar(60, 0, new ToyCar.World(), 1);
            rig.serverWorld.wall(-50, 30, 50, 33);        // the client's copy of the world was made before: no wall there
            rig.clients.get(1L).modified = true;
            rig.net.run(9);
            cheatRow(rig, "drives through a wall at z = 30", fair, 30 - ToyCar.RADIUS + 0.05);
        }
        {
            Rig rig = oneCar(60, 0, new ToyCar.World(), 1);
            rig.clients.get(1L).modified = true;          // ignores the modifiers too: "still has fuel"
            rig.net.at(3.0, () -> rig.server.setMods(1, ToyCar.modsBlob(1, 0), rig.ms()));
            Rig coast = oneCar(60, 0, new ToyCar.World(), 1);
            coast.net.at(3.0, () -> coast.server.setMods(1, ToyCar.modsBlob(1, 0), coast.ms()));
            coast.net.run(9);
            assertEquals(0, coast.server.corrected, "running dry is not a correction for an honest client");
            rig.net.run(9);
            cheatRow(rig, "drives on with an empty tank (honest: rolls out at " + f("%.0f", reach(coast)) + ")", fair, reach(coast) + 10);   // at most modsGraceMs (0.5 s) of driving more
        }
        out("");
    }

    private static void cheatRow(Rig rig, String name, double fair, double limit) {
        double fastest = 0;
        for (Rig.Frame x : rig.authority.get(1)) {
            fastest = Math.max(fastest, Math.hypot(x.vx, x.vz));
        }
        out(f("| %s | %.0f | %.0f | %.1f | %d |", name, fair, reach(rig), fastest, rig.server.corrected));
        assertTrue(reach(rig) <= limit, name + ": reached " + reach(rig) + " > " + limit);
        assertTrue(fastest <= ToyCar.TOP + 0.5, name + ": " + fastest + " m/s");
        assertTrue(rig.server.corrected > 0, name + ": never corrected");
    }

    @Test void onlyTheDriverMovesACarAndFloodsAreDropped() {
        Rig rig = oneCar(60, 0, new ToyCar.World(), 1);
        rig.car(2, 10, 0, 0);
        rig.net.run(2);
        CarServer s = rig.server;
        // player 2 (not driving anything) claims car 2 is somewhere else, with every epoch
        ToyCar far = new ToyCar(new ToyCar.World());
        CarView v = ToyCar.at(500, 500, 0);
        far.motion(v);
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

    // ------------------------------------------------------------------ what it costs

    @Test void bandwidthAndServerTime() {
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
        double up = (d.up.bytes - up0) / 20.0, wd = (w.down.bytes - wd0) / 20.0, dd = (d.down.bytes - dd0) / 20.0;
        double perReport = rig.serverNanos / 1000.0 / Math.max(1, rig.serverCalls);
        out("### Cost (one car driven for 20 s, ToyCar physics: the exact state is 88 bytes here, the real core's is larger)");
        out("");
        out(f("- driver → server: %.0f bytes/s in %.1f messages/s (payload; the exact state dominates)", up, (d.up.packets - p0) / 20.0));
        out(f("- server → each watcher: %.0f bytes/s", wd));
        out(f("- server → driver: %.0f bytes/s (nothing while it is not corrected)", dd));
        out(f("- server time per report, re-simulation included: %.1f µs (ToyCar; 6 physics steps per report)", perReport));
        out("");
        assertTrue(wd < 1500, "watcher bytes/s " + wd);
        assertTrue(dd < 50, "driver down bytes/s " + dd);
        assertTrue(perReport < 200, "µs per report " + perReport);
    }

    // ------------------------------------------------------------------ riders

    @Test void ridersAreLockedToTheDrawnCar() {
        Rig rig = oneCar(120, 0.05, new ToyCar.World(), 4);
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
