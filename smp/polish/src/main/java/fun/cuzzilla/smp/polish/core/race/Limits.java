package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayDeque;

/**
 * Track limits for one car (docs/RACING-PLAN.md § Timing and penalties). Pure. Off track = all four wheels outside
 * road + kerbs (a wheel on the kerb is on track). Being off track is no crime by itself (a slide onto the gravel only
 * costs time); what counts is the time it SAVED: when the car comes back, the stretch it skipped along the centreline
 * is compared with how long the reference takes for it (the track's reference lap for this car, else the car's own
 * pace just before it left). Saved more than {@code cutSeconds} = a cut.
 *
 * <p>The reference is scaled to the driver: a car slower than the reference over the last seconds on track would need
 * that much longer for the skipped stretch too (never scaled below 1: a car faster than the reference is judged by the
 * reference itself). Without it, anyone slower than the reference lap could cut a corner and gain real time unseen
 * (e2e 2026-12-23: a 12 b/s bot cut over the run-off, 1.45 s quicker, no cut).
 *
 * <p>A clipped edge is no return: the road's edge is jagged (whole blocks), so on the way off, or along it, a single wheel
 * touches a corner of it for a moment. One wheel, for no more than {@link #CLIP} blocks: the excursion goes on, at the pace
 * the car had when it left, and what its pieces saved is added up (the bit on the road counts for nothing). Before, such
 * a tick forgot the driver's pace, and a cut of 0.44 s passed as 1.27 s lost (e2e 2026-12-27). Two wheels back, or one
 * for longer, is a return; by time alone (0.5 s) it wouldn't do: clean drives along the edge became cuts (DECISIONS).
 *
 * <p>The session decides what a cut costs: an invalid lap in time trial; warnings, then a time penalty in a race.
 */
public final class Limits {
    /** Seconds the reference needs for {@code length} blocks along the centreline from {@code fromDist} (wrapping on a
     *  circuit); NaN = unknown. */
    public interface Reference {
        double seconds(double fromDist, double length);
    }

    /** A cut: when the car came back, the time it saved, and the stretch it skipped. */
    public record Cut(double time, double saved, double fromDist, double toDist) {
    }

    /** How far back the car's own pace is measured (seconds on track before it left). */
    static final double PACE_WINDOW = 3.0;
    /** Below this pace (blocks/s) the car's own pace says nothing (it was crawling or parked). */
    static final double MIN_PACE = 3.0;
    /** One wheel back on the road for at most this far (blocks; or for a single step, however fast): the edge, clipped. */
    static final double CLIP = 2;
    /** The most a reference is scaled up for a slow driver (a crawl isn't a pace to judge by). */
    static final double MAX_SCALE = 3.0;

    private final Course course;
    private final Reference reference;
    private final double cutSeconds;
    private boolean off;
    private double exitTime, exitDist;
    private double exitPace = Double.NaN, exitScale = 1;
    /** This excursion's pieces so far, over clipped edges: seconds saved, and whether it was called a cut (once is enough). */
    private double carried;
    private boolean called;
    /** The time back on the road since the last piece: whether there was one, where it began and got to, its steps, and
     *  the most wheels on. */
    private boolean back;
    private double backTime, backDist, backX, backZ, lastX, lastZ;
    private int backSteps, backWheels;
    /** Recent on-track samples (time, distance along) for the own-pace fallback. */
    private final ArrayDeque<double[]> trail = new ArrayDeque<>();
    private int cuts;

    public Limits(Course course, Reference reference, double cutSeconds) {
        this.course = course;
        this.reference = reference;
        this.cutSeconds = cutSeconds;
    }

    public boolean off() {
        return off;
    }

    public int cuts() {
        return cuts;
    }

    /** All four wheels outside road + kerbs. */
    public boolean allOff(double[][] wheels) {
        return wheels.length > 0 && on(wheels) == 0;
    }

    /** How many wheels are on road + kerbs. */
    private int on(double[][] wheels) {
        int n = 0;
        for (double[] w : wheels) if (course.onTrack(w[0], w[1])) n++;
        return n;
    }

    /** Was that no more than a wheel clipping the edge? */
    private boolean clipped() {
        return back && backWheels == 1 && (backSteps == 1 || Math.hypot(lastX - backX, lastZ - backZ) <= CLIP);
    }

    /** The car was placed (a reset): whatever excursion was going on is over, unjudged. */
    public void teleported() {
        off = false;
        back = false;
        carried = 0;
        trail.clear();
    }

    /**
     * One server step: the car's centre and its four wheel contact points (x, z) at time t. Returns the cut when the
     * car came back on track having saved too much, else null.
     */
    public Cut step(double t, double cx, double cz, double[][] wheels) {
        int on = on(wheels);
        boolean nowOff = wheels.length > 0 && on == 0;
        double d = course.distanceAlong(cx, cz);
        if (!off && nowOff) {
            off = true;
            exitTime = t;
            exitDist = d;
            if (clipped()) {                                     // the same excursion, at the pace it began with
                // a corner's tip, clipped: the stretch it cuts off can fall right into that step, and counts then
                if (forward(backDist, d) > Math.hypot(cx - backX, cz - backZ) + CLIP) {
                    exitTime = backTime;
                    exitDist = backDist;
                }
                return null;
            }
            carried = 0;
            called = false;
            if (!back || trail.size() > 1) {                     // (back for one step only: the pace before that still holds)
                exitPace = pace();
                exitScale = scale();
            }
            return null;
        }
        if (off && !nowOff) {
            off = false;
            back = true;
            backTime = t;
            backDist = d;
            backX = lastX = cx;
            backZ = lastZ = cz;
            backSteps = 1;
            backWheels = on;
            trail.clear();
            trail.add(new double[] {t, d});
            double skipped = forward(exitDist, d);
            if (skipped <= 0) {                                  // came back behind where it left: nothing gained
                carried -= t - exitTime;
                return null;
            }
            double ref = reference == null ? Double.NaN : reference.seconds(exitDist, skipped) * exitScale;
            if (Double.isNaN(ref) && exitPace >= MIN_PACE) ref = skipped / exitPace;
            if (Double.isNaN(ref)) return null;
            double saved = carried + ref - (t - exitTime);
            carried = saved;
            if (saved <= cutSeconds || called) return null;
            called = true;
            cuts++;
            return new Cut(t, saved, exitDist, d);
        }
        if (!nowOff) {
            lastX = cx;
            lastZ = cz;
            backSteps++;
            backWheels = Math.max(backWheels, on);
            trail.add(new double[] {t, d});
            while (trail.size() > 2 && t - trail.peekFirst()[0] > PACE_WINDOW) trail.pollFirst();
        }
        return null;
    }

    /** How much slower than the reference the car went over the recent on-track samples: 1 .. MAX_SCALE (1 = unknown). */
    private double scale() {
        if (reference == null || trail.size() < 2 || pace() < MIN_PACE) return 1;
        double[] a = trail.peekFirst(), b = trail.peekLast();
        double ref = reference.seconds(a[1], forward(a[1], b[1]));
        if (Double.isNaN(ref) || ref <= 0) return 1;
        return Math.max(1, Math.min(MAX_SCALE, (b[0] - a[0]) / ref));
    }

    /** Blocks/s along the centreline over the recent on-track samples (NaN with too little to go on). */
    private double pace() {
        if (trail.size() < 2) return Double.NaN;
        double[] a = trail.peekFirst(), b = trail.peekLast();
        double dt = b[0] - a[0];
        if (dt < 0.5) return Double.NaN;
        return forward(a[1], b[1]) / dt;
    }

    /** Forward distance from a to b along the course (a circuit wraps; backwards or more than half a lap = 0). */
    private double forward(double a, double b) {
        double d = b - a;
        if (course.circuit()) {
            double len = course.length();
            d = ((d % len) + len) % len;
            if (d > len / 2) return 0;
        }
        return Math.max(0, d);
    }
}
