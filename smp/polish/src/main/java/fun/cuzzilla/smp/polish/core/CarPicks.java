package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.cars.net.CarPick;
import fun.cuzzilla.smp.cars.net.RemoteCar;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The server's checks on a client's own pick of a car it draws (C_PICK; docs/CARS-PLAN.md § Driving client, "Clicking a
 * car that drives past"). A watcher draws a passing car a little in the past: the server judges the claimed point, which
 * it turns into the world at the pose it holds NOW.
 * <ul>
 * <li>The point must lie in the car's pick box ({@link CarPick#box}), give or take the wire's rounding: outside it is
 * refused, nothing is clamped.</li>
 * <li>Reach: from the player's eye to the point at the server's pose, at most the player's vanilla entity reach plus
 * the car's speed times the delay between the picture and the server, {@link #delay}: the player's round trip plus the
 * longest playback delay a watcher's client uses ({@link RemoteCar#MAX_DELAY}, 0.25 s) plus one tick, never more than
 * {@link #DELAY_MAX} (0.5 s). So a standing car is reached as vanilla reaches it (3 blocks in survival), a car at
 * 15 m/s on a good link from 3 + 15 × 0.30 = 7.5 blocks, at ping 250 from 3 + 7.5 = 10.5; a pick from 12 blocks of a
 * car at up to 15 m/s is always refused.</li>
 * <li>One click per player and button per tick: a vanilla Interaction click and a pick of the same press count once
 * ({@link Once}).</li>
 * </ul>
 */
public final class CarPicks {
    private CarPicks() {
    }

    /** The longest delay between a watcher's picture and the server's pose that the reach allows for, seconds. */
    public static final double DELAY_MAX = 0.5;
    /** One server tick, seconds (the pose can be a tick newer than the last snapshot sent). */
    public static final double TICK = 0.05;

    /** The delay allowed for between the picture a player clicked and the server's pose, seconds, for a round trip of pingMs. */
    public static double delay(double pingMs) {
        double d = Math.max(0, pingMs) / 1000.0 + RemoteCar.MAX_DELAY + TICK;
        return Math.min(d, DELAY_MAX);
    }

    /** The farthest the claimed point may be from the eye (blocks). */
    public static double reach(double entityReach, double speed, double pingMs) {
        return entityReach + Math.max(0, speed) * delay(pingMs);
    }

    /** Getting in by the click boxes: the car's centre at most this far from the player's feet (blocks). */
    public static final double SEAT_RANGE = 6;

    /**
     * How far the car's centre (at the server's pose) may be from the feet of a player seated by a pick: the boxes'
     * range plus the same allowance as the reach, since the server's car is up to speed x delay ahead of the picture.
     */
    public static double seatRange(double speed, double pingMs) {
        return reach(SEAT_RANGE, speed, pingMs);
    }

    /** Ticks of speed kept (DELAY_MAX of them): a picture is at most that old. */
    public static final int TICKS_KEPT = 10;

    /**
     * The car's speed over the last TICKS_KEPT ticks: the reach is judged with the fastest of them, because the picture
     * the click was made on is up to DELAY_MAX old and a braking car covered that ground at its speed then.
     */
    public static final class Recent {
        private final double[] ring = new double[TICKS_KEPT];
        private int next;

        public void add(double speed) {
            ring[next] = speed;
            next = (next + 1) % ring.length;
        }

        public double max() {
            double m = 0;
            for (double s : ring) {
                m = Math.max(m, s);
            }
            return m;
        }
    }

    public enum Verdict { OK, OUTSIDE, FAR }

    /**
     * @param point the claimed point, car frame about the centre of mass
     * @param world the same point at the server's pose
     * @param eye   the player's eye
     */
    public static Verdict judge(double[] lo, double[] hi, double[] point, double[] world, double[] eye, double entityReach, double speed, double pingMs) {
        if (!CarPick.inside(lo, hi, point[0], point[1], point[2])) {
            return Verdict.OUTSIDE;
        }
        double dx = world[0] - eye[0], dy = world[1] - eye[1], dz = world[2] - eye[2];
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return d <= reach(entityReach, speed, pingMs) ? Verdict.OK : Verdict.FAR;
    }

    /** One car click per player and button per server tick, whichever way it came (an Interaction click or a pick). */
    public static final class Once {
        private final Map<UUID, long[]> last = new HashMap<>();

        /** True for the first click of this player with this button (0 attack, 1 use) in this tick; false for any further one. */
        public boolean first(UUID player, int button, long tick) {
            long[] t = last.computeIfAbsent(player, k -> new long[] {Long.MIN_VALUE, Long.MIN_VALUE});
            if (t[button] == tick) {
                return false;
            }
            t[button] = tick;
            return true;
        }

        public void forget(UUID player) {
            last.remove(player);
        }
    }
}
