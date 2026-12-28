package fun.cuzzilla.smp.polish.core.race;

import fun.cuzzilla.smp.cars.physics.CarState;

/**
 * Where a race car is put back (docs/RACING-PLAN.md § Car-game review, "Reset placement in races"): the track's reset
 * pose moved sideways to the road's edge farthest from the racing line there, so the car is not in the way of the cars
 * coming through. The racing line is the track's reference line (the bot's path, ref.json "line", only when its hash is
 * the built track's). The car's centre stays {@code halfWidth} + {@link #MARGIN} inside the road's edge. With no line,
 * or when that point isn't road, the pose stays where the track put it.
 */
public final class ResetPoses {
    public static final double MARGIN = 0.5;

    private ResetPoses() {
    }

    /**
     * A race car's own state as it is put on a pose (CarNet.place; the pose and the motion go with the teleport): on the
     * pose's springs, wheels stopped, in a forward gear with nothing armed. Whoever braked past standstill was in
     * reverse with its idle creep armed, and rolled backwards off the start on their own (2026-12-27). A brake still
     * held brakes first and finds reverse after the usual moment, like one just pressed. A car in first keeps all else.
     */
    public static void stand(CarState s, CarState pose) {
        System.arraycopy(pose.compression, 0, s.compression, 0, Math.min(s.compression.length, pose.compression.length));
        java.util.Arrays.fill(s.spin, 0);
        s.offWheels = 0;
        s.creep = false;
        s.reverseTimer = 0;
        if (s.gear != 1) {
            s.gear = 1;
            s.shiftTimer = 0;
            s.clutchLocked = false;                     // (as every gear change does)
        }
    }

    /** The reference line: its sideways offset from the centreline (blocks, + = left) at distance s along the track. */
    public interface Line {
        double lateral(double s);
    }

    /** A line sampled every {@code step} blocks from s = 0 (ref.json "line"); a circuit wraps, a sprint clamps. */
    public static Line sampled(double step, double[] lateral, boolean circuit) {
        return s -> {
            int n = lateral.length;
            double f = s / step;
            if (circuit) f = ((f % n) + n) % n;
            else f = Math.max(0, Math.min(n - 1, f));
            int i = (int) Math.floor(f);
            int j = circuit ? (i + 1) % n : Math.min(n - 1, i + 1);
            double u = f - i;
            return lateral[i] * (1 - u) + lateral[j] * u;
        };
    }

    public static BuiltTrack.Pose edge(BuiltTrack t, BuiltTrack.Pose reset, double halfWidth, Line line) {
        if (line == null) return reset;
        BuiltTrack.Sample at = t.nearestSample(reset.x(), reset.z());
        double room = Math.max(0, at.width() / 2 - halfWidth - MARGIN);
        if (room == 0) return reset;
        double lateral = line.lateral(at.s()) >= 0 ? -room : room;        // the far side from the line
        double x = at.x() + at.hz() * lateral, z = at.z() - at.hx() * lateral;
        if (!t.onTrack(x, z)) return reset;
        return new BuiltTrack.Pose(x, t.surfaceY(x, z), z, reset.yaw());
    }

    /**
     * The track's reset pose for a car whose last lap gate passed is {@code gateOrder} (Course index = BuiltTrack order):
     * the one just past the latest reset gate at or before it (resets sit after every {@code reset.each}-th lap gate,
     * never the finish). Null before the first reset gate (the caller uses the start).
     */
    public static BuiltTrack.Pose after(BuiltTrack t, int gateOrder) {
        BuiltTrack.Pose best = null;
        int k = 0;
        for (BuiltTrack.Gate g : t.gates) {
            if (g.order() < 0 || g.kind() == BuiltTrack.GateKind.FINISH || g.order() % t.spec.resetEach != 0) continue;
            if (k >= t.resets.size()) break;
            if (g.order() <= gateOrder) best = t.resets.get(k);
            k++;
        }
        return best;
    }

    /**
     * The reset pose {@code k} steps farther back than {@link #after} (ResetLoop): k = 0 is after's. Never back over
     * the line (a circuit's previous lap would confuse the lap's gates): none before the first reset pose (null).
     */
    public static BuiltTrack.Pose back(BuiltTrack t, int gateOrder, int k) {
        BuiltTrack.Pose usual = after(t, gateOrder);
        if (k <= 0 || usual == null) return usual;
        int i = t.resets.indexOf(usual) - k;
        return i >= 0 ? t.resets.get(i) : null;
    }

    /**
     * Where a flying lap starts on a circuit (the time trial's "restart lap · flying"): the reset pose nearest before the
     * line that is at least {@code minBack} blocks from it, so the car is up to speed when it crosses; the farthest one
     * when none is that far. Null on a track without resets.
     */
    public static BuiltTrack.Pose flying(BuiltTrack t, double minBack) {
        BuiltTrack.Pose best = null, far = null;
        double bestBack = Double.MAX_VALUE, farBack = -1;
        for (BuiltTrack.Pose p : t.resets) {
            double s = t.distanceAlong(p.x(), p.z());
            double back = t.spec.closed() ? t.length - s : -s;
            if (back <= 0) continue;
            if (back >= minBack && back < bestBack) {
                best = p;
                bestBack = back;
            }
            if (back > farBack) {
                far = p;
                farBack = back;
            }
        }
        return best != null ? best : far;
    }
}
