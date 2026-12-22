package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleToIntFunction;

/**
 * Two drivers leaning on each other (docs/CARS-PLAN.md § Netcode): the joint simulation on the server, both clients
 * predicting it, on the simulated network with the real physics core.
 */
class NetSimLeanTest {
    private static final List<String> OUT = new ArrayList<>();
    private static final double[][] PINGS = {{20, 20}, {60, 60}, {120, 120}, {250, 250}, {20, 250}};
    /** No frame of a car on a clean link changes its drawn velocity by more than this (m/s) unless something hit it. */
    private static final double SMOOTH = 1.0;

    private static void out(String line) {
        OUT.add(line);
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        Path p = Path.of("build/reports/cars-netsim-lean.md");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    /** One run: car 1 (driver a) at the origin facing +z, car 2 (driver b) placed by the scenario. */
    static final class Run {
        Rig rig;
        Rig.Client a, b, rider;
        double began = Double.NaN, ended = Double.NaN, deepest, longestFreeze;
        int hitsBefore;
        CarView endA, endB;
        double x2, z2;
    }

    interface Setup {
        void on(Run r);
    }

    static Run run(double pingA, double pingB, double x2, double z2, double yaw2, DoubleToIntFunction sa, DoubleToIntFunction sb, double until, Bench.World world,
            boolean rider, Setup setup) {
        Run r = new Run();
        r.rig = new Rig(41, world);
        r.a = r.rig.client(1, pingA, 0.3, 0);
        r.b = r.rig.client(2, pingB, 0.3, 0);
        r.a.script = sa;
        r.b.script = sb;
        r.x2 = x2;
        r.z2 = z2;
        r.rig.car(1, 0, 0, 0);
        r.rig.car(2, x2, z2, yaw2);
        r.a.start();
        r.b.start();
        if (rider) {
            r.rider = r.rig.client(3, 60, 0.3, 0);
            r.rider.start();
        }
        Rig rig = r.rig;
        rig.net.at(0.6, () -> {
            for (int car = 1; car <= 2; car++) {
                rig.server.watch(1, car);
                rig.server.watch(2, car);
                if (rider) {
                    rig.server.watch(3, car);
                }
            }
            rig.server.setDriver(1, 1, rig.ms());
            rig.server.setDriver(2, 2, rig.ms());
        });
        if (setup != null) {
            setup.on(r);
        }
        Collide.Contact c = new Collide.Contact();
        double[] lastMove = {1};
        for (double t = 1; t < until; t += 0.01) {
            double at = t;
            rig.net.at(t + 0.0001, () -> {
                CarServer.Car x = rig.server.car(1), y = rig.server.car(2);
                if (x == null || y == null) {
                    return;
                }
                if (Double.isNaN(r.began) && rig.server.jointsBegun > 0) {
                    r.began = at;
                    r.hitsBefore = rig.crashes.size();
                }
                if (Double.isNaN(r.ended) && rig.server.jointsEnded > 0) {
                    r.ended = at;
                }
                if (x.mode == CarServer.JOINT && y.mode == CarServer.JOINT && Collide.overlap(x.now, x.spec, y.now, y.spec, c)) {
                    r.deepest = Math.max(r.deepest, c.depth);
                }
            });
        }
        rig.net.run(until);
        r.endA = rig.server.car(1).now;
        r.endB = rig.server.car(2).now;
        // the longest the server's car 1 stood without news while a pedal was down (a frozen simulation)
        List<Rig.Frame> au = rig.authority.get(1);
        for (int i = 1; au != null && i < au.size(); i++) {
            if (au.get(i).t > 2 && au.get(i).t < until - 3) {
                r.longestFreeze = Math.max(r.longestFreeze, au.get(i).t - au.get(i - 1).t);
            }
        }
        return r;
    }

    private static double dv(List<Rig.Frame> fr, double from, double to) {
        return fr == null ? Double.NaN : NetSimCarsTest.dv(fr, from, to);
    }

    /** The worst frame-to-frame velocity change of a drawn car beyond what the car itself truly did around then (m/s). */
    static double excess(List<Rig.Frame> drawn, List<Rig.Frame> truth, double from, double to) {
        return drawn == null ? Double.NaN : Rig.compare(drawn, truth, from, to, 1 / 60.0).dvExcess;
    }

    private static int pedal(double throttle) {
        return CarInput.pack(throttle, 0, 0, 0);
    }

    @Test void leaning() {
        out("### Two drivers leaning on each other, pedals down from 2 s to 10 s (one simulation on the server, both clients predict it)");
        out("");
        out("| ping: one / the other | start | pedals | joint began, after the pedals (ms; negative: before) | hits judged before it | corrections: one / other / server | joints begun / ended | joint states as predicted / replayed: one, other | the pair's midpoint at 10 s, along the first car's way (blocks) | steps run on a late driver's last input | deepest overlap in the joint simulation (blocks) | own car on its driver's screen, frame Δv excess (m/s): one, other | the other car on that screen during the joint simulation: one, other | ... and after it (its picture goes back to the snapshots): one, other |");
        out("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|");
        // {kind, pedal a, pedal b}; kind 0 nose to nose touching, 1 nose to nose 3 blocks apart, 2 nose into the side (the
        // other on the brake), 3 nose into the side (the other on its pedal), 4 nose to nose from 8 blocks each (a crash first)
        double[][] kinds = {{0, 1, 1}, {0, 1, 0.6}, {0, 0.6, 1}, {2, 1, 1}, {3, 1, 0.6}, {1, 1, 0.6}, {4, 1, 1}, {4, 1, 0.6}};
        String[] starts = {"nose to nose, touching", "nose to nose, 3 blocks apart", "nose into the other's side, touching", "nose into the other's side, touching",
                "nose to nose, 16 blocks apart (they meet at ~18 m/s each)"};
        CarSpec s = PhysCar.netSpec(Bench.sedan());
        for (double[] kind : kinds) {
            int k = (int) kind[0];
            double[] mids = new double[PINGS.length];
            for (int pi = 0; pi < PINGS.length; pi++) {
                double[] ping = PINGS[pi];
                double gap = k == 1 ? 3 : k == 4 ? 16 : 0.1;
                boolean side = k == 2 || k == 3;
                double z2 = side ? Bench.NOSE + s.hx + gap : 2 * Bench.NOSE + gap;
                DoubleToIntFunction sa = t -> t < 2 || t > 10 ? 0 : pedal(kind[1]);
                DoubleToIntFunction sb = t -> t < 2 || t > 10 ? 0 : k == 2 ? CarInput.pack(0, kind[2], 0, 0) : pedal(kind[2]);
                Run r = run(ping[0], ping[1], 0, z2, side ? Math.PI / 2 : Math.PI, sa, sb, 14, new Bench.World(), false, null);
                double mid = (Rig.at(r.a.body, 10)[1] + Rig.at(r.b.body, 10)[1]) / 2 - z2 / 2;   // (each car where its own driver has it)
                mids[pi] = mid;
                double from = Math.max(r.began + 0.5, 1.5);
                double ownA = excess(r.a.drawn.get(1), r.a.body, from, 13), ownB = excess(r.b.drawn.get(2), r.b.body, from, 13);
                double end = Double.isNaN(r.ended) ? 13 : r.ended;
                double othA = excess(r.a.drawn.get(2), r.b.body, from, end), othB = excess(r.b.drawn.get(1), r.a.body, from, end);
                double backA = excess(r.a.drawn.get(2), r.b.body, end, 13), backB = excess(r.b.drawn.get(1), r.a.body, end, 13);
                out(f("| %.0f / %.0f ms | %s | %.0f %% / %s | %.0f | %d | %d / %d / %d | %d / %d | %d / %d, %d / %d | %.2f | %d | %.3f | %.2f, %.2f | %.2f, %.2f | %.2f, %.2f |", ping[0], ping[1],
                        starts[k], kind[1] * 100, k == 2 ? "brake" : f("%.0f %%", kind[2] * 100), (r.began - 2) * 1000, r.hitsBefore, r.a.corrections,
                        r.b.corrections, r.rig.server.corrected, r.rig.server.jointsBegun, r.rig.server.jointsEnded, r.a.pred.jointAgreed, r.a.pred.jointReplays, r.b.pred.jointAgreed, r.b.pred.jointReplays, mid, r.rig.server.jointLateSteps,
                        r.deepest, ownA, ownB, othA, othB, backA, backB));
                String what = starts[k] + " " + kind[1] + "/" + kind[2] + " ping " + ping[0] + "/" + ping[1];
                assertTrue(r.endA.finite() && r.endB.finite(), what);
                assertTrue(r.began > 0, what + ": the joint simulation began");
                assertEquals(0, r.a.corrections + r.b.corrections + r.rig.server.corrected, what + ": nobody is corrected");
                assertEquals(0, r.hitsBefore, what + ": nothing to judge: they meet in the one simulation");
                assertTrue(r.deepest < (k == 4 ? 0.35 : k == 1 ? 0.1 : 0.05), what + ": never into each other (a 36 m/s head-on closes 0.3 blocks a step): " + r.deepest);
                if (k != 4 && k != 1) {
                    assertTrue(ownA < SMOOTH && ownB < SMOOTH, what + ": one's own car is smooth: " + ownA + ", " + ownB);
                    assertTrue(othA < SMOOTH && othB < SMOOTH, what + ": so is the other on one's screen: " + othA + ", " + othB);
                    assertTrue(backA < 2.0 && backB < 2.0, what + ": and when its picture goes back to the snapshots: " + backA + ", " + backB);
                }
                if (k == 4 || k == 1) {   // (they meet at speed: the hit itself may be drawn up to a ping from its true moment)
                    assertTrue(Math.max(Math.max(ownA, ownB), Math.max(othA, othB)) < (Math.max(ping[0], ping[1]) > 200 ? 4 : 2.5), what + ": one hit, no second jolt: " + ownA + " " + ownB + " " + othA + " " + othB);
                }
                if ((k == 0 || k == 4) && kind[1] == kind[2]) {
                    assertTrue(Math.abs(mid) < 0.3, what + ": a standoff: " + mid);
                }
                if ((k <= 1 || k == 4) && kind[1] != kind[2]) {
                    assertTrue(mid * (kind[1] - kind[2]) > 5, what + ": the stronger pedal wins: " + mid);
                }
            }
            if (k <= 1 || k == 4) {
                for (double m : mids) {
                    assertTrue(Math.abs(m - mids[0]) <= (k == 4 ? 0.15 : 0.05) * Math.abs(mids[0]) + 0.3, starts[k] + ": the same result at every ping: " + m + " vs " + mids[0]);
                }
            }
        }
        out("");
    }
}
