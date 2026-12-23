package fun.cuzzilla.smp.polish.core.race;

import java.util.List;

/**
 * When a race car is put back on the track and when it asks to be (docs/RACING-PLAN.md § Car-game review, "Reset
 * placement in races"), as pure decisions the plugin asks with the server's clock (seconds).
 * <ul>
 * <li>Placing: the reset pose stands at the track edge off the racing line; the car is placed only when no other car
 * would arrive there within {@link #GAP} seconds (each car behind it on the course: distance along the centreline over
 * its speed). After {@link #WAIT_CAP} seconds of waiting it is placed anyway (the driver saw "waiting for a gap"). Once
 * placed it is held {@link #HOLD} seconds (RaceMods), then released.</li>
 * <li>Stuck: slower than {@link #STUCK_SPEED} blocks/s for {@link #STUCK_FOR} seconds, and not touching another car for
 * the last {@link #CONTACT_FREE} seconds (a car pinned in a pile-up is racing, not stuck).</li>
 * <li>Wrong way in a race: {@link #WRONG_WAY_FOR} seconds driving against the course.</li>
 * </ul>
 */
public final class ResetRules {
    public static final double GAP = 2, WAIT_CAP = 5, HOLD = 1;
    public static final double STUCK_SPEED = 1, STUCK_FOR = 3, CONTACT_FREE = 1, WRONG_WAY_FOR = 3;

    private ResetRules() {
    }

    /** Another car on the course: how far along the centreline it is (blocks) and how fast it goes along it (blocks/s). */
    public record Other(double along, double speed) {
    }

    /**
     * Seconds until the first other car reaches {@code at} (blocks along the centreline), on a course {@code length}
     * long (a loop: 0 = a sprint, nobody comes round). Infinity when nobody is coming.
     */
    public static double arrival(double at, double length, List<Other> others) {
        double best = Double.POSITIVE_INFINITY;
        for (Other o : others) {
            if (o.speed() <= 0.1) continue;                         // stopped or going backwards: not coming
            double d = at - o.along();
            if (length > 0) d = ((d % length) + length) % length;   // behind us round the loop
            else if (d < 0) continue;                               // a sprint: already past
            best = Math.min(best, d / o.speed());
        }
        return best;
    }

    /** Place now? {@code waiting}: seconds since the reset was asked for. */
    public static boolean mayPlace(double arrival, double waiting) {
        return arrival > GAP || waiting >= WAIT_CAP;
    }

    /** Tracks one car's stuck and wrong-way time; call every tick. */
    public static final class Watch {
        private double slowSince = Double.NaN, lastContact = Double.NEGATIVE_INFINITY, wrongSince = Double.NaN;

        public void contact(double now) {
            lastContact = now;
        }

        /** After a reset (or a respawn): everything starts again. */
        public void clear() {
            slowSince = Double.NaN;
            wrongSince = Double.NaN;
        }

        /** True once: the car is stuck (slow long enough, no contact lately). */
        public boolean stuck(double speed, double now) {
            if (speed >= STUCK_SPEED) {
                slowSince = Double.NaN;
                return false;
            }
            if (Double.isNaN(slowSince)) slowSince = now;
            if (now - slowSince >= STUCK_FOR && now - lastContact >= CONTACT_FREE) {
                slowSince = Double.NaN;
                return true;
            }
            return false;
        }

        /** True once: driving against the course for long enough ({@code backwards}: along-speed below zero, moving). */
        public boolean wrongWay(boolean backwards, double now) {
            if (!backwards) {
                wrongSince = Double.NaN;
                return false;
            }
            if (Double.isNaN(wrongSince)) wrongSince = now;
            if (now - wrongSince >= WRONG_WAY_FOR) {
                wrongSince = Double.NaN;
                return true;
            }
            return false;
        }
    }
}
