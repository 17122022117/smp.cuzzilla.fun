package fun.cuzzilla.smp.cars.net;

import static fun.cuzzilla.smp.cars.net.Check.assertEquals;
import static fun.cuzzilla.smp.cars.net.Check.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Cars that go through each other ({@link CarSpec#apart}, drift together): whatever a driver does to another car, both
 * drive as if alone, on the server and in both clients, with nothing to correct.
 */
class NetSimApartTest {
    private static final double[][] LINKS = {{60, 0}, {120, 0.02}, {250, 0.02}};

    /** Two driven cars; car 2 stands ahead of car 1 or comes towards it. {@code both} false: car 1 is alone in the world. */
    private static Rig drive(double[] link, boolean oncoming, boolean both, boolean apart) {
        Rig rig = new Rig(23, new Bench.World());
        Rig.Client a = rig.client(1, link[0], 0.3, link[1]), b = rig.client(2, link[0], 0.3, link[1]);
        // (flat out, then a hard turn with the handbrake: the slide is what a touch would cost)
        a.script = t -> t < 1 || t > 9 ? 0 : t < 5 ? CarInput.pack(1, 0, 0, 0) : CarInput.pack(1, 0, 0.8, CarInput.HANDBRAKE);
        b.script = t -> !oncoming || t < 1 || t > 9 ? 0 : CarInput.pack(1, 0, 0, 0);
        CarServer.Car one = rig.car(1, 0, 0, 0);
        one.spec.apart = apart;
        if (both) {
            rig.car(2, 0.3, oncoming ? 60 : 25, oncoming ? Math.PI : 0).spec.apart = apart;
        }
        a.start();
        b.start();
        rig.net.at(0.6, () -> {
            for (int car = 1; car <= (both ? 2 : 1); car++) {
                rig.server.watch(1, car);
                rig.server.watch(2, car);
                rig.server.setDriver(car, car, rig.ms());
            }
        });
        rig.net.run(11);
        return rig;
    }

    private static double z(Rig rig, int car) {
        return rig.server.car(car).now.pz;
    }

    @Test void theSceneReallyMeets() {
        for (boolean oncoming : new boolean[] {false, true}) {
            Rig r = drive(LINKS[0], oncoming, true, false);
            assertTrue(r.server.crashes + r.server.tows + r.server.jointsBegun > 0, "cars that touch meet here (oncoming " + oncoming + ")");
        }
    }

    @Test void apartCarsDriveAsIfAlone() {
        for (double[] link : LINKS) {
            for (boolean oncoming : new boolean[] {false, true}) {
                String what = "ping " + link[0] + " loss " + link[1] + (oncoming ? " oncoming" : " standing");
                Rig alone = drive(link, oncoming, false, true), r = drive(link, oncoming, true, true);
                assertEquals(0, r.server.crashes, what + ": no crash");
                assertEquals(0, r.server.tows, what + ": no push");
                assertEquals(0, r.server.jointsBegun, what + ": no joint simulation");
                assertEquals(0, r.server.corrected, what + ": nothing corrected");
                assertEquals(0, r.clients.get(1L).corrections + r.clients.get(2L).corrections, what + ": no client corrected");
                List<Rig.Frame> x = alone.clients.get(1L).body, y = r.clients.get(1L).body;
                assertTrue(x.size() > 300, what + ": it drove");
                Rig.Frame p = x.get(x.size() - 1), q = y.get(y.size() - 1);
                double off = Math.hypot(p.x - q.x, p.z - q.z);
                assertTrue(off < 0.01, what + ": the same line as alone, off by " + off);
                assertTrue(q.z > 30, what + ": it went through where the other was: " + q.z);
                if (!oncoming) {
                    assertTrue(Math.abs(z(r, 2) - 25) < 0.05, what + ": the standing car stayed: " + z(r, 2));
                }
            }
        }
    }

    /** They too are drawn where they are now: side by side at speed on slow lines, straight through each other, in no simulation together. */
    @Test void apartCarsAreDrawnInThePresent() {
        Rig rig = new Rig(29, new Bench.World());
        Rig.Client a = rig.client(1, 300, 0.1, 0), b = rig.client(2, 300, 0.1, 0);
        a.script = b.script = t -> t < 3 ? 0 : CarInput.pack(1, 0, 0, 0);
        rig.car(1, 0, 0, 0).spec.apart = true;
        rig.car(2, 4, 3, 0).spec.apart = true;
        a.start();
        b.start();
        rig.net.at(0.6, () -> {
            for (int car = 1; car <= 2; car++) {
                rig.server.watch(1, car);
                rig.server.watch(2, car);
                rig.server.setDriver(car, car, rig.ms());
            }
        });
        rig.net.run(10);
        assertTrue(rig.server.clocksSent > 20, "the clocks are told: " + rig.server.clocksSent);
        assertEquals(0, rig.server.jointsBegun, "no joint simulation");
        for (Rig.Client c : List.of(a, b)) {
            int other = c == a ? 2 : 1;
            List<Rig.Frame> drawn = c.drawn.get(other);
            Rig.Frame f = drawn.get(drawn.size() - 1);
            double[] true0 = Rig.at((other == 1 ? a : b).body, f.t);
            double off = Math.hypot(f.x - true0[0], f.z - true0[1]);
            assertTrue(c.remotes.get(other).inPresent() && off < 1.5, "car " + other + " drawn " + off + " from where it is");
        }
    }

    @Test void theFlagTravelsAndAnOlderMessageHasNone() {
        for (boolean apart : new boolean[] {false, true}) {
            CarCodec.Add a = new CarCodec.Add(), b = new CarCodec.Add();
            a.car = 7;
            a.model = "sedan";
            a.spec.apart = apart;
            Wire.In in = new Wire.In(CarCodec.add(a));
            assertEquals(Net.S_ADD, in.u8());
            CarCodec.readAdd(in, b);
            assertEquals(0, in.left());
            assertTrue(b.spec.apart == apart, "apart " + apart);
        }
        CarCodec.Add plain = new CarCodec.Add(), flagged = new CarCodec.Add();
        flagged.spec.apart = true;
        // a car that touches others is told as ever: a page from before the flag reads it, and one after it reads an older server
        assertEquals(CarCodec.add(plain).length + 1, CarCodec.add(flagged).length);
    }
}
