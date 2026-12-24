package fun.cuzzilla.smp.polish.core;

/**
 * Dynamic view distance (owner 12-23, docs/VIEW-DISTANCE-PLAN.md): the most chunks the server gives any player right
 * now. Fed one sample every few seconds: the average tick time (ms, 50 = full speed), the players online and the
 * chunks generated per second (new terrain). Pure and single-threaded (main thread).
 * <ul>
 *   <li>Starts at {@code normal}; never below {@code floor}, never above {@code ceiling}.</li>
 *   <li>DOWN, fast: over {@code downMs} for {@code downSeconds} in a row → -1 (-2 over {@code hardMs}); each further
 *       step needs another full window.</li>
 *   <li>UP, slow: under {@code upMs} (below normal) or {@code boostMs} (normal and above, a stricter bar) for
 *       {@code upSeconds} in a row → +1, and never within {@code holdSeconds} of the last step down (no pumping).</li>
 *   <li>Between the thresholds nothing moves (hysteresis band).</li>
 *   <li>Above normal only while it's cheap: at most {@code crowd} players online and fewer than {@code genPerSecond}
 *       new chunks generated per second. Otherwise the cap goes straight back to normal (more players or terrain
 *       being generated multiply what each extra ring costs).</li>
 * </ul>
 * Each player gets {@link #forPlayer}: never more than they asked for, and the floor while they themselves generate
 * terrain fast.
 */
public final class ViewCap {
    public record Limits(int floor, int normal, int ceiling, double downMs, int downSeconds, double hardMs,
                         double upMs, double boostMs, int upSeconds, int holdSeconds, int crowd, double genPerSecond,
                         double playerGenPerSecond) {
        public Limits {
            if (floor < 2 || normal < floor || ceiling < normal || ceiling > 32)
                throw new IllegalArgumentException("need 2 <= floor <= normal <= ceiling <= 32");
        }
    }

    /** Why the cap is what it is (ops readout, logs). */
    public enum Reason { START, LAG, HARD_LAG, QUIET, CROWD, TERRAIN, CONFIG }

    private Limits l;
    private int cap;
    private Reason reason = Reason.START;
    private long hotSince = -1, coolSince = -1, lastDown = Long.MIN_VALUE / 2;

    public ViewCap(Limits limits) {
        this.l = limits;
        this.cap = limits.normal();
    }

    public int cap() {
        return cap;
    }

    public Reason reason() {
        return reason;
    }

    public Limits limits() {
        return l;
    }

    /** New limits (config reload): the cap keeps its place, clamped into the new range. */
    public void limits(Limits limits) {
        if (limits.equals(l)) return;
        l = limits;
        int c = Math.max(l.floor(), Math.min(l.ceiling(), cap));
        if (c != cap) {
            cap = c;
            reason = Reason.CONFIG;
        }
    }

    /** The highest the cap may be right now (ceiling, or normal while it's crowded or terrain is being generated). */
    public int top(int players, double genPerSecond) {
        return players > l.crowd() || genPerSecond >= l.genPerSecond() ? l.normal() : l.ceiling();
    }

    /** One sample at nowMs. Returns the cap from now on. */
    public int sample(double mspt, int players, double genPerSecond, long nowMs) {
        int top = top(players, genPerSecond);
        if (cap > top) {
            cap = top;
            reason = players > l.crowd() ? Reason.CROWD : Reason.TERRAIN;
            coolSince = -1;
        }
        if (mspt > l.downMs()) {
            coolSince = -1;
            if (hotSince < 0) hotSince = nowMs;
            if (nowMs - hotSince >= l.downSeconds() * 1000L && cap > l.floor()) {
                boolean hard = mspt > l.hardMs();
                cap = Math.max(l.floor(), cap - (hard ? 2 : 1));
                reason = hard ? Reason.HARD_LAG : Reason.LAG;
                hotSince = nowMs;          // the next step needs another full window
                lastDown = nowMs;
            }
            return cap;
        }
        hotSince = -1;
        double bar = cap < l.normal() ? l.upMs() : l.boostMs();
        if (mspt >= bar || cap >= top) {
            coolSince = -1;
            return cap;
        }
        if (coolSince < 0) coolSince = nowMs;
        if (nowMs - coolSince >= l.upSeconds() * 1000L && nowMs - lastDown >= l.holdSeconds() * 1000L) {
            cap++;
            reason = Reason.QUIET;
            coolSince = nowMs;
        }
        return cap;
    }

    /**
     * A player's view distance: what their client asked for (its render distance), never more than the cap, and not
     * below 2 (Paper's minimum). {@code requested} <= 0 = unknown yet: the cap.
     */
    public static int forPlayer(int requested, int cap) {
        if (requested <= 0) return cap;
        return Math.max(2, Math.min(requested, cap));
    }

    /**
     * The same, for a player who is generating terrain fast themselves (flying / driving into never-generated chunks:
     * {@code playerGen} new chunks per second near them, at or over {@code playerGenPerSecond}): at most the floor.
     * Measured: at speed a bigger radius spreads the generator over far chunks and the player sees LESS, not more.
     */
    public int forPlayer(int requested, double playerGen) {
        int c = playerGen >= l.playerGenPerSecond() ? Math.min(cap, l.floor()) : cap;
        return forPlayer(requested, c);
    }
}
