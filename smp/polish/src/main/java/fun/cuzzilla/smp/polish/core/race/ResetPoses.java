package fun.cuzzilla.smp.polish.core.race;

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
}
