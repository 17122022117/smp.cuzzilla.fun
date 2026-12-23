package fun.cuzzilla.smp.polish.core.race;

/**
 * When the grid's release is announced (docs/RACING-PLAN.md § The start, docs/CARS-PLAN.md "Racing's lead"): the
 * release is stamped on every car's race clock at lights out (CarNet.modsAt), and sent a lead ahead of it, the
 * smallest that works for the slowest link on the grid: its round trip, one lost segment sent again (TCP's least
 * retransmission timeout, max(200 ms, 1.5 round trips)) and 0.15 s, capped at 2 s. A driver who claims a slow link
 * only makes everyone's announcement earlier, never their own release: every car lets go on the same server instant.
 */
public final class RaceStart {
    public static final double MARGIN_MS = 150, MIN_RESEND_MS = 200, CAP_MS = 2000;

    private RaceStart() {
    }

    /** The lead (ms) for one link with round trip {@code rttMs}. */
    public static double lead(double rttMs) {
        double rtt = Double.isNaN(rttMs) || rttMs < 0 ? 0 : rttMs;
        return Math.min(CAP_MS, rtt + Math.max(MIN_RESEND_MS, 1.5 * rtt) + MARGIN_MS);
    }

    /** The grid's lead (ms): the slowest link's; an empty grid the floor. */
    public static double lead(double... rttMs) {
        double l = lead(0);
        for (double r : rttMs) l = Math.max(l, lead(r));
        return l;
    }

    /** Announce now? {@code now}, {@code goAt} in seconds, {@code leadMs} from {@link #lead(double...)}. */
    public static boolean announce(double now, double goAt, double leadMs) {
        return !Double.isNaN(goAt) && now >= goAt - leadMs / 1000.0;
    }
}
