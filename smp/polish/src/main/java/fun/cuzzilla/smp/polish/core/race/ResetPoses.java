package fun.cuzzilla.smp.polish.core.race;

/**
 * Where a race car is put back (docs/RACING-PLAN.md § Car-game review, "Reset placement in races"): the track's reset
 * pose moved sideways to the edge of the road, off the racing line, so a car placed there is not in the way of the
 * cars coming through. The racing line runs on the outside into a bend, so the edge is the inside of what comes next:
 * the side the curvature over the next {@link #LOOK} blocks turns to (left + in BuiltTrack). The car's centre stays
 * {@code halfWidth} + {@link #MARGIN} inside the road's edge; if that point is not on the road (a kerb gap, a narrow
 * bit), the pose stays where the track put it. Height: the track's surface there.
 */
public final class ResetPoses {
    public static final double LOOK = 40, MARGIN = 0.5;

    private ResetPoses() {
    }

    public static BuiltTrack.Pose edge(BuiltTrack t, BuiltTrack.Pose reset, double halfWidth) {
        BuiltTrack.Sample at = t.nearestSample(reset.x(), reset.z());
        int n = t.samples.size(), i0 = t.samples.indexOf(at);
        double turn = 0, step = n > 1 ? Math.max(1e-6, (t.samples.get(n - 1).s() - t.samples.get(0).s()) / (n - 1)) : 1;
        for (int k = 0; k * step < LOOK; k++) {
            int i = i0 + k;
            if (i >= n) {
                if (t.spec.closed()) i -= n;
                else break;
            }
            turn += t.samples.get(i).curvature();
        }
        double side = turn >= 0 ? 1 : -1;                                  // +1: left (the inside of a left bend)
        double lateral = side * Math.max(0, at.width() / 2 - halfWidth - MARGIN);
        double x = reset.x() + at.hz() * lateral, z = reset.z() - at.hx() * lateral;
        if (lateral == 0 || !t.onTrack(x, z)) return reset;
        return new BuiltTrack.Pose(x, t.surfaceY(x, z), z, reset.yaw());
    }
}
