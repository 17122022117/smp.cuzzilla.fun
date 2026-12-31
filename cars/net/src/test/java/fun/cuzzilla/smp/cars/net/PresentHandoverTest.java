package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A car drawn in the present changes hands: its driver gets out or falls silent, somebody else gets in, it is pushed, or
 * the one looking gets out. Every scene also runs with a page from before S_CLOCKS, which draws all others in the past:
 * the present may be no rougher than that, beyond what a firm stop is.
 */
class PresentHandoverTest {
    /** What driver 1 sees of a car: the worst change of its drawn speed in a frame, its worst step back, and how far off the server's car it ends. */
    private record Look(double jolt, double jump, double back, double real, double end) {
        @Override public String toString() {
            return String.format(Locale.ROOT, "jolt %.2f m/s, over true speed %.2f, back %.2f, the server's car itself %.2f in a report, at the end %.3f", jolt, jump, back, real, end);
        }
    }

    private static final int GAS = CarInput.pack(0.6, 0, 0, 0);

    /** Car 1 (ours) and car 2 drive abreast, ten blocks apart, car 2 a little ahead; what happens is up to {@code scene}. */
    private static Look see(boolean before, double ping, int car, double from, double to, Consumer<Rig> scene) {
        Rig rig = new Rig(29, new Bench.World());
        for (int i = 1; i <= 3; i++) {
            Rig.Client c = rig.client(i, ping, 0.3, 0.005);
            c.before19 = before;
            c.script = t -> t < 1 ? 0 : t < 11 ? GAS : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
        }
        rig.car(1, 0, 0, 0);
        rig.car(2, 10, 6, 0);
        rig.clients.values().forEach(Rig.Client::start);
        rig.net.at(0.6, () -> {
            for (int i = 1; i <= 3; i++) {
                for (int c = 1; c <= 3; c++) {
                    if (rig.server.car(c) != null) {
                        rig.server.watch(i, c);
                    }
                }
            }
            rig.server.setDriver(1, 1, rig.ms());
            rig.server.setDriver(2, 2, rig.ms());
        });
        scene.accept(rig);
        rig.net.run(22);
        List<Rig.Frame> d = rig.clients.get(1L).drawn.get(car), truth = rig.authority.get(car);
        double jolt = 0, jump = 0, back = 0, real = 0;
        for (int i = 1; i < truth.size(); i++) {
            Rig.Frame f = truth.get(i), g = truth.get(i - 1);
            if (g.t > from && f.t < to) {
                real = Math.max(real, Math.hypot(f.vx - g.vx, f.vz - g.vz));
            }
        }
        for (int i = 2; i < d.size(); i++) {
            Rig.Frame f = d.get(i), g = d.get(i - 1), h = d.get(i - 2);
            if (h.t < from || f.t > to) {
                continue;
            }
            double v = (f.z - g.z) / (f.t - g.t), w = (g.z - h.z) / (g.t - h.t), most = 0;
            for (double q = -0.4; q < 1.2; q += 0.05) {
                most = Math.max(most, Rig.at(truth, f.t - q)[4]);
            }
            jolt = Math.max(jolt, Math.abs(v - w));
            jump = Math.max(jump, v - most);
            back = Math.max(back, -v);
        }
        Rig.Frame last = d.get(d.size() - 1);
        CarView end = rig.server.car(car).now;
        return new Look(jolt, jump, back, real, Math.hypot(last.x - end.px, last.z - end.pz));
    }

    private static void hold(String what, int car, double from, double to, Consumer<Rig> scene) {
        hold(what, car, from, to, 2.5, scene);
    }

    /** {@code rolls}: a car that stopped while we saw it go on comes back no faster than this (m/s). */
    private static void hold(String what, int car, double from, double to, double rolls, Consumer<Rig> scene) {
        for (double ping : new double[] {20, 120, 300}) {
            Look old = see(true, ping, car, from, to, scene), now = see(false, ping, car, from, to, scene);
            String s = what + ", ping " + (int) ping + ": " + now + " (a page from before: " + old + ")";
            System.out.println("HANDOVER " + s);
            assertTrue(now.jolt < Math.max(1.6, old.jolt * 1.1), s);
            assertTrue(now.jump < Math.max(5, old.jump + 1), s);
            assertTrue(now.back < Math.max(rolls, old.back + 0.1), s);
            assertTrue(now.end < 0.05, s);
        }
    }

    @Test void theDriverGetsOutWhileItRolls() {
        hold("gets out", 2, 3, 21, r -> r.net.at(6, () -> r.server.setDriver(2, 0, r.ms())));
    }

    @Test void theDriversLineGoesDeadAndComesBack() {
        for (double dead : new double[] {0.7, 1.5, 4}) {
            // (four seconds: the server brakes the car hard, up to 6 blocks behind the picture)
            hold("dead for " + dead + " s", 2, 3, 21, dead > 2 ? 4 : 2.5, r -> r.net.at(5.999, () -> {
                r.clients.get(2L).deadFrom = 6;
                r.clients.get(2L).deadUntil = 6 + dead;
                r.clients.get(2L).deadSpread = 0.002;
            }));
        }
    }

    /**
     * The server brings a car to rest 2.5 s after its driver's last word. A watcher far away draws it a third of a second ahead of the news
     * and must know that moment itself: otherwise the car drove on 10 blocks too far on its screen and rolled back for four seconds.
     */
    @Test void aCarTheServerStopsDoesNotRollBack() {
        assertEquals(RemoteCar.TAKEOVER, new CarServer.Tuning().takeoverMs / 1000.0, 1e-9, "the guess and the server mean the same moment");
        for (int seed = 29; seed < 34; seed++) {
            Rig rig = new Rig(seed, new Bench.World());
            for (int i = 1; i <= 2; i++) {
                rig.client(i, 300, 0.3, 0.005).script = t -> t < 1 ? 0 : t < 11 ? GAS : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
            }
            rig.car(1, 0, 0, 0);
            rig.car(2, 10, 6, 0);
            rig.clients.values().forEach(Rig.Client::start);
            rig.net.at(0.6, () -> {
                for (int i = 1; i <= 2; i++) {
                    rig.server.watch(i, 1);
                    rig.server.watch(i, 2);
                    rig.server.setDriver(i, i, rig.ms());
                }
            });
            Rig.Client gone = rig.clients.get(2L);
            rig.net.at(5.999, () -> {
                gone.deadFrom = 6;
                gone.deadUntil = 30;
            });
            rig.net.run(18);
            double top = 0, back = 0, fast = 0;
            List<Rig.Frame> d = rig.clients.get(1L).drawn.get(2);
            for (int i = 1; i < d.size(); i++) {
                Rig.Frame f = d.get(i), g = d.get(i - 1);
                if (g.t > 6) {
                    top = Math.max(top, f.z);
                    back = Math.max(back, top - f.z);
                    fast = Math.max(fast, (g.z - f.z) / (f.t - g.t));
                }
            }
            String s = String.format(Locale.ROOT, "draw %d: rolls back %.1f blocks, at most %.1f m/s; ends %.2f off", seed, back, fast, Math.abs(d.get(d.size() - 1).z - rig.server.car(2).now.pz));
            System.out.println("HANDOVER stopped by the server, " + s);
            assertTrue(rig.server.car(2).now.atRest() && rig.server.takeovers > 0, "the server stopped it");
            assertTrue(back < 3 && fast < 2.5, s);
        }
    }

    @Test void somebodyElseTakesIt() {
        hold("another driver", 2, 3, 21, r -> {
            r.net.at(6, () -> r.server.setDriver(2, 0, r.ms()));
            r.net.at(7, () -> r.server.setDriver(2, 3, r.ms()));
        });
    }

    @Test void weGetOutAndInAgain() {
        hold("we get out", 2, 3, 21, r -> {
            r.net.at(5, () -> r.server.setDriver(1, 0, r.ms()));
            r.net.at(8, () -> r.server.setDriver(1, 1, r.ms()));
        });
    }

    /** Driver 2 pushes an empty car along in front of us; both are drawn at one instant, so neither is inside the other. */
    @Test void aPushedCar() {
        double z = 6 + NetSimCarsTest.bodies() + 0.1;
        hold("pushed", 3, 2, 21, r -> {
            r.car(3, 10, z, 0);
        });
        for (double ping : new double[] {20, 300}) {
            Rig[] rig = new Rig[1];
            see(false, ping, 3, 2, 21, r -> {
                rig[0] = r;
                r.car(3, 10, z, 0);
            });
            List<Rig.Frame> a = rig[0].clients.get(1L).drawn.get(2), b = rig[0].clients.get(1L).drawn.get(3);
            double inside = 0;
            for (Rig.Frame f : a) {
                if (f.t > 3 && f.t < 20) {
                    inside = Math.max(inside, NetSimCarsTest.bodies() - (Rig.at(b, f.t)[1] - f.z));
                }
            }
            System.out.println("HANDOVER pushed, ping " + ping + ": inside by " + inside);
            assertTrue(inside < 0.3, "ping " + ping + ": the pushed car is drawn " + inside + " inside the one that pushes it");
        }
    }
}
