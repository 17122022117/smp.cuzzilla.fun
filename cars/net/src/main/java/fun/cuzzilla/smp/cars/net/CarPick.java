package fun.cuzzilla.smp.cars.net;

/**
 * The box a click on a car is judged against, in the car's own frame about its centre of mass (x left, y up, z forward),
 * and the look's way into it (docs/CARS-PLAN.md § Driving client, "Clicking a car that drives past"). One definition for
 * both sides: the driving client picks a passing car against this box at the pose it draws (and sends the point it met
 * as {@code C_PICK}), the server checks that the point lies in it and seats by it; the server's own seat ray (a click
 * on a standing car's Interaction boxes) meets the same box. The body's box ({@link PhysCar#bodySpec}) reaching
 * {@link #BELOW} further down (the wheels and the sills under the body's lowest box).
 *
 * <p>Plain arithmetic only: the same answer in the JVM and in the browser (NetRulesTest's source rules).
 */
public final class CarPick {
    private CarPick() {
    }

    /** How far below the body's box a click still counts (the wheels under it). */
    public static final double BELOW = 0.4;
    /** A point this far outside the box still counts as in it (the wire carries 1/4096 block). */
    public static final double SLACK = 0.01;

    /** The pick box of a car whose body spec is {@code n} ({@link PhysCar#bodySpec}): lo and hi, 3 numbers each. */
    public static void box(CarSpec n, double[] lo, double[] hi) {
        lo[0] = n.cx - n.hx;
        lo[1] = n.cy - n.hy - BELOW;
        lo[2] = n.cz - n.hz;
        hi[0] = n.cx + n.hx;
        hi[1] = n.cy + n.hy;
        hi[2] = n.cz + n.hz;
    }

    /** The point lies in the box, give or take {@link #SLACK}. A point that is not a number lies nowhere. */
    public static boolean inside(double[] lo, double[] hi, double x, double y, double z) {
        if (!M.finite(x) || !M.finite(y) || !M.finite(z)) {
            return false;
        }
        return x >= lo[0] - SLACK && x <= hi[0] + SLACK && y >= lo[1] - SLACK && y <= hi[1] + SLACK
                && z >= lo[2] - SLACK && z <= hi[2] + SLACK;
    }

    /**
     * How far along the ray from (ox, oy, oz) with direction (dx, dy, dz) it enters the box (0 when it starts inside),
     * in units of the direction's length; -1 when it misses. All in the car's frame.
     */
    public static double ray(double ox, double oy, double oz, double dx, double dy, double dz, double[] lo, double[] hi) {
        double near = 0, far = Double.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            double o = i == 0 ? ox : i == 1 ? oy : oz, d = i == 0 ? dx : i == 1 ? dy : dz;
            if (!M.finite(o) || !M.finite(d)) {
                return -1;
            }
            if (Math.abs(d) < 1e-12) {                       // parallel to these faces: inside their slab or never
                if (o < lo[i] || o > hi[i]) {
                    return -1;
                }
                continue;
            }
            double a = (lo[i] - o) / d, b = (hi[i] - o) / d;
            if (a > b) {
                double t = a;
                a = b;
                b = t;
            }
            near = Math.max(near, a);
            far = Math.min(far, b);
            if (near > far) {
                return -1;
            }
        }
        return near;
    }

    /**
     * A look from the eye (world) along the unit direction (world) at a car at (px, py, pz) turned by (qx, qy, qz, qw):
     * the distance to where it enters the car's pick box, the point there in the car's frame into {@code at}; -1 when
     * it misses.
     */
    public static double look(double ex, double ey, double ez, double dx, double dy, double dz,
                              double px, double py, double pz, double qx, double qy, double qz, double qw,
                              double[] lo, double[] hi, double[] at) {
        double[] o = new double[3], r = new double[3];
        M.unrotate(qx, qy, qz, qw, ex - px, ey - py, ez - pz, o);
        M.unrotate(qx, qy, qz, qw, dx, dy, dz, r);
        double t = ray(o[0], o[1], o[2], r[0], r[1], r[2], lo, hi);
        if (t < 0) {
            return -1;
        }
        at[0] = o[0] + r[0] * t;
        at[1] = o[1] + r[1] * t;
        at[2] = o[2] + r[2] * t;
        return t;
    }

    /** The point (car frame) in the world, for a car at (px, py, pz) turned by q: into {@code out}. */
    public static void world(double x, double y, double z, double px, double py, double pz, double qx, double qy, double qz, double qw,
                             double[] out) {
        M.rotate(qx, qy, qz, qw, x, y, z, out);
        out[0] += px;
        out[1] += py;
        out[2] += pz;
    }
}
