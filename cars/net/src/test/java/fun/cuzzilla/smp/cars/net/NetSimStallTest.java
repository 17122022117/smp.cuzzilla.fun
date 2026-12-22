package fun.cuzzilla.smp.cars.net;

import static fun.cuzzilla.smp.cars.net.Check.assertEquals;
import static fun.cuzzilla.smp.cars.net.Check.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleToIntFunction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

/**
 * The moments a random draw of jitter never lands on: one driver's link delivers nothing for 300 ms (both ways)
 * exactly when a joint simulation starts, at the impact, when it ends and the cars go back to their own drivers, and
 * when a third car comes into it. And the pedal floored the moment a car is placed, while it still settles on its
 * springs. Each stall row is run twice: once clean, to learn the instant, then with the stall on it.
 */
class NetSimStallTest {
    private static final List<String> OUT = new ArrayList<>();

    private static void out(String s) {
        OUT.add(s);
    }

    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    @AfterAll static void write() throws IOException {
        java.nio.file.Path p = Rig.report("cars-netsim-stall");
        Files.createDirectories(p.getParent());
        Files.write(p, OUT);
    }

    private static int pedal(double throttle) {
        return CarInput.pack(throttle, 0, 0, 0);
    }

    private static void stall(Rig.Client c, double at) {
        for (NetSim.Link l : new NetSim.Link[] {c.up, c.down}) {
            l.outageAt = at;
            l.outageLen = 0.3;
            l.outageEvery = 1e9;
        }
    }

    /** Two cars 16 blocks apart nose to nose, 100 % against 60 % from 2 s; at 6 s the first brakes and backs away, the other lifts. */
    private static NetSimLeanTest.Run crash(double ping, int who, double at) {
        double z2 = 2 * Bench.NOSE + 16;
        DoubleToIntFunction sa = t -> t < 2 ? 0 : t < 6 ? pedal(1) : t < 9 ? CarInput.pack(0, 1, 0, 0) : 0, sb = t -> t < 2 || t > 6 ? 0 : pedal(0.6);
        return NetSimLeanTest.run(ping, ping, 0, z2, Math.PI, sa, sb, 13, new Bench.World(), false, x -> {
            if (who > 0) {
                stall(who == 1 ? x.a : x.b, at);
            }
        });
    }

    @Test void aStallExactlyWhenItMatters() {
        out("### A 300 ms stall of one driver's link exactly when it matters (two cars 16 blocks apart nose to nose, 100 % against 60 % from 2 s, they meet at about 17 m/s; at 6 s the first brakes and backs away and the other lifts)");
        out("");
        out("| ping (both) | the stall | on | at (s) | corrections: one / other / server | joints begun / ended | deepest overlap (blocks) | own car, frame Δv excess (m/s): one, other | the other car on that screen: one, other |");
        out("|---|---|---|---|---|---|---|---|---|");
        for (double ping : new double[] {20, 60, 120, 250}) {
            NetSimLeanTest.Run clean = crash(ping, 0, 0);
            double hit = clean.rig.crashes.isEmpty() ? Double.NaN : clean.rig.crashes.get(0)[0];
            assertTrue(!Double.isNaN(clean.began) && !Double.isNaN(clean.ended) && !Double.isNaN(hit), "ping " + ping + ": the clean run has a start, a hit and an end");
            String[] names = {"none", "when the joint simulation starts", "at the impact", "when it ends (the hand-back)"};
            double[] at = {0, clean.began - 0.05, hit - 0.05, clean.ended - 0.05};
            for (int k = 0; k < names.length; k++) {
                for (int who = k == 0 ? 0 : 1; who <= (k == 0 ? 0 : 2); who++) {
                    NetSimLeanTest.Run r = k == 0 ? clean : crash(ping, who, at[k]);
                    double ownA = NetSimLeanTest.excess(r.a.drawn.get(1), r.a.body, 2, 12), ownB = NetSimLeanTest.excess(r.b.drawn.get(2), r.b.body, 2, 12);
                    double othA = NetSimLeanTest.excess(r.a.drawn.get(2), r.b.body, 2, 12), othB = NetSimLeanTest.excess(r.b.drawn.get(1), r.a.body, 2, 12);
                    out(f("| %.0f ms | %s | %s | %s | %d / %d / %d | %d / %d | %.3f | %.2f, %.2f | %.2f, %.2f |", ping, names[k], who == 0 ? "-" : who == 1 ? "the first driver" : "the second driver",
                            k == 0 ? "-" : f("%.2f", at[k]), r.a.corrections, r.b.corrections, r.rig.server.corrected, r.rig.server.jointsBegun, r.rig.server.jointsEnded, r.deepest, ownA, ownB, othA, othB));
                    String what = "stall " + names[k] + " on driver " + who + ", ping " + ping;
                    assertTrue(r.rig.server.car(1).now.finite() && r.rig.server.car(2).now.finite(), what);
                    assertTrue(r.deepest < 0.5, what + ": the two cars never sink into each other: " + r.deepest);
                    bars(what, ping, k == 0 ? 0 : 1, r.a.corrections + r.b.corrections + r.rig.server.corrected, Math.max(ownA, ownB), Math.max(othA, othB));
                }
            }
        }
        out("");
    }

    /**
     * What a row is held to. A link that is silent for 300 ms tells its driver about the other car, and the others
     * about its driver, 300 ms late: the bars are the clean link's for the clean rows and measured for the stalled.
     */
    private static void bars(String what, double ping, int stall, int corrections, double own, double other) {
        assertEquals(0, corrections, what + ": corrections");
        assertTrue(own < NetSimGroupTest.ownBar(ping), what + ": own car: " + own);
        assertTrue(other < (ping <= 60 ? OTHER[stall][0] : ping <= 120 ? OTHER[stall][1] : OTHER[stall][2]), what + ": the other car: " + other);
    }

    /**
     * The other car's picture, by ping (up to 60, 120, 250), worst of 10 draws plus a quarter. {no stall: the crash,
     * then the first driver brakes from full throttle and reverses at 6 s, which the other screen learns a ping late;
     * a stall in the pair; a stall as the third car comes in}.
     */
    static final double[][] OTHER = {{0.65, 1.0, 2.5}, {1.25, 1.6, 2.5}, {1.0, 1.5, 3.75}};

    @Test void aStallWhenAThirdCarComesIn() {
        out("### A 300 ms stall of one driver's link exactly when a third car comes into the simulation (the pile of three: cars 1 and 2 nose to nose on 100 %, car 3 arrives from 30 blocks at about 21 m/s)");
        out("");
        out("| ping (all) | the stall is on | at (s) | corrections | car 3 in at (s) | deepest overlap | own car: 1 / 2 / 3 | worst other car on a screen | cars 1, 2 restarted |");
        out("|---|---|---|---|---|---|---|---|---|");
        for (double ping : new double[] {20, 60, 120, 250}) {
            double[] p = {ping, ping, ping};
            NetSimGroupTest.Scene clean = NetSimGroupTest.pile(p, NetSimGroupTest.FOURTH);
            clean.run(15);
            double in = clean.sizeAt(3, 2);
            for (int who = 0; who <= 3; who += who == 0 ? 1 : 2) {         // nobody, driver 1 (a member), driver 3 (the one coming in)
                NetSimGroupTest.Scene sc = clean;
                if (who > 0) {
                    sc = NetSimGroupTest.pile(p, NetSimGroupTest.FOURTH);
                    stall(sc.c[who - 1], in - 0.05);
                    sc.run(15);
                }
                double worst = 0, own = 0;
                StringBuilder owns = new StringBuilder();
                for (int i = 1; i <= 3; i++) {
                    double o = sc.own(i, 2, 14);
                    own = Math.max(own, o);
                    owns.append(i > 1 ? " / " : "").append(f("%.2f", o));
                    for (int j = 1; j <= 3; j++) {
                        worst = i == j ? worst : Math.max(worst, sc.other(i, j, 2, 14));
                    }
                }
                boolean restarted = sc.epoch(1, 2.5) != sc.epoch(1, 8.5) || sc.epoch(2, 2.5) != sc.epoch(2, 8.5);
                out(f("| %.0f ms | %s | %s | %d | %.2f | %.3f | %s | %.2f | %s |", ping, who == 0 ? "nobody" : who == 1 ? "driver 1 (in the pair)" : "driver 3 (coming in)", who == 0 ? "-" : f("%.2f", in - 0.05),
                        sc.corrections(), sc.sizeAt(3, 2), sc.deepest, owns, worst, restarted ? "YES" : "no"));
                String what = "stall on driver " + who + " as car 3 comes in, ping " + ping;
                assertTrue(sc.deepest < 0.5, what + ": deepest overlap " + sc.deepest);
                assertTrue(!Double.isNaN(sc.sizeAt(3, 2)), what + ": car 3 comes in");
                if (who > 0) {
                    bars(what, ping, 2, sc.corrections(), own, worst);
                }
            }
        }
        out("");
    }

    @Test void flooredTheMomentTheCarIsPlaced() {
        out("### Floored the moment the car is placed (the cars appear at 0 s and get their drivers at 0.3 s; the pedals are down from 0.5 s, while the cars still settle on their springs and before the server knows the drivers' clocks)");
        out("");
        out("| ping: one / the other | start | corrections: one / other / server | hits judged | joint began at (s) | deepest overlap | own car, frame Δv excess (m/s): one, other | the other car on that screen: one, other |");
        out("|---|---|---|---|---|---|---|---|");
        String[] names = {"nose to nose, touching, 100 % against 60 %", "nose to nose, 16 blocks apart, 100 % against 60 %", "one car alone would be the grid: here 40 blocks apart, side by side (never meet)"};
        for (int k = 0; k < 3; k++) {
            for (double[] ping : new double[][] {{20, 20}, {60, 60}, {120, 120}, {250, 250}, {20, 250}}) {
                double z2 = k == 0 ? 2 * Bench.NOSE + 0.1 : k == 1 ? 2 * Bench.NOSE + 16 : 0;
                DoubleToIntFunction sa = t -> t < 0.5 || t > 8 ? 0 : pedal(1), sb = t -> t < 0.5 || t > 8 ? 0 : pedal(0.6);
                NetSimLeanTest.Run r = NetSimLeanTest.run(ping[0], ping[1], k == 2 ? 40 : 0, z2, k == 2 ? 0 : Math.PI, sa, sb, 12, new Bench.World(), false, null);
                double from = 0.5 + Math.max(ping[0], ping[1]) / 1000 + 0.2;
                double ownA = NetSimLeanTest.excess(r.a.drawn.get(1), r.a.body, from, 11), ownB = NetSimLeanTest.excess(r.b.drawn.get(2), r.b.body, from, 11);
                double othA = NetSimLeanTest.excess(r.a.drawn.get(2), r.b.body, from, 11), othB = NetSimLeanTest.excess(r.b.drawn.get(1), r.a.body, from, 11);
                out(f("| %.0f / %.0f ms | %s | %d / %d / %d | %d | %s | %.3f | %.2f, %.2f | %.2f, %.2f |", ping[0], ping[1], names[k], r.a.corrections, r.b.corrections, r.rig.server.corrected, r.rig.crashes.size(),
                        Double.isNaN(r.began) ? "-" : f("%.2f", r.began), r.deepest, ownA, ownB, othA, othB));
                String what = "floored at once, " + names[k] + ", ping " + ping[0] + "/" + ping[1];
                assertTrue(r.rig.server.car(1).now.finite() && r.rig.server.car(2).now.finite(), what);
                double slow = Math.max(ping[0], ping[1]);
                assertEquals(0, r.a.corrections + r.b.corrections + r.rig.server.corrected, what + ": corrections");
                assertTrue(Math.max(ownA, ownB) < (slow <= 60 ? 0.5 : 1.25), what + ": own car " + Math.max(ownA, ownB));
                assertTrue(Math.max(othA, othB) < (slow <= 60 ? 0.75 : 1.25), what + ": the other car " + Math.max(othA, othB));
            }
        }
        out("");
    }

}
