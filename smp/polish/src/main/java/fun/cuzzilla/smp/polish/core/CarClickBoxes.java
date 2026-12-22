package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.net.M;

/**
 * Where a car's three click boxes go. A click box (a vanilla Interaction) is an upright box that grows upwards from its
 * position and never turns, while the car's body turns with the car: so the boxes are laid along the turned body's long
 * axis and each is sized and lowered to wrap the turned body there. On its wheels that is what it always was (as wide as
 * the body, from the body's bottom to a little over its roof, the end ones flush with its front and back); on its roof
 * or its side the boxes still sit on the car, where the first version put them at the body's turned "bottom" and they
 * stood in the air above an overturned car (nobody could click it at eye level; e2e 2026-12-23).
 */
public final class CarClickBoxes {
    private CarClickBoxes() {
    }

    /** Above the body's top: a click just over the roof line still counts. */
    public static final double OVER = 0.3;
    /** No click box is narrower than this. */
    public static final double MIN_WIDTH = 1.2;

    /** The result: the boxes' bottom middles (world), and the one width and height all three have. */
    public static final class Placed {
        public final double[][] at = new double[3][3];
        public double width, height;
    }

    /**
     * @param q   the car's turn (x, y, z, w)
     * @param p   the car's position (its centre of mass, world)
     * @param c   the body box's middle in the car's frame (left, up, forward from the centre of mass)
     * @param h   the body box's half sizes (across, up, along)
     */
    public static void place(double[] q, double[] p, double[] c, double[] h, Placed out) {
        double[] a = new double[3], u = new double[3], f = new double[3], m = new double[3];
        M.rotate(q[0], q[1], q[2], q[3], 1, 0, 0, a);
        M.rotate(q[0], q[1], q[2], q[3], 0, 1, 0, u);
        M.rotate(q[0], q[1], q[2], q[3], 0, 0, 1, f);
        // how far the body's cross-section (across x up) reaches sideways once turned: all of its width on its wheels or
        // roof, its height on its side
        double across = h[0] * flat(a[1]) + h[1] * flat(u[1]);
        // three boxes cover the length without a gap only if each is at least a third of it wide
        double half = Math.max(Math.max(MIN_WIDTH / 2, across), h[2] / 3);
        double reach = Math.max(0, h[2] - half);
        // how far a third of the turned body reaches up and down from its middle
        double tall = Math.abs(a[1]) * h[0] + Math.abs(u[1]) * h[1] + Math.abs(f[1]) * Math.min(h[2], half);
        for (int i = 0; i < 3; i++) {
            M.rotate(q[0], q[1], q[2], q[3], c[0], c[1], c[2] + (i - 1) * reach, m);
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
