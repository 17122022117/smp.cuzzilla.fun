package fun.cuzzilla.smp.cars.net;

import static fun.cuzzilla.smp.cars.net.Check.assertEquals;
import static fun.cuzzilla.smp.cars.net.Check.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleToIntFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * Three and four driven cars in one joint simulation (docs/CARS-PLAN.md § Netcode): a car joining or leaving does not
 * restart or jolt the others, a driver that is idle or late does not stall the group, a modified client gains nothing
 * inside a group, and what a group of four costs the server. Same bars as the pair ({@link NetSimLeanTest}).
 */
class NetSimGroupTest {
    private static final List<String> OUT = new ArrayList<>(), MISSES = new ArrayList<>();

    private static void out(String s) {
        OUT.add(s);
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        out("### Cells that miss their bar (groups)");
        out("");
        if (MISSES.isEmpty()) {
            out("None.");
        }
        for (String m : MISSES) {
            out("- " + m);
        }
        Path p = Rig.report("cars-netsim-group");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    /** The pair's bars: own car 0.5 m/s up to ping 120, 1.0 at 250; another car on a screen 0.5 / 1.25. */
    static double ownBar(double ping) {
        return ping <= 120 ? 0.5 : 1.0;
    }

    static double othBar(double ping) {
        return ping <= 120 ? 0.5 : 1.25;
    }

    /** A cell against its bar: over it, the run fails unless the miss is listed here with what it is held to. */
    private static void bar(String what, double got, double bar, double held, String why) {
        if (got < bar) {
            return;
        }
        MISSES.add(f("**%s: %.2f, bar %.2f (MISSED), held to %.2f.** %s", what, got, bar, held, why));
        assertTrue(got < held, what + ": " + got + " ≥ " + held + " (listed miss)");
    }

    private static void bar(String what, double got, double bar) {
        assertTrue(got < bar, what + ": " + got + " ≥ " + bar);
    }

    private static int pedal(double throttle) {
        return CarInput.pack(throttle, 0, 0, 0);
    }

    static final String OTHER = "another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased "
            + "from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.";
    static final String OWN = "pushed by a car whose driver's pedal is known here a ping (of the slower of the two links) late: one replay when it is.";

    static final double Z2 = 2 * Bench.NOSE + 0.1, BACK = 8 + 2 * Bench.NOSE, FAR = 30 + 2 * Bench.NOSE;

    /** n cars and their drivers; everyone watches every car. */
    static final class Scene {
        final Rig rig;
        final Rig.Client[] c;
        final int n;
        /** Per car: the size of its joint simulation and its epoch on the server, every 10 ms from 1 s. */
        final List<int[]> sizes = new ArrayList<>(), epochs = new ArrayList<>();
        double deepest;

        Scene(double[] ping, double[][] place, DoubleToIntFunction[] script) {
            this(ping, place, script, new Bench.World());
        }

        Scene(double[] ping, double[][] place, DoubleToIntFunction[] script, Bench.World world) {
            rig = new Rig(41, world);
            n = ping.length;
            c = new Rig.Client[n];
            for (int i = 0; i < n; i++) {
                c[i] = rig.client(i + 1, ping[i], 0.3, 0);
                c[i].script = script[i];
                rig.car(i + 1, place[i][0], place[i][1], place[i][2]);
            }
            for (Rig.Client x : c) {
                x.start();
            }
            rig.net.at(0.3, () -> {
                for (int car = 1; car <= n; car++) {
                    for (long p = 1; p <= n; p++) {
                        rig.server.watch(p, car);
                    }
                    rig.server.setDriver(car, car, rig.ms());
                }
            });
        }

        void run(double until) {
            Collide.Contact k = new Collide.Contact();
            for (double t = 1; t < until; t += 0.01) {
                rig.net.at(t + 0.0001, () -> {
                    int[] sz = new int[n], ep = new int[n];
                    for (int i = 0; i < n; i++) {
                        CarServer.Car x = rig.server.car(i + 1);
                        sz[i] = rig.server.jointSize(i + 1);
                        ep[i] = x.epoch;
                        for (int j = i + 1; j < n; j++) {
                            CarServer.Car y = rig.server.car(j + 1);
                            if (x.mode == CarServer.JOINT && y.mode == CarServer.JOINT && Collide.overlap(x.now, x.spec, y.now, y.spec, k)) {
                                deepest = Math.max(deepest, k.depth);
                            }
                        }
                    }
                    sizes.add(sz);
                    epochs.add(ep);
                });
            }
            rig.net.run(until);
        }

        /** When car's joint simulation first had that many cars (s; NaN: never). */
        double sizeAt(int car, int size) {
            for (int i = 0; i < sizes.size(); i++) {
                if (sizes.get(i)[car - 1] >= size) {
                    return 1 + i * 0.01;
                }
            }
            return Double.NaN;
        }

        /** When, after from, car's joint simulation had fewer than that many cars. */
        double below(int car, int size, double from) {
            for (int i = (int) ((from - 1) * 100); i < sizes.size(); i++) {
                if (sizes.get(i)[car - 1] < size) {
                    return 1 + i * 0.01;
                }
            }
            return Double.NaN;
        }

        int epoch(int car, double t) {
            return epochs.get((int) Math.min(epochs.size() - 1, Math.max(0, Math.round((t - 1) * 100))))[car - 1];
        }

        double own(int car, double from, double to) {
            return NetSimLeanTest.excess(c[car - 1].drawn.get(car), c[car - 1].body, from, to);
        }

        /** Car {@code car} on driver {@code on}'s screen against that car's true motion. */
        double other(int on, int car, double from, double to) {
            return NetSimLeanTest.excess(c[on - 1].drawn.get(car), c[car - 1].body, from, to);
        }

        /** The longest the server's car stood without news between from and to (s). */
        double freeze(int car, double from, double to) {
            double longest = 0;
            List<Rig.Frame> au = rig.authority.get(car);
            for (int i = 1; au != null && i < au.size(); i++) {
                if (au.get(i).t > from && au.get(i).t < to) {
                    longest = Math.max(longest, au.get(i).t - au.get(i - 1).t);
                }
            }
            return longest;
        }

        int corrections() {
            int sum = rig.server.corrected;
            for (Rig.Client x : c) {
                sum += x.corrections;
            }
            return sum;
        }
    }

    /**
     * The pile: cars 1 and 2 nose to nose, both on 100 % from 2 s (a standoff). Car 3, 30 blocks behind car 1, comes on
     * 100 % from 3 s (it arrives at about 21 m/s) and keeps pushing; car 4 (if there is one), 8 blocks behind car 2,
     * pushes from 6.5 s. At 9 s car 3 brakes and backs away; everyone lifts at 12 s.
     */
    static Scene pile(double[] ping, DoubleToIntFunction script4) {
        int n = ping.length;
        double[][] place = {{0, 0, 0}, {0, Z2, Math.PI}, {0, -FAR, 0}, {0, Z2 + BACK, Math.PI}};
        DoubleToIntFunction[] s = {t -> t < 2 || t > 12 ? 0 : pedal(1), t -> t < 2 || t > 12 ? 0 : pedal(1),
                t -> t < 3 ? 0 : t < 9 ? pedal(1) : t < 12 ? CarInput.pack(0, 1, 0, 0) : 0, script4};
        return new Scene(ping, java.util.Arrays.copyOf(place, n), java.util.Arrays.copyOf(s, n));
    }

    static final DoubleToIntFunction FOURTH = t -> t < 6.5 || t > 12 ? 0 : pedal(1);

    @Test void threeAndFourCars() {
        out("### Three and four driven cars in one simulation (cars 1 and 2 nose to nose on 100 % from 2 s; car 3 comes from 30 blocks behind car 1 at 3 s, arrives at about 21 m/s and pushes; car 4 pushes from 8 blocks behind car 2 from 6.5 s; at 9 s car 3 brakes and backs away; all lift at 12 s)");
        out("");
        out("| cars | ping: 1 / 2 / 3 / 4 | joint simulations begun / become one / cars that left | car 3 in at (s) | car 4 in at (s) | car 3 out at (s) | corrections (all clients + server) | deepest overlap (blocks) | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 | worst other car on a screen | cars 1, 2 around car 3 coming in (±0.5 s): own | ... around car 4 coming in | ... around car 3 going | cars 1, 2 restarted by any of it |");
        out("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|");
        double[][] pings = {{20, 20, 20, 20}, {60, 60, 60, 60}, {120, 120, 120, 120}, {250, 250, 250, 250}, {20, 60, 120, 250}, {250, 120, 60, 20}};
        for (int n = 3; n <= 4; n++) {
            for (double[] all : pings) {
                double[] ping = java.util.Arrays.copyOf(all, n);
                Scene sc = pile(ping, FOURTH);
                sc.run(15);
                String what = n + " cars, ping " + java.util.Arrays.toString(ping);
                double in3 = sc.sizeAt(3, 2), in4 = n == 4 ? sc.sizeAt(4, 2) : Double.NaN, out3 = sc.below(3, 2, 9);
                assertTrue(!Double.isNaN(in3), what + ": car 3 comes into the simulation");
                assertTrue(n == 3 || !Double.isNaN(in4), what + ": car 4 comes into the simulation");
                assertTrue(!Double.isNaN(out3), what + ": car 3 leaves it");
                StringBuilder own = new StringBuilder(), pingS = new StringBuilder();
                double worstOther = 0;
                for (int i = 1; i <= n; i++) {
                    double o = sc.own(i, 2, 14);
                    own.append(i > 1 ? " / " : "").append(f("%.2f", o));
                    pingS.append(i > 1 ? " / " : "").append(f("%.0f", ping[i - 1]));
                    bar(what + ": own car " + i, o, ownBar(ping[i - 1]), 1.9, OWN);
                    for (int j = 1; j <= n; j++) {
                        if (j != i) {
                            double x = sc.other(i, j, 2, 14);
                            worstOther = Math.max(worstOther, x);
                            double both = Math.max(ping[i - 1], ping[j - 1]);
                            bar(what + ": car " + j + " on driver " + i + "'s screen", x, othBar(both), both <= 120 ? 1.25 : 3.25, OTHER);
                        }
                    }
                }
                double j3 = Math.max(sc.own(1, in3 - 0.5, in3 + 0.5), sc.own(2, in3 - 0.5, in3 + 0.5));
                double j4 = n == 4 ? Math.max(sc.own(1, in4 - 0.5, in4 + 0.5), sc.own(2, in4 - 0.5, in4 + 0.5)) : Double.NaN;
                double l3 = Math.max(sc.own(1, out3 - 0.5, out3 + 0.5), sc.own(2, out3 - 0.5, out3 + 0.5));
                boolean restarted = sc.epoch(1, 2.5) != sc.epoch(1, 11.5) || sc.epoch(2, 2.5) != sc.epoch(2, 11.5);
                out(f("| %d | %s | %d / %d / %d | %.2f | %s | %.2f | %d | %.3f | %s | %.2f | %.2f | %s | %.2f | %s |", n, pingS, sc.rig.server.jointsBegun, sc.rig.server.jointsMerged, sc.rig.server.jointsLeft,
                        in3, n == 4 ? f("%.2f", in4) : "-", out3, sc.corrections(), sc.deepest, own, worstOther, j3, n == 4 ? f("%.2f", j4) : "-", l3, restarted ? "YES" : "no"));
                assertTrue(!restarted, what + ": cars 1 and 2 keep their epoch while others come and go");
                assertEquals(0, sc.corrections(), what + ": corrections");
                assertTrue(sc.deepest < 0.5, what + ": deepest overlap " + sc.deepest);
                // A car coming in or going changes nothing for the cars already there: 0.25. Unless the half second
                // around it holds the moment the two learn each other's pedal (2 s plus a ping; at ping 250 the
                // look-ahead brings the others in that early): that is the own-car bar's replay, measured again.
                double learnt = 2 + Math.max(ping[0], ping[1]) / 1000 + 0.35;
                bar(what + ": cars 1 and 2 when car 3 comes in", j3, in3 - 0.5 < learnt ? 1.0 : 0.25);
                if (n == 4) {
                    bar(what + ": cars 1 and 2 when car 4 comes in", j4, in4 - 0.5 < learnt ? 1.0 : 0.25);
                }
                bar(what + ": cars 1 and 2 when car 3 goes", l3, 0.25);
            }
        }
        out("");
    }

/**
     * One driver gets out of a group of three or four that creep into each other (protocol 5 hands the emptied car
     * over only when two are left: here the joint simulation goes on with the others, and the emptied car is a
     * parked car they lean on). Car 2 faces car 1 with a wall behind it, cars 3 (and 4) stand behind car 1, nose to
     * tail. Everyone presses from 2 s to 8 s and lets go (an automatic creeps on); at 9 s one driver gets out.
     */
    @Test void oneDriverGetsOutOfAGroupThatCreeps() {
        out("### One driver gets out of a group that creeps into each other (car 2 faces car 1, a wall behind it; cars 3 and 4 behind car 1; pedals 2 s to 8 s, then nothing; out at 9 s; a rider at ping 60 in a car that stays)");
        out("");
        out("| cars | ping | who gets out | joints begun / ended / handed over | corrections | rider sees its car: frame Δv excess (m/s) | own car on the screens of those who stay (worst) | the cars that stay, on the server from 8.95 s to 9.4 s: moved on (blocks, worst) | there and back (blocks, worst) | there and back in the half second before (blocks, worst) | the emptied car is |");
        out("|---|---|---|---|---|---|---|---|---|---|---|");
        double len = Bench.NOSE + Bench.TAIL + 0.1;
        String[] modes = {"driven", "silent", "taken", "free", "asleep", "towed", "joint"};
        for (int n = 3; n <= 4; n++) {
            for (double[] ping : new double[][] {{60, 60, 60, 60}, {20, 250, 20, 250}, {250, 20, 250, 20}}) {
                for (int who = 1; who <= 3; who++) {
                    Bench.World world = new Bench.World();
                    double face = Math.ceil(Z2 + Bench.TAIL + 0.3);
                    world.wall(-6, face, 6, face + 2);
                    double[][] place = {{0, 0, 0}, {0, Z2, Math.PI}, {0, -len, 0}, {0, -2 * len, 0}};
                    DoubleToIntFunction press = t -> t < 2 || t > 8 ? 0 : pedal(1);
                    DoubleToIntFunction[] s4 = {press, press, press, press};
                    Scene sc = new Scene(java.util.Arrays.copyOf(ping, n), java.util.Arrays.copyOf(place, n), java.util.Arrays.copyOf(s4, n), world);
                    int ride = who == 1 ? 3 : 1, out = who, cars = n;
                    Rig.Client rider = sc.rig.client(9, 60, 0.3, 0);
                    rider.start();
                    sc.rig.net.at(0.3, () -> {
                        for (int car = 1; car <= cars; car++) {
                            sc.rig.server.watch(9, car);
                        }
                    });
                    double[][] span = new double[n][], calm = new double[n][];
                    for (double t = 8.45; t < 8.9; t += 0.005) {     // (the same half second before anyone gets out)
                        sc.rig.net.at(t, () -> {
                            for (int i = 0; i < cars; i++) {
                                double z = sc.rig.server.car(i + 1).now.pz;
                                calm[i] = calm[i] == null ? new double[] {z, z, 0} : new double[] {calm[i][0], z, calm[i][2] + Math.abs(z - calm[i][1])};
                            }
                        });
                    }
                    sc.rig.net.at(9, () -> sc.rig.server.setDriver(out, 0, sc.rig.ms()));
                    for (double t = 8.95; t < 9.4; t += 0.005) {
                        sc.rig.net.at(t, () -> {
                            for (int i = 0; i < cars; i++) {
                                double z = sc.rig.server.car(i + 1).now.pz;
                                // {first, last, path}
                                span[i] = span[i] == null ? new double[] {z, z, 0} : new double[] {span[i][0], z, span[i][2] + Math.abs(z - span[i][1])};
                            }
                        });
                    }
                    int[] mode = new int[1];
                    sc.rig.net.at(9.3, () -> mode[0] = sc.rig.server.car(out).mode);
                    sc.run(12);
                    double riderSees = NetSimLeanTest.excess(rider.drawn.get(ride), sc.c[ride - 1].body, 8.5, 11.5), own = 0, moved = 0, back = 0, before = 0;
                    for (int i = 1; i <= n; i++) {
                        if (i != who) {
                            own = Math.max(own, sc.own(i, 8.5, 11.5));
                            moved = Math.max(moved, Math.abs(span[i - 1][1] - span[i - 1][0]));
                            back = Math.max(back, (span[i - 1][2] - Math.abs(span[i - 1][1] - span[i - 1][0])) / 2);
                            before = Math.max(before, (calm[i - 1][2] - Math.abs(calm[i - 1][1] - calm[i - 1][0])) / 2);
                        }
                    }
                    String pingS = f("%.0f/%.0f/%.0f", ping[0], ping[1], ping[2]) + (n == 4 ? f("/%.0f", ping[3]) : "");
                    String what = n + " cars, ping " + pingS + ", the driver of car " + who + " gets out";
                    out(f("| %d | %s | car %d | %d / %d / %d | %d | %.2f | %.2f | %.3f | %.4f | %.4f | %s |", n, pingS, who, sc.rig.server.jointsBegun, sc.rig.server.jointsEnded, sc.rig.server.jointsHanded,
                            sc.corrections(), riderSees, own, moved, back, before, modes[mode[0]]));
                    assertEquals(0, sc.corrections(), what + ": nobody is corrected");
                    assertTrue(sc.deepest < 0.5, what + ": deepest overlap " + sc.deepest);
                    // the same bar as two cars at equal pings (NetSimLeanTest.CREEP_END's rule: no spring when a driver gets out)
                    bar(what + ": the rider's car through it", riderSees, 0.5);
                    bar(what + ": own car on the screens of those who stay", own, 0.5);
                    // The emptied car stays a member of the joint simulation (CarServer.setDriver), so the cars that
                    // lean on it never meet it anew: there and back at most 0.0023 block on draw 0, what the half
                    // second before has too. (Taken out of the joint, as until 2026-12-23, they went 0.03 to 0.058
                    // block there and back: it was met again as a parked car a few steps on.)
                    assertEquals(1, sc.rig.server.jointsStayed, what + ": the emptied car stays in the joint simulation");
                    assertEquals(CarServer.JOINT, mode[0], what + ": the emptied car, 0.3 s on");
                    bar(what + ": the cars that stay go there and back on the server through the exit (blocks)", back, 0.01);
                }
            }
        }
        out("");
    }

/**
     * What becomes of a car that stayed in its group's joint simulation after its driver got out (three cars creeping
     * into each other, car 2 against a wall; the driver of car 3 gets out at 9 s): someone gets into it again; a
     * second driver gets out (that car stays too: one driver leaning on two parked cars is still one simulation);
     * everyone gets out (the group is over, every car is the server's, comes to rest and sleeps).
     */
    @Test void aCarThatStayedInItsGroupLeavesItInOrder() {
        double len = Bench.NOSE + Bench.TAIL + 0.1;
        for (int kind = 0; kind < 3; kind++) {
            Bench.World world = new Bench.World();
            double face = Math.ceil(Z2 + Bench.TAIL + 0.3);
            world.wall(-6, face, 6, face + 2);
            double[][] place = {{0, 0, 0}, {0, Z2, Math.PI}, {0, -len, 0}};
            DoubleToIntFunction press = t -> t < 2 || t > 8 ? 0 : pedal(1);
            Scene sc = new Scene(new double[] {60, 60, 60}, place, new DoubleToIntFunction[] {press, press, press}, world);
            CarServer s = sc.rig.server;
            String what = new String[] {"its driver gets in again", "a second driver gets out", "everyone gets out"}[kind];
            sc.rig.net.at(9, () -> s.setDriver(3, 0, sc.rig.ms()));
            int[] seen = new int[8];
            sc.rig.net.at(9.9, () -> {
                seen[0] = s.car(3).mode;
                seen[1] = s.jointSize(3);
            });
            if (kind == 0) {
                sc.rig.net.at(10, () -> s.setDriver(3, 3, sc.rig.ms()));
                sc.rig.net.at(12, () -> {
                    seen[2] = s.car(3).mode;
                    seen[3] = (int) s.car(3).driver;
                });
            } else {
                sc.rig.net.at(10, () -> s.setDriver(1, 0, sc.rig.ms()));
                sc.rig.net.at(10.5, () -> {
                    seen[2] = s.jointSize(1) + s.jointSize(2) + s.jointSize(3);
                    seen[3] = s.car(3).mode;
                    seen[4] = s.car(1).mode;
                });
                sc.rig.net.at(11.5, () -> seen[5] = s.jointSize(1) + s.jointSize(2) + s.jointSize(3));
                if (kind == 2) {
                    sc.rig.net.at(11, () -> s.setDriver(2, 0, sc.rig.ms()));
                }
            }
            sc.run(kind == 2 ? 20 : 14);
            assertEquals(CarServer.JOINT, seen[0], what + ": first, the emptied car stays in the joint simulation");
            assertEquals(3, seen[1], what + ": of three");
            assertEquals(kind == 0 ? 1 : 2, s.jointsStayed, what + ": stayed");
            assertEquals(0, sc.corrections(), what + ": nobody is corrected");
            assertTrue(sc.deepest < 0.5, what + ": deepest overlap " + sc.deepest);
            if (kind == 0) {
                assertEquals(3, seen[3], what + ": drives it");
                assertTrue(seen[2] == CarServer.DRIVEN || seen[2] == CarServer.JOINT, what + ": mode " + seen[2]);
            } else {
                assertEquals(9, seen[2], what + ": still one simulation of three");
                assertEquals(CarServer.JOINT, seen[3], what + ": the first emptied car");
                assertEquals(CarServer.JOINT, seen[4], what + ": the second emptied car");
                assertEquals(kind == 2 ? 0 : 9, seen[5], what + ": at 11.5 s");
            }
            if (kind == 2) {
                for (int car = 1; car <= 3; car++) {
                    assertEquals(CarServer.ASLEEP, s.car(car).mode, what + ": car " + car + " sleeps in the end");
                }
            }
        }
    }

/**
     * On purpose (supervisor's ruling, 2026-12-22): an automatic in gear creeps until its driver brakes, and a creeping
     * car pushes an unbraked car along. A driver with no pedal down only holds the car against a slope, so the two go
     * on at walking pace for as long as nobody brakes; either driver's brake stops both. (The real-server test of a
     * gentle push waited for both to stop after the pusher let go: they never do.)
     */
    @Test void aCreepingCarPushesAnUnbrakedCarAlongAndEitherDriversBrakeStopsBoth() {
        for (int who = 0; who < 3; who++) {                  // nobody brakes, the pusher, the pushed
            int braking = who;
            double[][] place = {{0, 0, 0}, {0, Bench.NOSE + Bench.TAIL + 1.5, 0}};
            DoubleToIntFunction hand = t -> CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
            DoubleToIntFunction[] s = {t -> t > 2 && t < 4 ? pedal(0.3) : t > 30 && braking == 1 ? hand.applyAsInt(t) : 0, t -> t > 30 && braking == 2 ? hand.applyAsInt(t) : 0};
            Scene sc = new Scene(new double[] {60, 60}, place, s);
            double[] v = new double[6];
            sc.rig.net.at(20, () -> { v[0] = sc.rig.server.car(1).now.speed(); v[1] = sc.rig.server.car(2).now.speed(); v[4] = sc.rig.server.car(2).now.pz; });
            sc.rig.net.at(30, () -> { v[2] = sc.rig.server.car(1).now.speed(); v[3] = sc.rig.server.car(2).now.speed(); v[5] = sc.rig.server.car(2).now.pz; });
            double[] end = new double[2];
            sc.rig.net.at(35.9, () -> { end[0] = sc.rig.server.car(1).now.speed(); end[1] = sc.rig.server.car(2).now.speed(); });
            sc.run(36);
            String what = who == 0 ? "nobody brakes" : who == 1 ? "the pusher brakes at 30 s" : "the pushed driver brakes at 30 s";
            assertTrue(v[0] > 0.5 && v[1] > 0.5 && v[2] > 0.5 && v[3] > 0.5, what + ": 16 s and 26 s after the pedal was let go both still go at walking pace: " + java.util.Arrays.toString(v));
            assertTrue(v[0] < 2 && v[2] < 2, what + ": at walking pace, not coasting from the push: " + java.util.Arrays.toString(v));
            assertTrue(v[5] - v[4] > 5, what + ": the pushed car went on " + (v[5] - v[4]) + " blocks in those 10 s");
            if (who == 0) {
                assertTrue(end[0] > 0.5 && end[1] > 0.5, what + ": and on: " + end[0] + ", " + end[1]);
            } else {
                assertTrue(end[0] < 0.3 && end[1] < 0.3, what + ": both stand within 6 s: " + end[0] + ", " + end[1]);
            }
            assertEquals(0, sc.corrections(), what + ": corrections");
        }
    }

    @Test void twoPairsMeet() {
        out("### Two pairs meet (car 1 pushes car 2 along +z: 100 % behind 30 %; cars 3 and 4 the same towards them from 50 blocks; pedals from 2 s to 9 s)");
        out("");
        out("| ping (all) | joint simulations begun / become one / cars that left | four in one simulation at (s) | the pairs met at about (s) | corrections | hits judged | deepest overlap | own car: 1 / 2 / 3 / 4 | worst other car on a screen |");
        out("|---|---|---|---|---|---|---|---|---|");
        for (double ping : new double[] {20, 60, 120, 250}) {
            double l = 2 * Bench.NOSE, lt = Bench.NOSE + Bench.TAIL;   // (a pusher stands nose to tail, the pairs meet nose to nose)
            double[][] place = {{0, 0, 0}, {0, lt + 0.1, 0}, {0, 50 + lt + l + 0.1, Math.PI}, {0, 50 + 2 * lt + l + 0.2, Math.PI}};
            DoubleToIntFunction push = t -> t < 2 || t > 9 ? 0 : pedal(1), led = t -> t < 2 || t > 9 ? 0 : pedal(0.3);
            Scene sc = new Scene(new double[] {ping, ping, ping, ping}, place, new DoubleToIntFunction[] {push, led, led, push});
            sc.run(13);
            String what = "two pairs, ping " + ping;
            double four = sc.sizeAt(1, 4);
            double met = Double.NaN;
            List<Rig.Frame> b = sc.rig.authority.get(2), d = sc.rig.authority.get(3);
            for (Rig.Frame fr : b) {
                if (Double.isNaN(met) && fr.t > 2 && fr.t < d.get(d.size() - 1).t && Rig.at(d, fr.t)[1] - fr.z - l < 0.05) {
                    met = fr.t;
                }
            }
            StringBuilder own = new StringBuilder();
            double worstOther = 0;
            for (int i = 1; i <= 4; i++) {
                double o = sc.own(i, 2, 12);
                own.append(i > 1 ? " / " : "").append(f("%.2f", o));
                for (int j = 1; j <= 4; j++) {
                    worstOther = j == i ? worstOther : Math.max(worstOther, sc.other(i, j, 2, 12));
                }
            }
            out(f("| %.0f ms | %d / %d / %d | %.2f | %.2f | %d | %d | %.3f | %s | %.2f |", ping, sc.rig.server.jointsBegun, sc.rig.server.jointsMerged, sc.rig.server.jointsLeft, four, met, sc.corrections(),
                    sc.rig.crashes.size(), sc.deepest, own, worstOther));
            for (int i = 1; i <= 4; i++) {
                assertTrue(sc.rig.server.car(i).now.finite(), what);
                bar(what + ": own car " + i, sc.own(i, 2, 12), ownBar(ping), 1.25, "the two pairs meet at about 13 m/s each, and what the far pair's drivers did in the last ping is not known here yet.");
            }
            bar(what + ": worst other car on a screen", worstOther, othBar(ping), 1.25, OTHER);
            assertEquals(0, sc.corrections(), what + ": corrections");
            assertEquals(1, sc.rig.server.jointsMerged, what + ": the two simulations became one");
            assertTrue(sc.deepest < 0.5, what + ": deepest overlap " + sc.deepest);
            assertTrue(!Double.isNaN(four), what + ": the two pairs become one simulation");
        }
        out("");
    }

    @Test void oneDriverIdleOrLate() {
        out("### A pile of four at ping 60 where one driver is idle or late (as above; car 4's driver misbehaves)");
        out("");
        out("| car 4's driver | four in one simulation at (s) | cars 1-3 midpoint at 8.9 s, against the honest run (blocks) | steps run on a late driver's last input | longest cars 1, 2, 3 stood without news on the server, 6 s to 9 s (ms) | corrections to cars 1-3 | own car, cars 1 / 2 / 3 (m/s) | joint simulations begun / cars that left |");
        out("|---|---|---|---|---|---|---|---|");
        String[] names = {"honest", "presses nothing at all (sits in a car that stands there)", "holds its messages back and sends them every 700 ms, from 7.5 s", "says nothing more from 7.5 s (pedal down on its screen)",
                "its browser hangs for 1.5 s at 7.5 s"};
        double honest = Double.NaN;
        for (int k = 0; k < names.length; k++) {
            Scene sc = pile(new double[] {60, 60, 60, 60}, k == 1 ? t -> 0 : FOURTH);
            if (k == 1) {
                // (standing bumper to bumper behind car 2 from the start)
                sc.rig.server.car(4).sim.load(Bench.car(new Bench.World(), 0, Z2 + 2 * Bench.NOSE + 0.1, Math.PI).save());
            } else if (k == 2) {
                sc.c[3].burstFrom = 7.5;
                sc.c[3].burst = 0.7;
            } else if (k == 3) {
                sc.c[3].muteAt = 7.5;
            } else if (k == 4) {
                sc.c[3].hitchAt = 7.5;
                sc.c[3].hitchLen = 1.5;
            }
            sc.run(15);
            double mid = 0;
            for (int i = 1; i <= 3; i++) {
                mid += Rig.at(sc.rig.authority.get(i), 8.9)[1] / 3;
            }
            if (k == 0) {
                honest = mid;
            }
            double freeze = Math.max(sc.freeze(1, 6, 9), Math.max(sc.freeze(2, 6, 9), sc.freeze(3, 6, 9)));
            int corr = sc.c[0].corrections + sc.c[1].corrections + sc.c[2].corrections;
            out(f("| %s | %.2f | %+.2f | %d | %.0f | %d | %.2f / %.2f / %.2f | %d / %d |", names[k], sc.sizeAt(1, 4), mid - honest, sc.rig.server.jointLateSteps, freeze * 1000, corr, sc.own(1, 2, 13), sc.own(2, 2, 13),
                    sc.own(3, 2, 13), sc.rig.server.jointsBegun, sc.rig.server.jointsLeft));
            String what = "pile of four, car 4's driver " + names[k];
            // (a group waits for a late driver's inputs at most shoveWaitMs, 400 ms, behind real time, like a pair)
            assertTrue(freeze <= 0.4, what + ": the others are never frozen: " + freeze);
            if (k != 1) {
                assertTrue(!Double.isNaN(sc.sizeAt(1, 4)), what + ": four in one simulation");
            }
            for (int i = 1; i <= 3; i++) {
                bar(what + ": own car " + i, sc.own(i, 2, 14), ownBar(60), 1.0, "the late driver's inputs arrive after the group has gone on without them: one replay on every screen when they do.");
            }
        }
        out("");
    }

    @Test void aModifiedClientInAGroup() {
        out("### A modified client in a group of three (cars 1 and 2 nose to nose on 100 %, car 3 pushes behind car 1 from 3 s to 10 s; ping 60; car 3's client is modified from 5 s)");
        out("");
        out("| car 3's client | cars 1-3 midpoint at 10 s (blocks) | against honest | fastest the server's car 3 went (m/s) | corrections: 1 / 2 / 3 | messages dropped | car 3 still in the simulation at 9 s |");
        out("|---|---|---|---|---|---|---|");
        String[] names = {"honest", "claims states: its car 30 blocks on, every 100 ms", "car clock ×1.5", "engine ×2.5 in its own copy of the physics"};
        double honest = Double.NaN;
        for (int k = 0; k < names.length; k++) {
            double[][] place = {{0, 0, 0}, {0, Z2, Math.PI}, {0, -BACK, 0}};
            DoubleToIntFunction both = t -> t < 2 || t > 10 ? 0 : pedal(1);
            Scene sc = new Scene(new double[] {60, 60, 60}, place, new DoubleToIntFunction[] {both, both, t -> t < 3 || t > 10 ? 0 : pedal(1)});
            Rig.Client bad = sc.c[2];
            if (k == 1) {
                PhysCar far = Bench.car(new Bench.World(), 0, 30, 0);
                for (double t = 5; t < 10; t += 0.1) {
                    sc.rig.net.at(t, () -> {
                        CarCodec.StateMsg m = new CarCodec.StateMsg();
                        m.car = 3;
                        m.epoch = bad.pred.epoch;
                        m.seq = bad.pred.state().seq;
                        m.runs = 1;
                        m.runSteps[0] = 6;
                        m.runInputs[0] = pedal(1);
                        m.exact = far.save();
                        bad.send(CarCodec.state(m));
                    });
                }
            } else if (k == 2) {
                sc.rig.net.at(5, () -> bad.timeScale = 1.5);
            } else if (k == 3) {
                bad.cheatPower = 2.5;
            }
            sc.run(13);
            double mid = 0, fastest = 0;
            for (int i = 1; i <= 3; i++) {
                mid += Rig.at(sc.rig.authority.get(i), 10)[1] / 3;
            }
            List<Rig.Frame> au = sc.rig.authority.get(3);
            for (int i = 1; i < au.size(); i++) {
                if (au.get(i).t > au.get(i - 1).t + 1e-6 && au.get(i).t > 5) {
                    fastest = Math.max(fastest, Math.abs(au.get(i).z - au.get(i - 1).z) / Math.max(0.05, au.get(i).t - au.get(i - 1).t));
                }
            }
            if (k == 0) {
                honest = mid;
            }
            boolean in = sc.sizes.get(800)[2] == 3;
            out(f("| %s | %.2f | %+.2f | %.1f | %d / %d / %d | %d | %s |", names[k], mid, mid - honest, fastest, sc.c[0].corrections, sc.c[1].corrections, sc.c[2].corrections, sc.rig.server.dropped, in ? "yes" : "no"));
            String what = "group of three, car 3's client " + names[k];
            // towards +z is car 3's side winning: a modified client gains no ground over the honest run
            assertTrue(mid - honest < 1.0, what + ": gains no ground: " + (mid - honest));
            assertEquals(0, sc.c[0].corrections + sc.c[1].corrections, what + ": the honest drivers are not corrected");
        }
        out("");
    }

    @Test void costOfAGroupOfFour() {
        out("### What a group of four costs the server (ping 60, the pile of four; the server's whole car work, messages and ticks, per 50 ms tick)");
        out("");
        out("| what | server time per tick (µs) | physics steps per tick |");
        out("|---|---|---|");
        double[] per = new double[2], steps = new double[2];
        for (int pass = 0; pass < 3; pass++) {               // (the first pass warms the JIT; the last one is reported)
            for (int kind = 0; kind < 2; kind++) {
                // 0: four cars driving on their own, 20 blocks apart side by side; 1: the pile of four
                Scene sc;
                if (kind == 0) {
                    double[][] place = {{0, 0, 0}, {20, 0, 0}, {40, 0, 0}, {60, 0, 0}};
                    DoubleToIntFunction go = t -> t < 2 || t > 11 ? 0 : pedal(1);
                    sc = new Scene(new double[] {60, 60, 60, 60}, place, new DoubleToIntFunction[] {go, go, go, go});
                } else {
                    sc = pile(new double[] {60, 60, 60, 60}, FOURTH);
                }
                Scene s = sc;
                long[] n0 = new long[3];
                sc.rig.net.at(7.2, () -> {
                    n0[0] = s.rig.serverNanos;
                    n0[1] = s.rig.server.resimSteps;
                });
                sc.rig.net.at(8.7, () -> {
                    n0[0] = s.rig.serverNanos - n0[0];
                    n0[1] = s.rig.server.resimSteps - n0[1];
                });
                sc.run(9);
                per[kind] = n0[0] / 1000.0 / 30;
                steps[kind] = n0[1] / 30.0;
                if (kind == 1) {
                    assertEquals(4, sc.sizes.get(700)[0], "the pile is four in one simulation while it is measured");
                }
            }
        }
        out(f("| four cars driven apart from each other | %.0f | %.0f |", per[0], steps[0]));
        out(f("| four cars in one simulation | %.0f | %.0f |", per[1], steps[1]));
        out("");
        assertTrue(per[1] < 5000, "a group of four costs under a tenth of a tick: " + per[1] + " µs");
    }
}
