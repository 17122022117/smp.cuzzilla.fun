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

    /** One-way delay of the link (s), both ways. */
    private double oneWay;
    private final List<double[]> down = new ArrayList<>(), up = new ArrayList<>();      // {arrives at, index}
    private final List<byte[]> downMsg = new ArrayList<>(), upMsg = new ArrayList<>();
    /** The server's car speed at each of its ticks: {t, speed}. */
    private final List<double[]> speeds = new ArrayList<>();

    /** The client renders at 60 fps with {@code input} down until {@code until} s; the server ticks at 20 Hz. */
    private void run(double until, int input) {
        for (; t < until; t += 1 / 60.0) {
            long ms = Math.round(t * 1000);
            while (nextTick <= ms) {
                rig.server.tick(nextTick);
                speeds.add(new double[] {nextTick / 1000.0, speed()});
                nextTick += 50;
            }
            for (byte[] m : got) {
                down.add(new double[] {t + oneWay});
                downMsg.add(m);
            }
            got.clear();
            while (!down.isEmpty() && down.get(0)[0] <= t + 1e-9) {
                down.remove(0);
                client.receive(downMsg.remove(0), t);
            }
            for (byte[] m : new ArrayList<>(client.frame(t, input))) {
                up.add(new double[] {t + oneWay});
                upMsg.add(m);
            }
            while (!up.isEmpty() && up.get(0)[0] <= t + 1e-9) {
                up.remove(0);
                rig.server.receive(7, upMsg.remove(0), ms);
            }
            CarView v = client.view(1);
            if (v != null && !Double.isNaN(lastX)) {
                maxStep = Math.max(maxStep, Math.hypot(v.px - lastX, v.pz - lastZ));
            }
            lastX = v == null ? Double.NaN : v.px;
            lastZ = v == null ? Double.NaN : v.pz;
        }
    }

    /** The smallest gain of the server's car speed from one tick to the next between t0 and t1 (s): one step of the pedal. */
    private double leastGain(double t0, double t1) {
        double least = Double.MAX_VALUE;
        for (int i = 1; i < speeds.size(); i++) {
            if (speeds.get(i)[0] > t0 && speeds.get(i)[0] <= t1) {
                least = Math.min(least, speeds.get(i)[1] - speeds.get(i - 1)[1]);
            }
        }
        return least;
    }

    /** The largest drop of the server's car speed from one tick to the next between t0 and t1 (s), under full throttle. */
    private double worstDrop(double t0, double t1) {
        double worst = 0;
        for (int i = 1; i < speeds.size(); i++) {
            if (speeds.get(i)[0] > t0 && speeds.get(i)[0] <= t1) {
                worst = Math.max(worst, speeds.get(i - 1)[1] - speeds.get(i)[1]);
            }
        }
        return worst;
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

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(doubles = {0, 0.03, 0.125})
    void aDriverUntrackedAndTrackedAgainAtSpeedDrivesOn(double oneWay) {
        this.oneWay = oneWay;
        rig.server.watch(7, 1);
        rig.server.setDriver(1, 7, 0);
        run(3.0, GAS);
        assertEquals(1, client.driving());
        double before = speed();
        assertTrue(before > 8, "at speed: " + before);
        double frame = maxStep;                          // the largest frame-to-frame step while it drove
        double dropBefore = worstDrop(1.0, 3.0);         // what full throttle does anyway (shifts), a second before
        double step = leastGain(2.0, 3.0);               // the least one tick of full throttle adds at this speed
        double at = t;
        rig.server.unwatch(7, 1);                        // REMOVE ...
        rig.server.watch(7, 1);                          // ... ADD (and the host's seats), then the wheel again
        rig.server.redrive(1, Math.round(t * 1000));
        maxStep = 0;
        run(4.0, GAS);
        double dropAfter = worstDrop(at, at + 1.0);
        double gain = speed() - before;
        System.out.printf("REDRIVE ping %.0f ms: speed %.2f -> %.2f m/s a second later; worst tick-to-tick drop after %.3f m/s"
                + " (before, full throttle: %.3f; one tick of the pedal adds %.3f); picture step %.3f (driving %.3f)%n", oneWay * 2000, before, speed(), dropAfter, dropBefore, step, maxStep, frame);
        assertTrue(maxStep < frame + 0.25, "the driver's picture does not jump: " + maxStep + " a frame (driving: " + frame + ")");
        // The new epoch drops the old run's reports still on their way; the server coasts from the last one it took until
        // the new run's first report (up to a ping): a dip of less than one step of the pedal, never a lost second.
        assertTrue(dropAfter <= Math.max(dropBefore, step), "a speed dip of at most one step of the pedal: " + dropAfter + " m/s in a tick (a step adds " + step + ")");
        run(5.0, GAS);
        assertEquals(1, client.driving(), "still driving");
        assertTrue(speed() > before, "the pedal still works: " + before + " -> " + speed());
        assertEquals(0, rig.server.unsound);
    }
}
