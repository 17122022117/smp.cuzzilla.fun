package fun.cuzzilla.smp.cars.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A driver whose client did not know the car when the wheel was handed over, or lost it (S_REMOVE) while seated: the
 * host shows it the car again and hands the wheel over again ({@link CarServer#redrive}), and it drives on. Racing's
 * e2e (2026-12-23) found the first: a car placed ~1100 blocks away and the driver seated at once got S_DRIVE before
 * Paper tracked the car for them; their client dropped it (a car it did not know) and sat with no wheel while the server
 * kept them as the driver. The real client ({@link CarClient}) on the real server, the messages handed over by hand.
 */
class RedriveTest {
    private static final int GAS = CarInput.pack(1, 0, 0, 0);

    private final Rig rig = new Rig(3, new Bench.World());
    private final List<byte[]> got = new ArrayList<>();
    private final CarClient client = new CarClient(new Bench.World());
    private double t;
    private long nextTick;
    /** The furthest the driver's picture of the car moved in one frame, over the frames of {@link #run}. */
    private double maxStep;

    RedriveTest() {
        rig.taps.put(7L, got);
        rig.car(1, 0, 0, 0);
        rig.server.receive(7, client.hello(), 0);
    }

    /** The client renders at 60 fps with {@code input} down until {@code until} s; the server ticks at 20 Hz. */
    private void run(double until, int input) {
        for (; t < until; t += 1 / 60.0) {
            long ms = Math.round(t * 1000);
            while (nextTick <= ms) {
                rig.server.tick(nextTick);
                nextTick += 50;
            }
            List<byte[]> in = new ArrayList<>(got);
            got.clear();
            for (byte[] m : in) {
                client.receive(m, t);
            }
            for (byte[] m : new ArrayList<>(client.frame(t, input))) {
                rig.server.receive(7, m, ms);
            }
            CarView v = client.view(1);
            if (v != null && !Double.isNaN(lastX)) {
                maxStep = Math.max(maxStep, Math.hypot(v.px - lastX, v.pz - lastZ));
            }
            lastX = v == null ? Double.NaN : v.px;
            lastZ = v == null ? Double.NaN : v.pz;
        }
    }

    private double lastX = Double.NaN, lastZ;

    private double speed() {
        CarView v = rig.server.car(1).now;
        return Math.hypot(v.vx, v.vz);
    }

    @Test void aDriverSeatedBeforeTheirClientKnewTheCarGetsTheWheelWithTheCar() {
        rig.server.setDriver(1, 7, 0);                   // seated at once: the host has not shown them the car yet
        run(0.5, GAS);
        assertEquals(0, client.driving(), "an S_DRIVE for a car it does not know is dropped");
        rig.server.watch(7, 1);                          // Paper tracks it for them: the host shows it
        run(1.0, GAS);
        assertEquals(0, client.driving(), "the car alone gives no wheel: this was the bug");
        rig.server.redrive(1, Math.round(t * 1000));     // what the host does when it shows a driver their car
        run(4.0, GAS);
        assertEquals(1, client.driving(), "the wheel");
        assertTrue(speed() > 8, "the server's car went with the pedal: " + speed());
        assertEquals(1, rig.server.redrives);
        assertEquals(0, rig.server.unsound);
    }

    @Test void aDriverUntrackedAndTrackedAgainAtSpeedDrivesOn() {
        rig.server.watch(7, 1);
        rig.server.setDriver(1, 7, 0);
        run(3.0, GAS);
        assertEquals(1, client.driving());
        double before = speed();
        assertTrue(before > 8, "at speed: " + before);
        double frame = maxStep;                          // the largest frame-to-frame step while it drove
        rig.server.unwatch(7, 1);                        // REMOVE ...
        rig.server.watch(7, 1);                          // ... ADD (and the host's seats), then the wheel again
        rig.server.redrive(1, Math.round(t * 1000));
        maxStep = 0;
        run(4.0, GAS);
        assertTrue(maxStep < frame + 0.25, "the driver's picture does not jump: " + maxStep + " a frame (driving: " + frame + ")");
        run(5.0, GAS);
        assertEquals(1, client.driving(), "still driving");
        assertTrue(speed() > before, "the pedal still works: " + before + " -> " + speed());
        assertEquals(0, rig.server.unsound);
    }
}
