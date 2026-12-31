package fun.cuzzilla.smp.polish.core.race;

/**
 * The time a run on a drift map may take (docs/DRIFT-PLAN.md § The time limit): who isn't at the finish by then has scored nothing. It counts
 * from the car's first movement, in the car's own steps, so standing at the start takes none of it and a slow server never more than they drove. Pure.
 */
public final class DriftTime {
    public enum Now { WAITING, RUNNING, IN, OUT }

    /** The limit: this many times what the road takes at the car's own drift speed, and seconds on top (config race.drift-points.time). */
    public static final double FACTOR = 1.6, EXTRA = 10;
    /** No car is asked for more than this (b/s): with late hands the fast ones take longer than the slow ones, not shorter (measured 2026-12-29). */
    private static final double PACE = 16.5;
    /** Blocks from the start pose that are a movement. */
    private static final double MOVED = 0.5;

    /** Blocks from the start pose to the finish. */
    public static double way(BuiltTrack t) {
        BuiltTrack.Pose g = t.grid.isEmpty() ? t.resets.get(0) : t.grid.get(0);
        return t.gates(BuiltTrack.GateKind.FINISH).get(0).s() - t.nearestSample(g.x(), g.z()).s();
    }

    /** Seconds, in steps of five, rounded up; NaN: none ({@code factor} 0). */
    public static double limit(double way, double pace, double factor, double extra) {
        return factor > 0 ? Math.ceil((factor * way / Math.min(pace, PACE) + extra) / 5 - 1e-9) * 5 : Double.NaN;
    }

    /** Blocks that the way left must have grown by before a larger number is shown again. */
    private static final double BACK = 2;

    /**
     * The way left as it is shown, in steps of ten. {@code shown}: the number that stands there now (-1: none). In a bend the place along
     * the road of a car beside the middle line jumps back by up to 0.3 blocks from one stretch to the next (BuiltTrack.distanceAlong): the
     * number stays then. Who really drives back, or is put back, sees it grow.
     */
    public static long steps(long shown, double way) {
        long now = (long) Math.ceil(Math.max(0, way) / 10) * 10;
        return shown >= 0 && now > shown && way < shown + BACK ? shown : now;
    }

    private final double limit, finish;
    private Now now = Now.WAITING;
    private double firstX = Double.NaN, firstZ, from, last, before, taken;

    public DriftTime(double limit, double finish) {
        this.limit = limit;
        this.finish = finish;
    }

    /** One pose: the car's own seconds, its place, and how far along the road that is. */
    public Now pose(double seconds, double x, double z, double along) {
        if (now == Now.IN || now == Now.OUT) return now;
        if (Double.isNaN(firstX)) {
            firstX = x;
            firstZ = z;
        }
        if (now == Now.WAITING && Math.hypot(x - firstX, z - firstZ) >= MOVED) {
            now = Now.RUNNING;
            from = last;
        }
        if (now == Now.RUNNING) {
            boolean there = along >= finish;
            // the line counts when the car crossed it, between two poses, not when the next pose came
            double at = there && along > before ? last + (seconds - last) * Math.max(0, finish - before) / (along - before) : seconds;
            taken = at - from;
            if (limited() && taken > limit) now = Now.OUT;
            else if (there) now = Now.IN;
        }
        last = seconds;
        before = along;
        return now;
    }

    public boolean limited() { return !Double.isNaN(limit); }

    /** The car hasn't moved yet. */
    public boolean waiting() { return now == Now.WAITING; }

    /** Seconds; NaN: none. */
    public double limit() { return limit; }

    /** Seconds left; NaN: there is no limit. */
    public double left() { return Math.max(0, limit - taken); }

    /** Seconds from the first movement to the finish, or until now. */
    public double taken() { return taken; }
}
