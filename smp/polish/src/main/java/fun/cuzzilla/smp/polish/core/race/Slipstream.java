package fun.cuzzilla.smp.polish.core.race;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The slipstream (owner, 2026-12-27; docs/DECISIONS.md § The slipstream), in races only: a car close behind another, in
 * its wake, gets up to {@link Tow#top} more top speed and {@link Tow#engine} more engine. The server works it out from its own poses, 20 times a second, and hands
 * the car a level ({@link #LEVELS} steps) as a server-owned value from a step on (RaceMods), so the driver's client drives
 * the same car and has no say in it.
 *
 * <p>The wake is a lane behind the car ahead, along the way it is going: from {@link #NEAR} blocks behind its bumper to
 * {@link #FAR}, {@link Tow#wide} to either side, softer towards its edges. Being in it fills a charge, leaving it lets the
 * charge run out more slowly than it filled: pulling out to pass keeps the run-up for a moment, and a leader who moves
 * over ends it. Bumper to bumper there is none and what is left goes at once, so a pushing pair gains nothing. Two cars
 * ahead count once.
 */
public final class Slipstream {
    /**
     * How strong it is and where ({@code race.tuning.slipstream}, {@link RaceTuning}).
     *
     * @param top the most it adds to the top speed, and {@code engine} to the engine. 9 and 10 % and a run-out of 4 s bring an equal
     *            car side by side and not past, whatever the car (SlipstreamTest). The engine's part is for the calm acceleration: a car
     *            that gains speed slowly was still behind when the straight was over; much more of it, and the light cars fly past
     *            out of every bend
     * @param empty seconds to run out
     * @param wide sideways from the wake's middle (blocks): nothing from there on, all of it within half of it
     * @param degrees between the ways the two cars go: nothing from there on, all of it within half of it. So it is a thing of the
     *            straights: two cars in a bend point apart, and pulled along there the one behind only runs wide. And never from a car
     *            coming the other way or crossing
     */
    public record Tow(double top, double engine, double empty, double wide, double degrees) {
        public static final Tow SHIPPED = new Tow(0.09, 0.10, 4, 3.2, 18);

        /** What a level does to the top speed (× the car's own). */
        public double topSpeed(int level) { return 1 + top * share(level); }

        /** ... and to the engine. The car has less air to push too (CarSim: its drag falls with the raised top speed). */
        public double power(int level) { return 1 + engine * share(level); }

        private static double share(int level) { return (double) Math.max(0, Math.min(LEVELS, level)) / LEVELS; }
    }

    public static final int LEVELS = 6;
    /** Bumper to bumper, blocks: nothing under NEAR, all of it from CLOSE to MID, nothing from FAR on. */
    public static final double NEAR = 0.5, CLOSE = 2, MID = 14, FAR = 25;
    /** Both cars at least this fast (b/s): there is no wake at a crawl. */
    public static final double SLOWEST = 12;
    /** At most this far above or below: not from a car on a bridge. */
    public static final double HIGH = 2.5;
    /** Seconds in the wake before it works (slipping out of it for a moment takes back only that moment), to fill, and to run out bumper to bumper. */
    public static final double DELAY = 0.5, FILL = 1.0, BUMPED = 0.5;

    private final Tow tow;
    /** The cosines of the angle where it ends and where all of it is there. */
    private final double sameWay, straight;

    public Slipstream(Tow tow) {
        this.tow = tow;
        sameWay = Math.cos(Math.toRadians(tow.degrees));
        straight = Math.cos(Math.toRadians(tow.degrees / 2));
    }

    /** A racing car now: where it is, how it moves (blocks/s), half its length. */
    public record Car(String id, double x, double y, double z, double vx, double vz, double half) {
        double speed() { return Math.sqrt(vx * vx + vz * vz); }
    }

    /** Is there nothing solid between the two cars? Asked only for a car in another's wake. */
    public interface Sight {
        boolean clear(Car behind, Car ahead);
    }

    private static final class State {
        double inside, charge;
        boolean seen;
    }

    private final Map<String, State> states = new HashMap<>();

    /** How much of {@code ahead}'s wake {@code me} is in, 0 to 1. */
    public double wake(Car me, Car ahead) {
        double[] at = behind(me, ahead);
        return at == null ? 0 : ramp((at[0] - NEAR) / (CLOSE - NEAR)) * ramp((FAR - at[0]) / (FAR - MID)) * ramp((tow.wide - at[1]) / (tow.wide / 2))
                * ramp((at[2] - sameWay) / (straight - sameWay));
    }

    /** Right on the bumper of {@code ahead}: pushing it. */
    boolean pushing(Car me, Car ahead) {
        double[] at = behind(me, ahead);
        return at != null && at[0] < NEAR && at[0] > -me.half && at[1] < 1.8;
    }

    /** Bumper to bumper, sideways (blocks) and the cosine between their ways, behind a car going the same way at speed; null: not such a pair. */
    private double[] behind(Car me, Car ahead) {
        double v = me.speed(), u = ahead.speed();
        if (v < SLOWEST || u < SLOWEST || Math.abs(me.y - ahead.y) > HIGH) return null;
        double ux = ahead.vx / u, uz = ahead.vz / u;
        double same = (me.vx * ux + me.vz * uz) / v;
        if (same < sameWay) return null;
        double dx = ahead.x - me.x, dz = ahead.z - me.z;
        return new double[] {dx * ux + dz * uz - me.half - ahead.half, Math.abs(dx * uz - dz * ux), same};
    }

    private static double ramp(double t) { return Math.max(0, Math.min(1, t)); }

    /** One tick ({@code dt} seconds) of everyone racing on one track; a car that isn't in the list any more starts empty. */
    public void tick(List<Car> cars, double dt, Sight sight) {
        for (State s : states.values()) s.seen = false;
        for (Car me : cars) {
            State s = states.computeIfAbsent(me.id, k -> new State());
            s.seen = true;
            Car best = null;
            double most = 0;
            boolean push = false;
            for (Car o : cars) {
                if (o == me) continue;
                push |= pushing(me, o);
                double w = wake(me, o);
                if (w > most) {
                    most = w;
                    best = o;
                }
            }
            if (best != null && !sight.clear(me, best)) most = 0;
            if (push) most = 0;
            s.inside = most > 0 ? Math.min(DELAY, s.inside + dt) : push ? 0 : Math.max(0, s.inside - dt);
            double want = s.inside >= DELAY - 1e-9 ? most : Math.min(most, s.charge);
            s.charge += Math.max(-dt / (push ? BUMPED : tow.empty), Math.min(dt / FILL, want - s.charge));
        }
        for (Iterator<State> it = states.values().iterator(); it.hasNext(); ) if (!it.next().seen) it.remove();
    }

    /** The car's level now, 0 to {@link #LEVELS}. */
    public int level(String id) {
        State s = states.get(id);
        return s == null ? 0 : (int) Math.round(s.charge * LEVELS);
    }
}
