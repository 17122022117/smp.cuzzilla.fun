package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The live test's stale push (test_carnet_live.py with SMP_CARNET_STALE=1), in the simulator. A driver's client is
 * handed an S_ADD of the car ahead from where it stood before both cars moved: its picture of that car is 2.5 blocks
 * BEHIND its own car's nose, in its own car. The car ahead has a driver who touches nothing. The pusher drives off at
 * full throttle for 3.5 s, then the handbrake. The server must correct the touch with a car that is not there, the two
 * then join and push on, and the pusher's car is never through the car ahead (one live run of eight, under load: 10
 * corrections, a joint begun and ended, then the pusher 36 blocks past the other car; 2026-12-23).
 */
class NetSimStalePictureTest {
    private static byte[] addOf(List<byte[]> heard, int car) {
        for (byte[] m : heard) {
            Wire.In in = new Wire.In(m);
            if (in.u8() == Net.S_ADD) {
                CarCodec.Add a = new CarCodec.Add();
                CarCodec.readAdd(in, a);
                if (a.car == car) {
                    return m;
                }
            }
        }
        throw new AssertionError("no S_ADD of car " + car);
    }

    private static void moveTo(Rig rig, int car, double z) {
        CarView v = new CarView();
        v.set(rig.server.car(car).now);
        v.pz = z;
        v.vx = v.vy = v.vz = 0;
        rig.server.teleport(car, v, rig.ms());
    }

    @ParameterizedTest(name = "rtt {0} ms, jitter {1}, loss {2}, the pusher frames hitch {3} s at {4} s, server stall {5} s")
    @CsvSource({
        "60, 0.3, 0, 0, 0, 0",
        "60, 0.3, 0.02, 0, 0, 0",
        "150, 0.5, 0.02, 0, 0, 0",
        "60, 0.3, 0, 0.4, 6.2, 0",
        "60, 0.3, 0, 0.8, 6.6, 0",
        "60, 0.3, 0, 0, 0, 0.4",
        "150, 0.5, 0.02, 0.6, 6.4, 0.3",
    })
    void aPusherWithAStalePictureNeverGoesThroughTheCarAhead(double rtt, double jitter, double loss, double hitch, double hitchAt, double stall) {
        push(rtt, jitter, loss, hitch, hitchAt, stall, false);
    }

    /**
     * The same, with a pusher's client that keeps its old picture of the car ahead as well, frozen where it stood
     * (a broken or modified client; every Rig client did this by mistake until 2026-12-24, which is how the row with the
     * 0.4 s hitch found it): every report it sends from the touch on is corrected, and the server's own runs of the
     * car (the re-simulated reports, the car while it waits for the answer) must still never put it in the car ahead.
     */
    @ParameterizedTest(name = "a ghost of the car ahead: rtt {0} ms, jitter {1}, loss {2}, the pusher frames hitch {3} s at {4} s, server stall {5} s")
    @CsvSource({
        "60, 0.3, 0, 0, 0, 0",
        "60, 0.3, 0, 0.4, 6.2, 0",
        "150, 0.5, 0.02, 0.6, 6.4, 0.3",
    })
    void aPusherThatKeepsAGhostOfTheCarAheadNeverGoesThroughIt(double rtt, double jitter, double loss, double hitch, double hitchAt, double stall) {
        push(rtt, jitter, loss, hitch, hitchAt, stall, true);
    }

    private static void push(double rtt, double jitter, double loss, double hitch, double hitchAt, double stall, boolean ghost) {
        Rig rig = new Rig(23, new Bench.World());
        Rig.Client a = rig.client(1, rtt, jitter, loss), b = rig.client(2, rtt, jitter, loss);
        a.keepsOldPictures = ghost;
        rig.car(1, 0, 0, 0);
        rig.car(2, 0, 2 * Bench.NOSE + 8, 0);                    // 8 blocks ahead of its bumper, as the live test places them
        List<byte[]> heard = new ArrayList<>();
        rig.taps.put(1L, heard);
        a.start();
        b.start();
        rig.net.at(0.6, () -> {
            for (long p = 1; p <= 2; p++) {
                rig.server.watch(p, 1);
                rig.server.watch(p, 2);
            }
        });
        // the first push of the live test left them nose to tail 10.5 and 6.7 blocks on
        rig.net.at(1.5, () -> {
            moveTo(rig, 1, 10.5);
            moveTo(rig, 2, 10.5 + 2 * Bench.NOSE + 0.05);
        });
        // asleep; then the driver who touches nothing gets in, and the pusher's (new) client is handed the old S_ADD
        rig.net.at(4.5, () -> rig.server.setDriver(2, 2, rig.ms()));
        rig.net.at(5.4, () -> a.receive(addOf(heard, 2)));
        rig.net.at(5.5, () -> rig.server.setDriver(1, 1, rig.ms()));
        a.script = t -> t < 6 ? 0 : t < 9.5 ? CarInput.pack(1, 0, 0, 0) : CarInput.pack(0, 0, 0, CarInput.HANDBRAKE);
        if (hitch > 0) {
            a.hitchAt = hitchAt;
            a.hitchLen = hitch;
        }
        if (stall > 0) {
            rig.stallAt = 6.3;
            rig.stallLen = stall;
        }
        double[] worst = {Double.MAX_VALUE};
        for (double t = 5.5; t < 16; t += 0.05) {
            rig.net.at(t, () -> worst[0] = Math.min(worst[0], rig.server.car(2).now.pz - rig.server.car(1).now.pz));
        }
        rig.net.run(16);
        double z1 = rig.server.car(1).now.pz, z2 = rig.server.car(2).now.pz;
        System.out.printf("STALE PUSH%s rtt %.0f loss %.2f hitch %.1f@%.1f stall %.1f: pusher %.2f, ahead %.2f, closest gap %.2f (noses %.2f),"
                + " corrected %d, touches refused %d, joints %d/%d%n", ghost ? " (ghost)" : "", rtt, loss, hitch, hitchAt, stall, z1 - 10.5, z2 - 10.5 - 2 * Bench.NOSE,
                worst[0], 2 * Bench.NOSE, rig.server.corrected, rig.server.touchesRefused, rig.server.jointsBegun, rig.server.jointsEnded);
        assertTrue(worst[0] > 2 * Bench.NOSE - 0.5, "the pusher's car never in the car ahead: closest centre gap " + worst[0]);
        assertTrue(z1 < z2, "never through it: pusher at " + z1 + ", the car ahead at " + z2);
        assertTrue(z2 - (10.5 + 2 * Bench.NOSE) > 3, "and the push went on: the car ahead moved " + (z2 - 10.5 - 2 * Bench.NOSE));
        assertEquals(0, rig.server.unsound);
    }
}
