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

    /** One push: who pushes whom, measured. */
    private static final class PushRun {
        Rig rig;
        Rig.Client d, w;
        double moved, deepest, own, other, seen, inside, ownExcess;
    }

    /** driver 1 in car 1 pushes car 2 (gap = bumper to bumper distance at the start) for 10 s. */
    private static PushRun push(double rtt, double loss, double pedal, boolean otherDriven, double gap, long seed) {
        PushRun p = new PushRun();
        Rig rig = p.rig = new Rig(seed, new Bench.World());
        Rig.Client d = p.d = rig.client(1, rtt, 0.3, loss), w = p.w = rig.client(2, rtt, 0.3, loss);
        d.script = t -> t < 1 || t > 11 ? 0 : CarInput.pack(pedal, 0, 0, 0);
        rig.car(1, 0, 0, 0);
        rig.car(2, 0, bodies() + gap, 0);
        d.start();
        w.start();
        rig.net.at(0.6, () -> {
            rig.server.watch(1, 1);
            rig.server.watch(2, 1);
            rig.server.watch(1, 2);
            rig.server.watch(2, 2);
            rig.server.setDriver(1, 1, rig.ms());
            if (otherDriven) {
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
        rig.net.run(14);
        p.moved = rig.server.car(2).now.pz - z0;
        p.deepest = deepest[0];
        p.own = dv(d.drawn.get(1), 2, 12.5);
        p.other = dv(d.drawn.get(2), 2, 12.5);
        p.seen = dv(w.drawn.get(2), 2, 12.5);
        p.ownExcess = Rig.compare(d.drawn.get(1), d.body, 1.5, 12.5, 1 / 60.0).dvExcess;
        // on the pusher's screen: how far the drawn pushed car sits inside the drawn pusher
        List<Rig.Frame> a = d.drawn.get(1), b = d.drawn.get(2);
        for (Rig.Frame fa : a) {
            if (fa.t > 2 && fa.t < 12.5) {
                p.inside = Math.max(p.inside, bodies() - (Rig.at(b, fa.t)[1] - fa.z));
            }
        }
        return p;
    }

    @Test void pushingACarNobodyDrives() {
        out("### Pushing a car nobody drives, 10 s (an empty, parked sedan; one simulation owns both, see \"Pushing\"). A parked car holds until the push beats its tyres: 60 % pedal from a standstill barely moves it, full pedal or a run-up does");
        out("");
        out("| ping, loss | pedal, start | hand-overs (given / taken back) | corrections | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own car: frame Δv excess (m/s) | pusher sees the pushed car: worst frame Δv (m/s) | a watcher sees the pushed car: worst frame Δv | drawn inside the pusher, deepest (blocks) |");
        out("|---|---|---|---|---|---|---|---|---|---|");
        for (double[] kind : new double[][] {{0.6, 0}, {1, 0}, {0.6, 8}, {1, 8}}) {
            double least = Double.MAX_VALUE, most = 0;
            for (double[] link : new double[][] {{20, 0}, {60, 0}, {120, 0}, {250, 0}, {120, 0.02}, {250, 0.02}}) {
                PushRun p = push(link[0], link[1], kind[0], false, kind[1] + 0.1, 17);
                out(f("| %.0f ms, %.0f %% | %.0f %%, %s | %d / %d | %d | %.2f | %.3f | %.2f | %.2f | %.2f | %.2f |", link[0], link[1] * 100, kind[0] * 100,
                        kind[1] > 0 ? "8 blocks back" : "leaning", p.rig.server.tows, p.rig.server.untows, p.d.corrections + p.rig.server.corrected, p.moved,
                        p.deepest, p.ownExcess, p.other, p.seen, p.inside));
                String what = f("ping %.0f loss %.2f pedal %.1f gap %.0f", link[0], link[1], kind[0], kind[1]);
                assertEquals(0, p.d.corrections + p.rig.server.corrected, what + ": pushing is never corrected");
                assertTrue(p.moved > 0.3, what + ": the car is pushed along: " + p.moved);
                assertTrue(p.deepest < 0.1, what + ": no sinking into each other: " + p.deepest);
                assertTrue(p.inside < 0.1, what + ": not drawn inside each other: " + p.inside);
                if (link[1] == 0) {
                    assertTrue(p.ownExcess <= 0.5, what + ": the pusher's own car is smooth: " + p.ownExcess);
                }
                least = Math.min(least, p.moved);
                most = Math.max(most, p.moved);
            }
            assertTrue(most - least <= Math.max(0.05 * most, 0.1), f("the same push at every ping: %.2f to %.2f blocks", least, most));
        }
        out("");
    }

    @Test void lettingGoAndPushingTwo() {
        out("### Pushing, then backing away; and pushing one empty car into a second one");
        out("");
        out("| what | ping, loss | hand-overs (given / taken back) | corrections | car 2 moved, car 3 moved (blocks) | the pusher sees car 2: worst frame Δv after letting go (m/s) | a watcher sees car 2: worst frame Δv | car 2 where the server has it vs the pusher's last picture (blocks) |");
        out("|---|---|---|---|---|---|---|---|");
        for (int three = 0; three < 2; three++) {
            for (double[] link : new double[][] {{20, 0}, {120, 0}, {250, 0}, {120, 0.02}}) {
                Rig rig = new Rig(23, new Bench.World());
                Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
                // push for 5 s, brake, back away for 3 s, stop
                d.script = t -> t < 1 ? 0 : t < 6 ? CarInput.pack(1, 0, 0, 0) : t < 7.5 ? CarInput.pack(0, 1, 0, 0)
                        : t < 10.5 ? CarInput.pack(0, 0.6, 0, 0) : 0;
                rig.car(1, 0, 0, 0);
                rig.car(2, 0, bodies() + 0.1, 0);
                if (three == 1) {
                    rig.car(3, 0, 2 * bodies() + 6, 0);
                }
                boolean chain = three == 1;
                d.start();
                w.start();
                rig.net.at(0.6, () -> {
                    for (int car = 1; car <= (chain ? 3 : 2); car++) {
                        rig.server.watch(1, car);
                        rig.server.watch(2, car);
                    }
                    rig.server.setDriver(1, 1, rig.ms());
                });
                double z2 = rig.server.car(2).now.pz, z3 = chain ? rig.server.car(3).now.pz : 0;
                rig.net.run(15);
                double m2 = rig.server.car(2).now.pz - z2, m3 = chain ? rig.server.car(3).now.pz - z3 : 0;
                List<Rig.Frame> seen = d.drawn.get(2);
                double end = Math.abs(seen.get(seen.size() - 1).z - rig.server.car(2).now.pz);
                out(f("| %s | %.0f ms, %.0f %% | %d / %d | %d | %.2f, %.2f | %.2f | %.2f | %.3f |", chain ? "two empty cars in a row" : "one empty car", link[0],
                        link[1] * 100, rig.server.tows, rig.server.untows, d.corrections + rig.server.corrected, m2, m3, dv(seen, 7.5, 14.5),
                        dv(w.drawn.get(2), 7.5, 14.5), end));
                String what = (chain ? "chain " : "one ") + link[0] + " " + link[1];
                assertEquals(0, d.corrections + rig.server.corrected, what + ": never corrected");
                assertTrue(rig.server.untows >= 1, what + ": the car was taken back after the pusher left");
                assertTrue(rig.server.car(2).towedBy() == null && rig.server.car(2).mode == CarServer.ASLEEP, what + ": and sleeps where it was left");
                assertTrue(m2 > 0.3 && (!chain || m3 > 0.05), what + ": pushed " + m2 + ", " + m3);
                assertTrue(end < 0.05, what + ": the pusher's picture of the car ends where the car is: " + end);
                if (link[1] == 0) {
                    assertTrue(dv(seen, 7.5, 14.5) < 1.5, what + ": no jump when the car is handed back: " + dv(seen, 7.5, 14.5));
                }
            }
        }
        out("");
    }

    @Test void aModifiedClientCannotThrowThePushedCar() {
        // honest: how far the empty car gets in 6 s of pushing. Then a client whose copy of the pushed car is light.
        double[] got = new double[2];
        int[] corrected = new int[2];
        for (int cheat = 0; cheat < 2; cheat++) {
            Rig rig = new Rig(5, new Bench.World());
            Rig.Client d = rig.client(1, 60, 0.3, 0);
            if (cheat == 1) {
                d.cheatPower = 2.5;
            }
            d.script = t -> t < 1 || t > 7 ? 0 : CarInput.pack(1, 0, 0, 0);
            rig.car(1, 0, 0, 0);
            rig.car(2, 0, bodies() + 0.1, 0);
            d.start();
            rig.net.at(0.6, () -> {
                rig.server.watch(1, 1);
                rig.server.watch(1, 2);
                rig.server.setDriver(1, 1, rig.ms());
            });
            rig.net.run(9);
            got[cheat] = rig.server.car(2).now.pz;
            corrected[cheat] = rig.server.corrected;
        }
        out("### A modified client and the car it pushes");
        out("");
        out(f("The empty car after 6 s of full pedal behind it: honest client %.1f blocks on, 0 corrections; a client with a ×2.5 engine and a "
                + "feather-light copy of the pushed car: %.1f blocks on, %d corrections (the server keeps its own run of both cars).", got[0], got[1],
                corrected[1]));
        out("");
        assertEquals(0, corrected[0]);
        assertTrue(corrected[1] > 0, "the claims are checked");
        assertTrue(got[1] <= got[0] + 1, "the pushed car gets no further than physics allows: " + got[1] + " vs " + got[0]);
    }

    @Test void pushingACarWhoseDriverHasNothingDown() {
        out("### Pushing a car whose driver has no pedal down, 10 s (the pusher's simulation owns both; the pushed driver keeps the wheel and watches)");
        out("");
        out("| ping (both), loss | pedal, start | given / handed back | corrections: pusher / pushed driver / server total | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own car: frame Δv excess (m/s) | pusher sees the pushed car: worst frame Δv (m/s) | the pushed driver sees its own car: worst frame Δv | drawn inside the pusher, deepest (blocks) |");
        out("|---|---|---|---|---|---|---|---|---|---|");
        for (double[] kind : new double[][] {{0.6, 0}, {1, 0}, {0.6, 8}, {1, 8}}) {
            double least = Double.MAX_VALUE, most = 0;
            for (double[] link : new double[][] {{20, 0}, {60, 0}, {120, 0}, {250, 0}, {120, 0.02}, {250, 0.02}}) {
                PushRun p = push(link[0], link[1], kind[0], true, kind[1] + 0.1, 17);
                out(f("| %.0f ms, %.0f %% | %.0f %%, %s | %d / %d | %d / %d / %d | %.2f | %.3f | %.2f | %.2f | %.2f | %.2f |", link[0], link[1] * 100, kind[0] * 100,
                        kind[1] > 0 ? "8 blocks back" : "leaning", p.rig.server.tows, p.rig.server.handbacks, p.d.corrections, p.w.corrections,
                        p.rig.server.corrected, p.moved, p.deepest, p.ownExcess, p.other, p.seen, p.inside));
                String what = f("idle driver: ping %.0f loss %.2f pedal %.1f gap %.0f", link[0], link[1], kind[0], kind[1]);
                assertEquals(0, p.d.corrections + p.w.corrections + p.rig.server.corrected, what + ": never corrected");
                assertEquals(1, p.rig.server.tows, what + ": given once");
                assertTrue(p.moved > 5, what + ": the car is pushed along: " + p.moved);
                assertTrue(p.deepest < 0.1, what + ": no sinking into each other: " + p.deepest);
                assertTrue(p.inside < 0.12, what + ": not drawn inside each other: " + p.inside);
                if (link[1] == 0) {
                    assertTrue(p.ownExcess <= 0.5, what + ": the pusher's own car is smooth: " + p.ownExcess);
                }
                least = Math.min(least, p.moved);
                most = Math.max(most, p.moved);
            }
            out(f("| | | | | %.1f to %.1f: %.0f %% apart | | | | | |", least, most, (most - least) / most * 100));
        }
        out("");
    }

    /** The first time after {@code from} that a recorded car's heading has turned by more than {@code rad} from what it was at {@code from}. */
    private static double turnsAt(List<Rig.Frame> fr, double from, double rad) {
        double yaw0 = Rig.at(fr, from)[2];
        for (Rig.Frame x : fr) {
            if (x.t > from && Math.abs(Math.IEEEremainder(x.yaw - yaw0, 2 * Math.PI)) > rad) {
                return x.t;
            }
        }
        return Double.NaN;
    }

    @Test void thePushedDriverSteers() {
        out("### \"You steer, I push\": the pushed driver turns the wheel half right from 4 s to 7 s of a 60 % push, then both stop");
        out("");
        out("| ping (both), loss | corrections: pusher / pushed driver / server | wheel turned → the car turns on the server (ms) | → on the pushed driver's own screen (ms) | → on the pusher's screen (ms) | car turned (degrees) | the car at the end: pusher's picture vs server (blocks) | pushed driver's picture vs server (blocks) | pushed driver sees its own car: worst frame Δv (m/s) |");
        out("|---|---|---|---|---|---|---|---|---|");
        for (double[] link : new double[][] {{20, 0}, {60, 0}, {120, 0}, {250, 0}, {120, 0.02}, {250, 0.02}}) {
            Rig rig = new Rig(31, new Bench.World());
            Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
            d.script = t -> t < 1 ? 0 : t < 9 ? CarInput.pack(0.6, 0, 0, 0) : t < 12 ? CarInput.pack(0, 1, 0, 0) : 0;
            // (the pushed car rolls on when the pusher brakes; its driver stops it: the handbrake, at 12 s)
            w.script = t -> t >= 4 && t < 7 ? CarInput.pack(0, 0, 0.5, 0) : t >= 12 ? CarInput.HANDBRAKE : 0;
            rig.car(1, 0, 0, 0);
            rig.car(2, 0, bodies() + 0.1, 0);
            d.start();
            w.start();
            rig.net.at(0.6, () -> {
                for (int car = 1; car <= 2; car++) {
                    rig.server.watch(1, car);
                    rig.server.watch(2, car);
                }
                rig.server.setDriver(1, 1, rig.ms());
                rig.server.setDriver(2, 2, rig.ms());
            });
            rig.net.run(22);
            List<Rig.Frame> truth = rig.authority.get(2), mine = w.drawn.get(2), its = d.drawn.get(2);
            double turn = 0.01;                          // rad: clearly a turn, not noise
            double srv = (turnsAt(truth, 4, turn) - 4) * 1000, own = (turnsAt(mine, 4, turn) - 4) * 1000, push = (turnsAt(its, 4, turn) - 4) * 1000;
            CarView end = rig.server.car(2).now;
            Rig.Frame a = its.get(its.size() - 1), b = mine.get(mine.size() - 1);
            double endA = Math.hypot(a.x - end.px, a.z - end.pz), endB = Math.hypot(b.x - end.px, b.z - end.pz);
            double turned = Math.toDegrees(Math.abs(Math.IEEEremainder(M.yaw(end.qx, end.qy, end.qz, end.qw) - truth.get(0).yaw, 2 * Math.PI)));
            out(f("| %.0f ms, %.0f %% | %d / %d / %d | %.0f | %.0f | %.0f | %.0f | %.3f | %.3f | %.2f |", link[0], link[1] * 100, d.corrections, w.corrections,
                    rig.server.corrected, srv, own, push, turned, endA, endB, dv(mine, 2, 11.5)));
            String what = "steering " + link[0] + " " + link[1];
            assertEquals(0, d.corrections + w.corrections + rig.server.corrected, what + ": never corrected");
            assertTrue(turned > 10, what + ": the pushed driver's wheel steers the car: " + turned);
            assertTrue(endA < 0.05 && endB < 0.05, what + ": both pictures end where the car is: " + endA + ", " + endB);
            assertTrue(srv <= 1.5 * link[0] + 150 + (link[1] > 0 ? 150 : 0), what + ": the wheel bites within a ping, a report or two and the steering's own time: " + srv);
        }
        out("");
    }

    @Test void thePushedDriverTakesTheCarBack() {
        out("### A pedal goes down in the pushed car at 5 s of a 60 % push (full throttle: it drives off; the pusher keeps its pedal)");
        out("");
        out("| ping (both), loss | pedal → the car is the driver's again (ms) | corrections: pusher / pushed driver | hits judged afterwards | the pushed driver sees its own car, 4.5 to 7 s: worst frame Δv (m/s) | the pusher sees it: worst frame Δv | the pusher's own car: frame Δv excess |");
        out("|---|---|---|---|---|---|---|");
        for (double[] link : new double[][] {{20, 0}, {60, 0}, {120, 0}, {250, 0}, {120, 0.02}}) {
            Rig rig = new Rig(37, new Bench.World());
            Rig.Client d = rig.client(1, link[0], 0.3, link[1]), w = rig.client(2, link[0], 0.3, link[1]);
            d.script = t -> t < 1 || t > 9 ? 0 : CarInput.pack(0.6, 0, 0, 0);
            w.script = t -> t >= 5 && t < 9 ? CarInput.pack(1, 0, 0, 0) : 0;
            rig.car(1, 0, 0, 0);
            rig.car(2, 0, bodies() + 0.1, 0);
            d.start();
            w.start();
            rig.net.at(0.6, () -> {
                for (int car = 1; car <= 2; car++) {
                    rig.server.watch(1, car);
                    rig.server.watch(2, car);
                }
                rig.server.setDriver(1, 1, rig.ms());
                rig.server.setDriver(2, 2, rig.ms());
            });
            rig.net.run(12);
            double back = Double.NaN;
            for (double t : w.drivesAt) {
                if (t > 5 && Double.isNaN(back)) {
                    back = (t - 5) * 1000;
                }
            }
            double mine = dv(w.drawn.get(2), 4.5, 7), its = dv(d.drawn.get(2), 4.5, 7);
            double own = Rig.compare(d.drawn.get(1), d.body, 4.5, 7, 1 / 60.0).dvExcess;
            out(f("| %.0f ms, %.0f %% | %.0f | %d / %d | %d | %.2f | %.2f | %.2f |", link[0], link[1] * 100, back, d.corrections, w.corrections, rig.crashes.size(), mine,
                    its, own));
            String what = "taking it back " + link[0] + " " + link[1];
            assertTrue(back <= link[0] + 120, what + ": back within a ping and a report or two: " + back);
            assertEquals(0, d.corrections + w.corrections, what + ": nobody is corrected");
            assertEquals(rig.server.car(2).mode, CarServer.DRIVEN, what + ": its driver has it");
            if (link[1] == 0) {
                assertTrue(mine < 1.5 && its < 2.5, what + ": no jump on either screen: " + mine + ", " + its);
            }
        }
        out("");
    }

    @Test void twoDriversPressingAgainstEachOther() {
        out("### Two drivers, both on the pedal, nose to nose for 8 s (the judged case: each client owns its own car)");
        out("");
        out("| ping (both) | pedals, start | hits judged | corrections: one / the other | where the two cars' midpoint ended, along the line (blocks) | sideways, the car that went furthest (blocks) | fastest either car was 1.5 s after they met or later (m/s) | deepest overlap on the server (blocks) | each driver's own car: worst frame Δv (m/s) |");
        out("|---|---|---|---|---|---|---|---|---|");
        for (double[] kind : new double[][] {{1, 1, 0}, {1, 0.6, 0}, {1, 1, 8}}) {
            for (double rtt : new double[] {20, 60, 120, 250}) {
                Rig rig = new Rig(41, new Bench.World());
                Rig.Client d = rig.client(1, rtt, 0.3, 0), w = rig.client(2, rtt, 0.3, 0);
                d.script = t -> t < 1 || t > 9 ? 0 : CarInput.pack(kind[0], 0, 0, 0);
                w.script = t -> t < 1 || t > 9 ? 0 : CarInput.pack(kind[1], 0, 0, 0);
                double gap = bodies() + 0.1 + 2 * kind[2];
                rig.car(1, 0, 0, 0);
                rig.car(2, 0, gap, Math.PI);
                d.start();
                w.start();
                rig.net.at(0.6, () -> {
                    for (int car = 1; car <= 2; car++) {
                        rig.server.watch(1, car);
                        rig.server.watch(2, car);
                    }
                    rig.server.setDriver(1, 1, rig.ms());
                    rig.server.setDriver(2, 2, rig.ms());
                });
                double[] deepest = {0}, fastest = {0};
                Collide.Contact c = new Collide.Contact();
                for (double t = 1; t < 11; t += 0.05) {
                    double at = t;
                    rig.net.at(t + 0.001, () -> {
                        CarServer.Car a = rig.server.car(1), b = rig.server.car(2);
                        if (Collide.overlap(a.now, a.spec, b.now, b.spec, c)) {
                            deepest[0] = Math.max(deepest[0], c.depth);
                        }
                        if (at > 1 + kind[2] * 0.5 + 1.5) {  // (after they have met)
                            fastest[0] = Math.max(fastest[0], Math.max(a.now.speed(), b.now.speed()));
                        }
                    });
                }
                rig.net.run(12);
                CarView a = rig.server.car(1).now, b = rig.server.car(2).now;
                double meet = (a.pz + b.pz) / 2 - gap / 2;
                out(f("| %.0f ms | %.0f %% against %.0f %%, %s | %d | %d / %d | %.2f | %.1f | %.1f | %.3f | %.2f, %.2f |", rtt, kind[0] * 100, kind[1] * 100,
                        kind[2] > 0 ? "8 blocks apart each" : "touching", rig.crashes.size(), d.corrections, w.corrections, meet,
                        Math.max(Math.abs(a.px), Math.abs(b.px)), fastest[0], deepest[0],
                        dv(d.drawn.get(1), 2, 11), dv(w.drawn.get(2), 2, 11)));
                String what = "head-on " + rtt + " " + kind[1] + " " + kind[2];
                assertTrue(a.finite() && b.finite(), what);
                assertTrue(deepest[0] < 2.2, what + ": never through each other (half a car is the limit; the deepest is the instant of an 18 m/s head-on, before it is judged): " + deepest[0]);
                assertTrue(fastest[0] < 25, what + ": nobody is flung away: " + fastest[0]);
                assertTrue(d.corrections <= 3 && w.corrections <= 3, what + ": no storm of corrections: " + d.corrections + ", " + w.corrections);
                
            }
        }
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
