package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fun.cuzzilla.smp.polish.core.race.Slipstream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Two in a close race, one or both far away: what each screen shows of the other ({@link RaceScene}). */
class RacePresentTest {
    private static final int DRAW = Integer.getInteger("cars.seed", 0);

    private static RaceScene scene(double ping1, double ping2, double gap, double swing) {
        RaceScene s = new RaceScene();
        s.seed = 101 + DRAW;
        s.ping1 = ping1;
        s.ping2 = ping2;
        s.gap = t -> gap + swing * Math.sin(t * 0.7);
        s.lane1 = s.lane2 = 0;
        return s;
    }

    /**
     * The bars (docs/CARS-PLAN.md § Netcode, "The others in the present"), the worst any single race may be: side by side
     * and half a second apart, both 300 ms away and one of them. Drawn in the past the other car was 9 to 16 blocks off.
     */
    @Test void theOtherCarIsDrawnWhereItIs() {
        for (double[] p : new double[][] {{300, 300}, {20, 300}}) {
            for (double gap : new double[] {4, 16}) {
                RaceScene.Result r = scene(p[0], p[1], gap, 3).run();
                for (RaceScene.Seen s : r.seen) {
                    String what = p[0] + "/" + p[1] + ", " + gap + " blocks apart: ";
                    assertTrue(s.alongP95 < 4, what + "drawn " + s.alongP95 + " ahead or behind");
                    assertTrue(s.sideP95 < 5, what + "drawn " + s.sideP95 + " to the side");
                    assertTrue(s.bursts <= 10, what + s.bursts + " bursts of speed a minute");
                    assertEquals(0, s.corrections, what + "the own car was put right");
                }
            }
        }
    }

    /** The same on a real track, its bends, barriers and every heading (over ±180° on each lap); in the past the other car leapt at up to 190 blocks/s. */
    @Test void theOtherCarIsDrawnWhereItIsOnTheCauldron() {
        for (double[] p : new double[][] {{300, 300}, {20, 300}}) {
            for (double gap : new double[] {0, 17}) {
                RaceScene s = scene(p[0], p[1], gap, gap == 0 ? 6 : 2.5);
                s.track = "cauldron";
                if (gap == 0) {
                    s.lane1 = 2.2;
                    s.lane2 = -2.2;
                }
                for (RaceScene.Seen e : s.run().seen) {
                    String what = "Cauldron, " + p[0] + "/" + p[1] + ", " + gap + " blocks apart: ";
                    assertTrue(e.alongP95 < 4, what + "drawn " + e.alongP95 + " ahead or behind");
                    assertTrue(e.sideP95 < 5, what + "drawn " + e.sideP95 + " to the side");
                    assertTrue(e.surge < 25, what + "leapt at " + e.surge + " blocks/s over any speed it had");
                }
            }
        }
    }

    /**
     * Half a second apart nobody can touch us, so nothing may move our car: a lost packet makes the far driver's keys late, and in
     * the joint simulation (which begins that early at 300 ms) the server went on with the old ones, up to 6 blocks beside the car.
     */
    @Test void nobodyNearSoNothingShovesOurCar() {
        int moved = 0;
        for (int draw = 0; draw < 4; draw++) {
            RaceScene s = scene(20, 300, 17, 2.5);
            s.seed += 10 * draw;
            s.track = "cauldron";
            RaceScene.Result r = s.run();
            Rig.Client c = r.rig.clients.get(2L);
            double last = -9;
            for (Rig.Frame f : c.drawn.get(2)) {
                double[] body = Rig.at(c.body, f.t);
                if (f.t > 12 && f.t < s.seconds - 1 && Math.hypot(f.x - body[0], f.z - body[1]) > 1.5) {
                    moved += f.t - last > 0.5 ? 1 : 0;
                    last = f.t;
                }
            }
        }
        assertTrue(moved <= 0, "our car was moved by more than 1.5 blocks " + moved + " times, with nobody near");
    }

    /** A line that says it is slower than it is gains nothing: the server's cars drive as they would have. */
    @Test void aLyingClockChangesNothingButAPicture() {
        double[][] end = new double[2][];
        double[] shown = new double[2];
        for (int k = 0; k < 2; k++) {
            double lie = 0.4 * k;
            RaceScene s = scene(40, 40, 60, 2);
            s.seconds = 30;
            s.tune = r -> r.net.at(0.001, () -> r.clients.get(2L).lieRtt = lie);
            RaceScene.Result r = s.run();
            CarView a = r.rig.server.car(1).now, b = r.rig.server.car(2).now;
            end[k] = new double[] {a.px, a.pz, b.px, b.pz};
            assertEquals(0, r.rig.server.jointsBegun, "too close: in a joint simulation the echo does count (theClocksTowALiarNoFurther)");
            shown[k] = r.seen[0].signed;
            assertEquals(0, r.seen[0].corrections, "the honest driver is put right for it");
        }
        for (int i = 0; i < 4; i++) {
            assertEquals(end[0][i], end[1][i], 1e-9, "the server's cars drove another race");
        }
        // 0.4 s claimed on top: half of it, at 31 m/s, is the most its picture can be ahead
        assertTrue(shown[1] - shown[0] < 0.2 * 36 + 0.5, "drawn " + (shown[1] - shown[0]) + " further ahead");
    }

    /** The race clock (start, splits, finish: CarServer.serverMs) is read from arrivals: a lie about the round trip moves it by nothing. */
    @Test void aLyingClockFinishesNoEarlier() {
        double[] at = new double[2];
        for (int k = 0; k < 2; k++) {
            double lie = 0.4 * k;
            RaceScene s = scene(40, 40, 34, 2);
            s.seconds = 20;
            s.tune = r -> {
                r.net.at(0.001, () -> r.clients.get(2L).lieRtt = lie);
                r.net.at(19, () -> at[lie > 0 ? 1 : 0] = r.server.serverMs(2, 2000));
            };
            s.run();
        }
        assertTrue(at[0] > 0, "no race clock: " + at[0]);
        // (its late echoes shift the line's random draws: 1 to 4 ms either way, for the honest driver as well; believed, the
        // lie would be worth 200)
        assertEquals(at[0], at[1], Net.STEP * 1000, "the lie moved its finish");
    }

    /**
     * The slipstream, fed as RaceGame.tow feeds it (the server's pose, taken on from the race clock). A lie about the round
     * trip does gain a little there, and did before S_CLOCKS: the joint simulation lines the cars up by it (CarServer.ranAt), and
     * an echo held back looks like a slow line. 0.4 s: 6 % more tow over ten races. The clocks add nothing to it.
     */
    @Test void theClocksTowALiarNoFurther() {
        double honest = towed(0, true), told = towed(0.4, true), untold = towed(0.4, false);
        assertTrue(honest > 100, "hardly towed, so this shows nothing: " + honest);
        assertTrue(told < untold + 0.06 * honest, "with the clocks told the lie is worth more: " + told + ", without " + untold);
        assertTrue(told < honest * 1.2, "the lie is worth " + told + " against " + honest);
    }

    /** Level x seconds in the slipstream of the one behind, whose echoes come {@code lie} seconds late. */
    private static double towed(double lie, boolean told) {
        return towed(120, r -> {
            if (!told) {
                r.server.tune.clocksMs = Integer.MAX_VALUE;
            }
            if (lie > 0) {
                r.net.at(0.001, () -> r.clients.get(2L).lieRtt = lie);
            }
        }, r -> { });
    }

    private static double towed(double ping, java.util.function.Consumer<Rig> how, java.util.function.Consumer<Rig> after) {
        double[] sum = new double[1];
        Slipstream wake = new Slipstream(Slipstream.Tow.SHIPPED);
        RaceScene s = scene(ping, ping, 16, 3);
        s.seconds = 40;
        s.tune = r -> {
            how.accept(r);
            for (double at = 5; at < 39; at += 0.05) {
                r.net.at(at, () -> {
                    List<Slipstream.Car> cars = new ArrayList<>();
                    for (int k = 1; k <= 2; k++) {
                        CarView v = r.server.car(k).now;
                        double late = Math.max(0, Math.min(0.4, r.net.now - r.server.serverMs(k, v.seq) / 1000));
                        cars.add(new Slipstream.Car("" + k, v.px + v.vx * late, v.py, v.pz + v.vz * late, v.vx, v.vz, 2.2));
                    }
                    wake.tick(cars, 0.05, (x, y) -> true);
                    sum[0] += wake.level("2") * 0.05;
                });
            }
        };
        after.accept(s.run().rig);
        return sum[0];
    }

    /** Who keeps its packets back on purpose (the server waits up to a second for keys while nobody can be reached) gets no more slipstream, no earlier clock, and moves nobody. */
    @Test void holdingPacketsBackGainsNothing() {
        double[] clock = new double[1];
        double honest = towed(40, r -> { }, r -> clock[0] = r.server.serverMs(2, 4000));
        assertTrue(honest > 100, "hardly towed, so this shows nothing: " + honest);
        for (double hold : new double[] {0.3, 0.6, 0.9}) {
            double got = towed(40, r -> r.net.at(0.001, () -> {
                r.clients.get(2L).burst = hold;
                r.clients.get(2L).burstFrom = 6;
            }), r -> {
                assertTrue(r.server.serverMs(2, 4000) > clock[0] - Net.STEP * 1000, "held back " + hold + " s: its race clock is earlier");
                assertEquals(0, r.clients.get(1L).corrections, "held back " + hold + " s: the honest driver was put right");
            });
            assertTrue(got < honest * 1.05, "held back " + hold + " s: " + got + " in the slipstream, honest " + honest);
        }
    }

    /** A line that dies for good in a joint simulation: the server's car is let coast and stops as it did when nobody waited a second for its keys. */
    @Test void aDeadLineStopsItsCarAsBefore() {
        double[] stopped = new double[2];
        for (int k = 0; k < 2; k++) {
            int at = k;
            RaceScene s = scene(40, 40, 16, 3);
            s.seconds = 40;
            double[] died = {-1};
            s.tune = r -> {
                r.server.tune.shoveRoomMs = at == 0 ? 0 : r.server.tune.shoveRoomMs;
                for (double t = 14; t < 39; t += 0.05) {
                    r.net.at(t, () -> {
                        Rig.Client c = r.clients.get(2L);
                        if (died[0] < 0 && r.server.jointSize(2) > 1) {
                            died[0] = c.deadFrom = r.net.now;
                            c.deadUntil = 1e6;
                        } else if (died[0] > 0 && stopped[at] == 0 && Math.hypot(r.server.car(2).now.vx, r.server.car(2).now.vz) < 1) {
                            stopped[at] = r.net.now - died[0];
                        }
                    });
                }
            };
            s.run();
            assertTrue(died[0] > 0, "never in a joint simulation, so this shows nothing");
            assertTrue(stopped[at] > 0, "its car drives on");
        }
        System.out.println("dead line: stopped after " + stopped[0] + " s without the longer wait, " + stopped[1] + " with it");
        assertEquals(stopped[0], stopped[1], 0.6, "the longer wait lets a dead driver's car drive on");
    }

    /** Door to door with one who lies: where the two end up is what it was before anybody was told the clocks. */
    @Test void aLyingClockWinsNothingInContactByThem() {
        double[] ahead = new double[2];
        for (int k = 0; k < 2; k++) {
            boolean told = k == 1;
            RaceScene s = scene(40, 40, 3, 2);
            s.lane1 = 1;
            s.lane2 = -1;
            s.seconds = 30;
            s.tune = r -> {
                if (!told) {
                    r.server.tune.clocksMs = Integer.MAX_VALUE;
                }
                r.net.at(0.001, () -> r.clients.get(2L).lieRtt = 0.4);
            };
            RaceScene.Result r = s.run();
            CarView a = r.rig.server.car(1).now, b = r.rig.server.car(2).now;
            ahead[k] = Math.hypot(a.px - b.px, a.pz - b.pz);
            System.out.printf(java.util.Locale.ROOT, "lying, clocks told %b: joints %d, corrections %d/%d, cars %.2f apart at the end%n", told, r.rig.server.jointsBegun, r.seen[0].corrections, r.seen[1].corrections, ahead[k]);
            assertTrue(r.rig.server.jointsBegun > 0, "they never met");
        }
        assertEquals(ahead[0], ahead[1], 0.5, "the clocks helped the liar");
    }

    /** All still at the countdown, then all at once. */
    @Test void theStart() {
        RaceScene s = scene(300, 300, 8, 0);
        s.from = 2;
        s.seconds = 9;
        RaceScene.Result r = s.run();
        for (int me = 1; me <= 2; me++) {
            List<Rig.Frame> d = r.rig.clients.get((long) me).drawn.get(3 - me);
            double first = Double.NaN, back = 0, jolt = 0;
            for (int i = 2; i < d.size(); i++) {
                Rig.Frame f = d.get(i), g = d.get(i - 1), h = d.get(i - 2);
                if (f.t < 2) {
                    continue;
                }
                double v = (f.z - g.z) / (f.t - g.t), w = (g.z - h.z) / (g.t - h.t);
                back = Math.min(back, v);
                if (f.t < 5) {
                    jolt = Math.max(jolt, Math.abs(v - w));
                }
                if (M.nan(first) && f.z - d.get(0).z > 0.5) {
                    first = f.t;
                }
            }
            assertTrue(back > -0.3, "driver " + me + " saw the other roll back at " + back);
            assertTrue(jolt < 3, "driver " + me + " saw a jolt of " + jolt);
            assertTrue(first > 3 && first < 4.6, "driver " + me + " saw the other go at " + first);
        }
    }
}
