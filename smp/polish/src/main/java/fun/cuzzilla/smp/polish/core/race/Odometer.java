package fun.cuzzilla.smp.polish.core.race;

/**
 * How far one car really drove (the stats page's "distance raced"). Pure; one small sum per pose. It adds the way from pose to pose as
 * long as the car's own speed explains it: a car that was put somewhere else (a reset, the grid, a correction) starts again from there.
 */
public final class Odometer {
    /** Farther than its speed says by this factor, and this many blocks more: it was moved, it didn't drive. */
    static final double FACTOR = 1.5, SLACK = 0.5;

    private boolean have;
    private double t, x, z, speed, sum;

    /** A pose at {@code t} seconds; {@code counts} = at the wheel, free to go and on the track since the last one. */
    public void pose(double t, double x, double z, double speed, boolean counts) {
        if (have && t > this.t && counts) {
            double d = Math.hypot(x - this.x, z - this.z);
            if (d <= FACTOR * Math.max(speed, this.speed) * (t - this.t) + SLACK) sum += d;
        }
        have = true;
        this.t = t;
        this.x = x;
        this.z = z;
        this.speed = speed;
    }

    /** The car is put somewhere: the way there doesn't count. */
    public void lifted() {
        have = false;
    }

    /** The blocks driven since the last call. */
    public double take() {
        double d = sum;
        sum = 0;
        return d;
    }
}
