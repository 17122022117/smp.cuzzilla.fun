package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.net.M;

/**
 * Where a car's click boxes go. A click box (a vanilla Interaction) is an upright square box that grows upwards from its
 * position and never turns, while the car's body turns with the car: so a row of boxes is laid along the turned body's
 * long axis and each is sized and lowered to wrap the turned body there. On its roof or its side the boxes still sit on
 * the car, where the first version put them at the body's turned "bottom" and they stood in the air above an overturned
 * car (nobody could click it at eye level; e2e 2026-12-23).
 *
 * <p>Squares can't cover the corners of a long body that stands off the grid: with three of them a look at the corner of
 * the longest car met the body 1.07 blocks before any box, so a click from arm's length did nothing (supervisor ruling
 * 2026-12-23: at most 0.4). So: as many boxes as the length needs ({@link #count}: no two further apart than
 * {@link #SPACE} box half-widths), and the end ones move out towards the body's ends the further it stands off the
 * grid ({@link #INSET}: flush with the ends on the grid, 0.6 of a half-width past flush at 45 degrees, where the body's
 * corners are furthest from the row). Measured over every car, heading and bearing (CarClickBoxesTest): 0.33 at most.
 *
 * <p>Which box was clicked means nothing: the seat rule looks at where the look meets the body's own box (CarNet.clicked).
 */
public final class CarClickBoxes {
    private CarClickBoxes() {
    }

    /** Above the body's top: a click just over the roof line still counts. */
    public static final double OVER = 0.3;
    /** No click box is narrower than this. */
    public static final double MIN_WIDTH = 1.2;

    /** Two neighbouring boxes are at most this many half-widths apart (1.25: they overlap by three eighths). */
    public static final double SPACE = 1.25;
    /** How far the end boxes move past flush at 45 degrees off the grid, in half-widths. */
    public static final double INSET = 0.6;

    /** How many boxes a body with these half sizes (across, up, along) has, whatever way it lies: its length on its wheels decides. */
    public static int count(double[] h) {
        double w = Math.max(MIN_WIDTH / 2, h[0]);
        return Math.max(2, (int) Math.ceil(2 * (h[2] - (1 - INSET) * w) / (SPACE * w)) + 1);
    }

    /** The result: the boxes' bottom middles (world), and the one width and height all of them have. */
    public static final class Placed {
        public final double[][] at;
        public double width, height;

        public Placed(int boxes) {
            at = new double[boxes][3];
        }
    }

    /**
     * @param q   the car's turn (x, y, z, w)
     * @param p   the car's position (its centre of mass, world)
     * @param c   the body box's middle in the car's frame (left, up, forward from the centre of mass)
     * @param h   the body box's half sizes (across, up, along)
     * @param out as many boxes as {@link #count} says for h
     */
    public static void place(double[] q, double[] p, double[] c, double[] h, Placed out) {
        int n = out.at.length;
        double[] a = new double[3], u = new double[3], f = new double[3], m = new double[3];
        M.rotate(q[0], q[1], q[2], q[3], 1, 0, 0, a);
        M.rotate(q[0], q[1], q[2], q[3], 0, 1, 0, u);
        M.rotate(q[0], q[1], q[2], q[3], 0, 0, 1, f);
        // how far the body's cross-section (across x up) reaches sideways once turned: all of its width on its wheels or
        // roof, its height on its side
        double across = h[0] * flat(a[1]) + h[1] * flat(u[1]);
        // how far the long axis stands off the grid: 0 along x or z, 1 at 45 degrees (sin of twice the angle)
        double level = f[0] * f[0] + f[2] * f[2];
        double off = level < 1e-9 ? 0 : 2 * Math.abs(f[0] * f[2]) / level;
        double ends = 1 - INSET * off;
        double half = Math.max(MIN_WIDTH / 2, across);
        // the count was made for the body on its wheels: lying on a narrower side, the boxes are widened until the row
        // has no gap (they then reach a little past the body's sides)
        if (n > 1) {
            half = Math.max(half, 2 * (h[2] - Math.min(half * ends, h[2])) / (n - 1) / SPACE);
        }
        double reach = h[2] - Math.min(half * ends, h[2]);
        // how far the turned body reaches up and down from its middle, within one box's length of it
        double tall = Math.abs(a[1]) * h[0] + Math.abs(u[1]) * h[1] + Math.abs(f[1]) * Math.min(h[2], half);
        for (int i = 0; i < n; i++) {
            double along = n == 1 ? 0 : -reach + 2 * reach * i / (n - 1);
            M.rotate(q[0], q[1], q[2], q[3], c[0], c[1], c[2] + along, m);
            out.at[i][0] = p[0] + m[0];
            out.at[i][1] = p[1] + m[1] - tall;
            out.at[i][2] = p[2] + m[2];
        }
        out.width = half * 2;
        out.height = tall * 2 + OVER;
    }

    /** The level part of a unit axis whose upward part is y. */
    private static double flat(double y) {
        return Math.sqrt(Math.max(0, 1 - y * y));
    }
}
