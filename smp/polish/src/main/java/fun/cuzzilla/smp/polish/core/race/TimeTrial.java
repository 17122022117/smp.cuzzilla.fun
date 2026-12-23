package fun.cuzzilla.smp.polish.core.race;

import java.util.ArrayList;
import java.util.List;

/**
 * One time-trial run (docs/RACING-PLAN.md § Modes 1): a player alone on their own copy of a track, laps timed until they
 * stop. Pure: the server's poses go in, the lap events come out, with the track-limits rule of a trial (a cut makes the
 * lap invalid, once, said once) and resets (a reset lap is invalid). Valid laps are what the plugin offers the
 * {@link Records}.
 */
public final class TimeTrial {
    /** A cut on this lap: the lap is invalid now (shown once per lap). */
    public record CutNote(double time, double saved) {
    }

    /** What one pose did: the timing's events, and a cut if this pose made one. */
    public record Step(List<Timing.Event> events, CutNote cut) {
    }

    private final Timing timing;
    private final Limits limits;
    private boolean cutThisLap;

    public TimeTrial(Course course, Limits.Reference reference, double cutSeconds, double[] bestSplits, double bestLap) {
        this.timing = new Timing(course, true);
        this.limits = new Limits(course, reference, cutSeconds);
        timing.seedBest(bestLap, bestSplits);
    }

    public Timing timing() {
        return timing;
    }

    public Limits limits() {
        return limits;
    }

    /** {@link #pose(double, double, double, double, double[][])} on a flat course (height 0). */
    public Step pose(double t, double cx, double cz, double[][] wheels) {
        return pose(t, cx, 0, cz, wheels);
    }

    /** One server step of the car: centre (x, y, z) and four wheel contact points (x, z) at time t. */
    public Step pose(double t, double cx, double cy, double cz, double[][] wheels) {
        List<Timing.Event> ev = new ArrayList<>(timing.move(t, cx, cy, cz));
        for (Timing.Event e : ev) if (e.kind() == Timing.Kind.LAP_START) cutThisLap = false;
        Limits.Cut cut = limits.step(t, cx, cz, wheels);
        CutNote note = null;
        if (cut != null && !Double.isNaN(timing.lapStart())) {
            timing.invalidate("track limits");
            if (!cutThisLap) note = new CutNote(cut.time(), cut.saved());
            cutThisLap = true;
        }
        return new Step(ev, note);
    }

    /** The car was put back on the track (the reset menu or an automatic reset): this lap no longer counts. */
    public void reset() {
        timing.invalidate("reset");
        timing.teleported();
        limits.teleported();
    }
}
