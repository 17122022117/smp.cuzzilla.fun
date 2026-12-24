package fun.cuzzilla.smp.polish.core.race;

import java.util.function.IntFunction;

/**
 * Breaks an endless auto-reset loop (e2e run 7, 2026-12-23: 58 "stuck" resets, every one onto the same pose, the car
 * stuck again seconds later; a lost driver or a phone player holding a turn could do the same). A stuck reset asked
 * within {@link #WINDOW} s of the last stuck reset's placement, whose usual pose is (nearly) that same pose, goes one
 * reset pose farther back along the track; each further repeat one more. Any other reset, or a stuck one after the
 * window, starts over. Pure: the caller passes the time and the poses.
 */
public final class ResetLoop {
    /** Seconds after a stuck reset's placement in which another stuck reset counts as the same loop. */
    public static final double WINDOW = 15;
    /** Blocks: poses closer than this are "the same pose". */
    public static final double NEAR = 3;

    private double lastX = Double.NaN, lastZ = Double.NaN, lastAt = Double.NaN;
    private int back;

    /**
     * A stuck reset is asked at {@code now}: how many reset poses farther back than the usual one it goes.
     * {@code poseAt.apply(k)} is the pose {@code k} steps back ({x, z}), null when there is none that far back.
     */
    public int stuck(double now, IntFunction<double[]> poseAt) {
        if (Double.isNaN(lastAt) || now - lastAt > WINDOW) {
            back = 0;
            return back;
        }
        double[] p = poseAt.apply(back);
        if (p != null && Math.hypot(p[0] - lastX, p[1] - lastZ) < NEAR && poseAt.apply(back + 1) != null) back++;
        return back;
    }

    /** A reset was placed at x, z at {@code now}; {@code stuck}: it was a stuck reset (others start the loop over). */
    public void placed(double x, double z, double now, boolean stuck) {
        if (!stuck) {
            forget();
            return;
        }
        lastX = x;
        lastZ = z;
        lastAt = now;
    }

    public void forget() {
        lastX = lastZ = lastAt = Double.NaN;
        back = 0;
    }
}
