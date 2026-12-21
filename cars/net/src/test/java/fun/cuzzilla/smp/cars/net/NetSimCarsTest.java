package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarState;
import fun.cuzzilla.smp.cars.physics.Shapes;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The launch cars on the simulated network (a three-axle truck, the off-roaders on stairs), and one car pushing another. */
class NetSimCarsTest {
    private static final List<String> OUT = new ArrayList<>();

    private static void out(String line) {
        OUT.add(line);
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        Path p = Path.of("build/reports/cars-netsim-cars.md");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    @AfterEach void backToTheSedan() {
        Bench.model = null;
    }

    private static final String[] CARS = {"longhauler", "prospector", "crocodile", "quad", "thunderclap"};

    @Test void theLaunchCarsDriveHonestlyWithoutCorrections() {
        out("### The launch cars: the honest drive (same 25 s script as the sedan's grid)");
        out("");
        out("| car | wheels | exact state (bytes) | watcher view (bytes) | driver → server (bytes/s) | server → watcher (bytes/s) | link | corrections | off the true line p95 / max (blocks) | frame Δv excess (m/s) | guessed frames |");
        out("|---|---|---|---|---|---|---|---|---|---|---|");
        for (String car : CARS) {
            Bench.model = car;
            int wheels = Bench.sedan().wheelCount();
            for (double[] link : new double[][] {{60, 0}, {120, 0.02}}) {
                NetSimTest.Cond c = new NetSimTest.Cond(car);
                c.rtt = link[0];
                c.loss = link[1];
                NetSimTest.Result r = NetSimTest.honest(c, 42);
                double up = r.driver.up.bytes / 25.0, down = r.watcher.down.bytes / 25.0;
                out(f("| %s | %d | %d | %d | %.0f | %.0f | ping %.0f, loss %.0f %% | %d | %.3f / %.3f | %.2f | %.1f %% |", car, wheels,
                        CarState.exactBytes(wheels), 38 + 3 * wheels, up, down, link[0], link[1] * 100, r.rig.server.corrected, r.whole.pathP95,
                        r.whole.pathMax, r.whole.dvExcess, r.whole.guessed * 100));
                assertEquals(0, r.rig.server.corrected, car + ": an honest drive is never corrected");
                assertEquals(0, r.driver.corrections, car);
                assertTrue(r.whole.pathP95 <= (link[1] > 0 ? 0.1 : 0.01), car + " watcher's line p95 " + r.whole.pathP95);
                assertTrue(r.whole.pathMax <= (link[1] > 0 ? 1.0 : 0.1), car + " watcher's line max " + r.whole.pathMax);
            }
        }
        out("");
    }

    /** A 45° flight of 8 stairs up to a landing (stair blocks on full blocks), 16 wide. */
    private static Bench.World stairs() {
        Bench.World w = new Bench.World();
        for (int x = -8; x < 8; x++) {
            for (int k = 0; k < 8; k++) {
                w.set(x, k, 20 + k, Shapes.stairs(Shapes.SOUTH));
                for (int y = 0; y < k; y++) {
                    w.set(x, y, 20 + k, Shapes.FULL);
                }
            }
            for (int z = 28; z < 60; z++) {
                for (int y = 0; y < 8; y++) {
                    w.set(x, y, z, Shapes.FULL);
                }
            }
        }
        return w;
    }

    @Test void stairsAreTheSameArithmeticOnBothSides() {
        out("### The launch cars against a 45° flight of 8 stairs (pedal held for 14 s; stairs stay real: some climb, some stall)");
        out("");
        out("| car | link | corrections | highest the car got (blocks) | climb blocked seen | watcher: off the true line p95 / max | height error p95 at one fixed lag | frame Δv excess (m/s) |");
        out("|---|---|---|---|---|---|---|---|");
        for (String car : CARS) {
            Bench.model = car;
            for (double[] link : new double[][] {{60, 0}, {120, 0.02}}) {
                Rig rig = new Rig(31, stairs());
                Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
                d.script = t -> t < 1 || t > 15 ? 0 : CarInput.pack(0.85, 0, 0, 0);
                rig.car(1, 0, 0, 0);
                d.start();
                w.start();
                rig.net.at(0.6, () -> {
                    rig.server.watch(1, 1);
                    rig.server.watch(2, 1);
                    rig.server.setDriver(1, 1, rig.ms());
                });
                boolean[] blocked = {false};
                for (double t = 1; t < 17; t += 0.25) {
                    double at = t;
                    rig.net.at(at, () -> blocked[0] |= (rig.server.car(1).now.flags & PhysCar.CLIMB_BLOCKED) != 0);
                }
                rig.net.run(17);
                double top = 0, rest = d.body.get(0).y;
                for (Rig.Frame x : d.body) {
                    top = Math.max(top, x.y);
                }
                Rig.Report r = Rig.compare(w.drawn.get(1), d.body, 1.5, 16.5, 1 / 60.0);
                List<Double> dy = new ArrayList<>();
                for (Rig.Frame x : w.drawn.get(1)) {
                    if (x.t > 1.5 && x.t < 16.5) {
                        dy.add(Math.abs(x.y - Rig.yAt(d.body, x.t - r.lagMs / 1000)));
                    }
                }
                dy.sort(null);
                double yP95 = dy.get((int) (dy.size() * 0.95));
                out(f("| %s | ping %.0f, loss %.0f %% | %d | %.2f | %s | %.3f / %.3f | %.3f | %.2f |", car, link[0], link[1] * 100, rig.server.corrected,
                        top - rest, blocked[0] ? "yes" : "no", r.pathP95, r.pathMax, yP95, r.dvExcess));
                assertEquals(0, rig.server.corrected, car + " on stairs: the same arithmetic on both sides");
                assertTrue(r.pathP95 <= 0.1 && r.pathMax <= 1.0, car + " watcher's line " + r.pathP95 + " / " + r.pathMax);
                if (link[1] == 0) {                      // (with loss the lag itself moves, and this compares at one fixed lag)
                    assertTrue(yP95 <= 0.1, car + " watcher's height " + yP95);
                }
            }
        }
        out("");
    }

    @Test void pushingAnotherCarForTenSeconds() {
        out("### Pushing for 10 s: a driven sedan against another sedan. \"parked\" = nobody in it (its brakes hold); \"rolling\" = someone at its wheel, feet off. \"leaning\" = starts bumper to bumper; \"run-up\" = starts 8 blocks back");
        out("");
        out("| ping, pedal, the other car | hits the server saw | crash corrections | all corrections: pusher / the other driver | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own picture: worst frame Δv (m/s) | pusher sees the pushed car: worst frame Δv | a watcher sees the pushed car: worst frame Δv | the pushed car drawn inside the pusher, deepest (blocks) |");
        out("|---|---|---|---|---|---|---|---|---|---|");
        double[] spread = {Double.MAX_VALUE, 0};
        double worstSeen = 0;
        for (double[] run : new double[][] {{60, 0.6, 0, 0}, {60, 1, 0, 0}, {60, 0.6, 1, 0}, {60, 1, 1, 0}, {20, 0.6, 1, 8}, {60, 0.6, 1, 8}, {120, 0.6, 1, 8}, {250, 0.6, 1, 8}, {60, 1, 1, 8}, {250, 1, 1, 8}, {60, 0.6, 0, 8}}) {
            double rtt = run[0];
            Rig rig = new Rig(17, new Bench.World());
            Rig.Client d = rig.client(1, rtt, 0.3, 0), w = rig.client(2, rtt, 0.3, 0);
            d.script = t -> t < 1 || t > 11 ? 0 : CarInput.pack(run[1], 0, 0, 0);
            rig.car(1, 0, 0, 0);
            rig.car(2, 0, bodies() + 0.1 + run[3], 0);
            d.start();
            w.start();
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 1);
                rig.server.watch(2, 1);
                rig.server.watch(1, 2);
                rig.server.watch(2, 2);
                rig.server.setDriver(1, 1, rig.ms());
                if (run[2] > 0) {
                    rig.server.setDriver(2, 2, rig.ms());
                }
            });
            double z0 = rig.server.car(2).now.pz;
            double[] deepest = {0};
            Collide.Contact c = new Collide.Contact();
            for (double t = 1; t < 13; t += 0.05) {
                rig.net.at(t + 0.001, () -> {
                    CarServer.Car a = rig.server.car(1), b = rig.server.car(2);
                    if (Collide.overlap(a.now, a.spec, b.now, b.spec, c)) {
                        deepest[0] = Math.max(deepest[0], c.depth);
                    }
                });
            }
            rig.net.run(13);
            double moved = rig.server.car(2).now.pz - z0;
            double own = dv(d.drawn.get(1), 2, 12.5), other = dv(d.drawn.get(2), 2, 12.5), seen = dv(w.drawn.get(2), 2, 12.5);
            // on the pusher's screen: how far the drawn pushed car sits inside the drawn pusher
            double inside = 0;
            List<Rig.Frame> a = d.drawn.get(1), b = d.drawn.get(2);
            for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
                if (a.get(i).t > 2 && a.get(i).t < 12.5) {
                    inside = Math.max(inside, bodies() - (b.get(i).z - a.get(i).z));
                }
            }
            out(f("| %.0f ms, %.0f %%, %s | %d | %d | %d / %d | %.1f | %.3f | %.2f | %.2f | %.2f | %.2f |", rtt, run[1] * 100, (run[2] > 0 ? "rolling" : "parked") + (run[3] > 0 ? ", run-up" : ", leaning"), rig.crashes.size(), rig.server.crashCorrections, d.corrections, w.corrections,
                    moved, deepest[0], own, other, seen, inside));
            if (run[2] > 0 && run[3] > 0) {
                assertTrue(moved > 20, "a rolling car is pushed along: " + moved);
            }
            assertTrue(d.corrections + w.corrections <= 6, "pushing is not a stream of corrections: " + d.corrections + " + " + w.corrections);
            assertTrue(inside < 0.5, "the pushed car is not drawn inside the pusher: " + inside);
            assertTrue(deepest[0] < 0.4, "the server never lets them sink into each other: " + deepest[0]);
            spread[0] = run[2] > 0 && run[3] > 0 && run[1] < 1 ? Math.min(spread[0], moved) : spread[0];
            spread[1] = run[2] > 0 && run[3] > 0 && run[1] < 1 ? Math.max(spread[1], moved) : spread[1];
            worstSeen = Math.max(worstSeen, Math.max(other, seen));
        }
        out("");
        out(f("**NOT GOOD ENOUGH YET (open).** Pushing is a row of separate hits, not one steady shove: the server judges each touch as a hit, "
                + "the pushed car is knocked ahead and caught again. What that leaves: (1) the result depends on the link (the same push moved the car "
                + "%.0f to %.0f blocks across pings); (2) the pushed car's picture jumps by up to %.1f m/s in a frame; (3) from a standstill "
                + "nothing moves at all: the physics core holds a car that is slower than about 1 m/s even with a driver in it and feet off "
                + "(a 0.5 m/s shove is gone in 0.25 s; 1.5 m/s rolls on). Steady contact needs one simulation to own both cars while they touch.",
                spread[0], spread[1], worstSeen));
        out("");
    }

    /** Bumper to bumper: the distance between two sedans' centres when they touch nose to tail. */
    private static double bodies() {
        CarSpec s = PhysCar.netSpec(Bench.sedan());
        return 2 * s.hz;
    }

    private static double dv(List<Rig.Frame> fr, double from, double to) {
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
}
