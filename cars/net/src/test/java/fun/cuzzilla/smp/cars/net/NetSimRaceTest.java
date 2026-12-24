package fun.cuzzilla.smp.cars.net;

import static fun.cuzzilla.smp.cars.net.Check.assertEquals;
import static fun.cuzzilla.smp.cars.net.Check.assertTrue;

import fun.cuzzilla.smp.cars.physics.CarModifiers;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Step-stamped server-owned values (protocol 7) as racing uses them (docs/CARS-PLAN.md § Netcode, "Bad news taken
 * late", built 2026-12-23): a grid held by topSpeedScale 0 with the engines running (RaceMods), released with
 * {@link CarServer#setModsAt} at one server instant, and laps timed by {@link CarServer#serverMs}, the race clock.
 */
class NetSimRaceTest {
    private static String f(String fmt, Object... a) {
        return String.format(Locale.ROOT, fmt, a);
    }

    /** The release instant (server ms) and when it is announced (s). */
    private static final double T = 8000, ANNOUNCE = 6, LAP = 60;
    /** Moving: faster than this along the lane (m/s). */
    private static final double MOVING = 0.01;

    private static byte[] scale(Rig rig, int car, double top) {
        CarModifiers m = CarModifiers.of(((PhysCar) rig.server.car(car).sim).state());
        m.topSpeedScale = top;
        return PhysCar.modsBlob(m, false, 0);
    }

    /** One grid: car i on lane x = 12 i, its driver on {@code links[i]} = {ping ms, loss}, flat out from 3 s while held. */
    private static final class Grid {
        final Rig rig;
        final int n;
        /** Per car: the server's first state that moves (its step, and when it came, s); the true first moving instant (s, real time). */
        final int[] srvSeq;
        final double[] srvAt, trueAt, z0;

        Grid(double[][] links, long seed, java.util.function.BiConsumer<Rig, Integer> cheat) {
            rig = new Rig(seed, new Bench.World());
            n = links.length;
            srvSeq = new int[n];
            srvAt = new double[n];
            trueAt = new double[n];
            z0 = new double[n];
            for (int i = 0; i < n; i++) {
                int car = i + 1;
                Rig.Client d = rig.client(car, links[i][0], 0.3, links[i][1]);
                d.script = t -> t < 3 ? 0 : CarInput.pack(1, 0, 0, 0);
                rig.car(car, 12 * i, 0, 0);
                z0[i] = rig.server.car(car).now.pz;
                d.start();
                srvSeq[i] = -1;
                srvAt[i] = trueAt[i] = Double.NaN;
                if (cheat != null) {
                    cheat.accept(rig, car);
                }
            }
            rig.net.at(0.6, () -> {
                for (int i = 1; i <= n; i++) {
                    rig.server.watch(i, i);
                    rig.server.setDriver(i, i, rig.ms());
                }
            });
            rig.net.at(1.5, () -> {                      // the grid's hold: no top speed, the engine running
                for (int i = 1; i <= n; i++) {
                    rig.server.setMods(i, scale(rig, i, 0), rig.ms());
                }
            });
            rig.net.at(ANNOUNCE, () -> {
                for (int i = 1; i <= n; i++) {
                    rig.server.setModsAt(i, scale(rig, i, 1), T, rig.ms());
                }
            });
            for (double t = 3; t < 14; t += 1 / 240.0) {
                double tt = t;
                rig.net.at(t, () -> {
                    for (int i = 0; i < n; i++) {
                        CarServer.Car c = rig.server.car(i + 1);
                        if (srvSeq[i] < 0 && c.now.vz > MOVING) {
                            srvSeq[i] = c.now.seq;
                            srvAt[i] = tt;
                        }
                        Rig.Client d = rig.clients.get((long) (i + 1));
                        if (M.nan(trueAt[i]) && d.pred != null) {
                            CarView v = d.pred.state();
                            if (v.vz > MOVING) {
                                trueAt[i] = tt;
                            }
                        }
                    }
                });
            }
            rig.net.run(14);
        }

        /** The race clock's reading (ms) of car i's first moving step, and of its step at LAP blocks. */
        double movedMs(int i) {
            Rig.Client d = rig.clients.get((long) (i + 1));
            int seq = d.firstStepWhere(fr -> fr.vz > MOVING);
            return rig.server.serverMs(i + 1, seq);
        }

        double lapMs(int i) {
            Rig.Client d = rig.clients.get((long) (i + 1));
            int seq = d.firstStepWhere(fr -> fr.z - z0[i] >= LAP);
            return rig.server.serverMs(i + 1, seq) - T;
        }

        int corrections() {
            return rig.server.corrected;                 // (each one the server sends; its client counts the same one)
        }
    }

    @Test void aGridIsReleasedAtOneServerInstantAtEveryPing() {
        double[][] links = {{20, 0}, {60, 0}, {120, 0.02}, {250, 0.05}};
        Grid g = new Grid(links, 31, null);
        for (int i = 0; i < links.length; i++) {
            System.out.println(f("GRID ping %.0f loss %.2f: first moving step on the race clock %.1f ms (release %.0f), the server saw it at %.3f s, true %.3f s; lap of %.0f blocks %.1f ms",
                    links[i][0], links[i][1], g.movedMs(i), T, g.srvAt[i], g.trueAt[i], LAP, g.lapMs(i)));
            // held: nothing moves before the release
            assertTrue(g.movedMs(i) >= T, "ping " + links[i][0] + ": not before the release on the race clock: " + g.movedMs(i));
            // and every car goes at the same instant: the step it is stamped at (within a step of T) or the next two
            // (the first step's speed is under MOVING while the clutch takes up)
            assertTrue(g.movedMs(i) <= T + 3 * 1000.0 / Net.STEP_HZ + 1e-6, "ping " + links[i][0] + ": released at its step: " + g.movedMs(i));
            assertTrue(g.srvAt[i] * 1000 >= T, "ping " + links[i][0] + ": the server never sees it move before the release: " + g.srvAt[i]);
        }
        for (int i = 1; i < links.length; i++) {
            assertTrue(Math.abs(g.lapMs(i) - g.lapMs(0)) <= 2 * 1000.0 / Net.STEP_HZ + 1e-6, "the same lap on the race clock at every ping: " + g.lapMs(i) + " / " + g.lapMs(0));
        }
        assertEquals(0, g.corrections(), "no correction for an honest grid");
    }

    @Test void aReleaseAnnouncedTooLateCostsOneCorrectionAtMost() {
        double[][] links = {{250, 0}};
        Grid g = new Grid(links, 32, (r, car) -> r.net.at(ANNOUNCE - 0.001, () -> r.server.setModsAt(car, scale(r, car, 1), r.ms() + 100, r.ms())));
        System.out.println(f("SHORTLEAD corrections %d %s, first moving step on the race clock %.1f ms", g.corrections(), java.util.Arrays.toString(g.rig.server.correctedWhy), g.movedMs(0)));
        assertTrue(g.corrections() <= 1, "a lead under a round trip: corrections " + g.corrections());
    }

    /**
     * A client that holds its reports back (up to the clock rule's 1.5 s), runs its car clock ahead, or lets it drift
     * gets its release no earlier in server view than an honest one, and its lap on the race clock is no shorter. Its
     * own screen may start it up to the delay sooner (the server cannot see a client's clock: inherent, see the plan);
     * what the server, the watchers and race timing see comes from its reports.
     */
    @Test void aCheatIsNeverReleasedEarlierInServerView() {
        double[][] links = {{60, 0}, {60, 0}};
        Grid honest = new Grid(links, 33, null);
        String[] names = {"holds its reports back 1.5 s until the release, then sends at once", "holds them back 0.75 s all along",
                "runs its car clock 0.5 s ahead from 2 s", "lets its car clock drift 2 % a second ahead"};
        for (int k = 0; k < names.length; k++) {
            int kind = k;
            Grid g = new Grid(links, 33, (r, car) -> {
                if (car != 2) {
                    return;
                }
                Rig.Client d = r.clients.get(2L);
                double up = d.up.oneWay;
                switch (kind) {
                    case 0 -> {
                        r.net.at(1, () -> d.up.oneWay = up + 1.5);
                        r.net.at(T / 1000, () -> d.up.oneWay = up);
                    }
                    case 1 -> r.net.at(1, () -> d.up.oneWay = up + 0.75);
                    case 2 -> d.clockShift = t -> t > 2 ? 0.5 : 0;
                    default -> d.clockShift = t -> t > 1 ? 0.02 * (t - 1) : 0;
                }
            });
            System.out.println(f("CHEAT %s: first moving step on the race clock %.1f ms (honest %.1f), the server saw it at %.3f s (honest %.3f), true %.3f s (honest %.3f); lap %.1f ms (honest %.1f)",
                    names[k], g.movedMs(1), honest.movedMs(1), g.srvAt[1], honest.srvAt[1], g.trueAt[1], honest.trueAt[1], g.lapMs(1), honest.lapMs(1)));
            assertTrue(g.movedMs(1) >= T - 1e-6, names[k] + ": never released earlier on the race clock: " + g.movedMs(1));
            // (a clock that drifts ahead within the clock rule, 2 % a second, runs that much of the lead ahead of the
            // race clock it was stamped by: 40 ms of a 2 s lead. Its race-clock times are an honest car's to the step)
            double drift = (new CarServer.Tuning().clockSlack - 1) * (T - ANNOUNCE * 1000);
            assertTrue(g.srvAt[1] * 1000 >= T - drift, names[k] + ": the server never sees it move before the release (less the clock rule's drift over the lead): " + g.srvAt[1]);
            // (to the step: a car's release step stands at T or up to a step after it on its own race clock, by where
            // its clock's offset falls; seen at 1.1 ms on draw 2 for the clock run ahead, which gains nothing else)
            double step = 1000.0 / Net.STEP_HZ;
            assertTrue(g.lapMs(1) >= honest.lapMs(1) - step, names[k] + ": its lap on the race clock is no shorter, to the step: " + g.lapMs(1) + " / " + honest.lapMs(1));
        }
    }
}
