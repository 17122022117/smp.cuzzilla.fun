package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A touch is the driver's word only where the server's own cars are in contact, and only for what that contact can
 * do. Found by the live test (a client with an 8-block-stale picture of its neighbour "touched" it and drove off at
 * 16 m/s from rest, accepted): here a client claims exactly that, and it is corrected.
 */
class TouchClaimTest {
    /** Car 1 (driver 1) with car 2 (driver 2, touching nothing) gap blocks ahead of its bumper, both at rest. */
    private static Rig pair(double gap) {
        Rig rig = new Rig(11, new Bench.World());
        Rig.Client a = rig.client(1, 60, 0.3, 0), b = rig.client(2, 60, 0.3, 0);
        rig.car(1, 0, 0, 0);
        rig.car(2, 0, 2 * Bench.NOSE + gap, 0);
        a.start();
        b.start();
        rig.net.at(0.6, () -> {
            for (long p = 1; p <= 2; p++) {
                rig.server.watch(p, 1);
                rig.server.watch(p, 2);
            }
            rig.server.setDriver(2, 2, rig.ms());
        });
        return rig;
    }

    /**
     * From `from` on, driver 1's client says nothing honest: every frame it reports its car as a copy that left at
     * `speed` with the pedal down, in a world without car 2, naming car 2 as touched (or not).
     */
    private static void forge(Rig rig, double from, double speed, boolean nameContact) {
        rig.net.at(from - 0.3, () -> rig.server.setDriver(1, 1, rig.ms()));
        rig.net.at(from, () -> forgeNow(rig, speed, nameContact));
    }

    /** The same from this instant on, for 5 s. */
    private static void forgeNow(Rig rig, double speed, boolean nameContact) {
        Rig.Client a = rig.clients.get(1L);
        double from = rig.net.now;
        PhysCar[] fake = new PhysCar[1];
        int[] seq = new int[1];
        int gas = CarInput.pack(1, 0, 0, 0);
        a.muteAt = from;
        for (double t = from + 1e-4; t < from + 5; t += 1 / 60.0) {
            rig.net.at(t, () -> {
                CarServer.Car c = rig.server.car(1);
                if (fake[0] == null) {
                    fake[0] = Bench.client(new Bench.World(), Bench.sedan(), c.sim.save());
                    fake[0].engine(true);
                    CarView v = new CarView();
                    fake[0].view(v);
                    v.vz = speed;
                    fake[0].motion(v);
                    seq[0] = c.now.seq;
                }
                fake[0].step(gas);
                fake[0].step(gas);
                seq[0] += 2;
                CarCodec.StateMsg m = new CarCodec.StateMsg();
                m.car = 1;
                m.epoch = c.epoch;
                m.seq = seq[0];
                m.contact = nameContact ? 2 : 0;
                m.runs = 1;
                m.runSteps[0] = 2;
                m.runInputs[0] = gas;
                m.exact = fake[0].save();
                a.raw(CarCodec.state(m));
            });
        }
    }

    private static double fastest(Rig rig, int car, double from) {
        double v = 0;
        List<Rig.Frame> au = rig.authority.get(car);
        for (Rig.Frame f : au) {
            if (f.t >= from) {
                v = Math.max(v, Math.hypot(f.vx, f.vz));
            }
        }
        return v;
    }

    @Test void aKickFromACarThatStandsAtTheBumperIsCorrected() {
        for (double speed : new double[] {16, 6, 3}) {
            Rig rig = pair(0.02);
            forge(rig, 3, speed, true);
            double[] z0 = new double[1];
            rig.net.at(2.9, () -> z0[0] = rig.server.car(1).now.pz);
            rig.net.run(9);
            String what = "claims " + speed + " m/s from rest off the car at its bumper";
            assertTrue(rig.server.corrected >= 1, what + ": corrected");
            // the server's car is the one it simulates itself (the pedal the claims carry, against the car in front)
            assertTrue(Math.abs(rig.server.car(1).now.pz - z0[0]) < 0.3, what + ": the server's car stayed, moved " + (rig.server.car(1).now.pz - z0[0]));
            assertTrue(rig.server.car(1).now.pz < rig.server.car(2).now.pz - 2 * Bench.NOSE + 0.2, what + ": never through the car in front");
            assertEquals(0, rig.server.unsound);
        }
    }

    @Test void aTouchWithACarThatIsNotThereIsNotATouch() {
        Rig rig = pair(10);
        forge(rig, 3, 16, true);
        rig.net.run(9);
        assertTrue(rig.server.touchesRefused >= 1, "the claimed contact was not believed");
        assertTrue(rig.server.corrected >= 1);
        assertTrue(fastest(rig, 1, 3) < 16, "the server's car only does what the pedal does: " + fastest(rig, 1, 3));
    }

    @Test void theBoundIsWhatTheContactCanGive() {
        // (two drivers that are never made one simulation: the judged case, where a touch is the driver's word)
        // a car that really drives into the standing one and claims to come out of the touch at 30 m/s
        Rig rig = pair(12);
        rig.server.tune.shove = false;
        Rig.Client a = rig.clients.get(1L);
        a.script = t -> t > 1.5 ? CarInput.pack(1, 0, 0, 0) : 0;
        rig.net.at(1, () -> rig.server.setDriver(1, 1, rig.ms()));
        double[] at = {-1, 0, 0};
        for (double t = 1.5; t < 6; t += 1 / 60.0) {
            rig.net.at(t, () -> {
                CarServer.Car c = rig.server.car(1), o = rig.server.car(2);
                if (at[0] < 0 && o.now.pz - c.now.pz < 2 * Bench.NOSE + 0.3) {
                    at[0] = rig.net.now;
                    at[1] = c.now.speed();
                    at[2] = rig.server.corrected;
                    forgeNow(rig, 30, true);
                }
            });
        }
        rig.net.run(8);
        assertTrue(at[0] > 0 && at[1] > 5, "it reached the other car at speed: " + at[1]);
        assertEquals(0, rig.server.jointsBegun);
        assertTrue(rig.server.corrected > at[2], "30 m/s out of a touch at " + at[1] + " m/s is corrected");
        double fastest = fastest(rig, 1, at[0]);
        assertTrue(fastest < 2 * at[1] + 2, "the server's car never went faster than the touch can give: " + fastest + " after " + at[1]);
    }
}
