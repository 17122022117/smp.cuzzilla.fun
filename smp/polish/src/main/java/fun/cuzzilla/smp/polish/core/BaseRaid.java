package fun.cuzzilla.smp.polish.core;

/**
 * Breaking one base block (docs/FRIENDS-BASES-PLAN.md § 5), fed with the time by the caller. Pure.
 * <ul>
 * <li>It takes {@code needMs} of somebody hitting it, whatever the tool; more raiders don't make it faster.</li>
 * <li>Stopping keeps the progress for {@code keepMs}, then it falls back at {@code fall} of the speed it was made at.</li>
 * <li>It only starts while the block is defended (its owner or a friend is on and not AFK). Once started it can go on for
 *   {@code graceMs} after the last defender left; then it stands still, and falls back like any stopped raid.</li>
 * </ul>
 */
public final class BaseRaid {
    public record Config(long needMs, long keepMs, long graceMs, double fall) {}

    public enum Step { IDLE, STARTED, GOING, UNDEFENDED, FALLEN }

    /** The most one step counts, so a frozen server doesn't break blocks. */
    static final long MAX_STEP_MS = 1000;

    private final Config cfg;
    private double done;
    private long last = Long.MIN_VALUE, lastHit, defendedAt;

    public BaseRaid(Config cfg) {
        this.cfg = cfg;
    }

    /** One look at the block: is anyone hitting it, and is it defended right now? */
    public Step step(long now, boolean hitting, boolean defended) {
        long dt = last == Long.MIN_VALUE ? 0 : Math.max(0, now - last);
        long since = last;
        last = now;
        boolean running = done > 0;
        if (defended) defendedAt = now;
        if (hitting) {
            if (!running && !defended) return Step.UNDEFENDED;
            if (running && now - defendedAt > cfg.graceMs()) {
                fall(since, now);
                return Step.UNDEFENDED;
            }
            // (a long gap between two looks: what was hit counts for a second at most, the rest is a pause)
            if (dt > MAX_STEP_MS) fall(since, now - MAX_STEP_MS);
            boolean fresh = done <= 0;
            if (fresh && !defended) return Step.UNDEFENDED;
            done = Math.max(1, done + (running ? Math.min(dt, MAX_STEP_MS) : 0));
            lastHit = now;
            if (done >= cfg.needMs()) return Step.FALLEN;
            return fresh ? Step.STARTED : Step.GOING;
        }
        if (running) fall(since, now);
        return Step.IDLE;
    }

    /** Nobody got further between these two moments: whatever lies past the keep time falls back. */
    private void fall(long from, long to) {
        long start = Math.max(from, lastHit + cfg.keepMs());
        if (to > start) done = Math.max(0, done - (to - start) * cfg.fall());
    }

    public boolean running() { return done > 0; }

    /** 0..1 */
    public double progress() { return Math.min(1, done / cfg.needMs()); }

    /** What is left to hit, in ms. */
    public long left() { return (long) Math.max(0, cfg.needMs() - done); }

    /** Nothing was hit for a while and it is falling back. */
    public boolean falling(long now) { return running() && now - lastHit > cfg.keepMs(); }

    /** Until when it can be finished without a defender around. */
    public long graceLeft(long now) { return Math.max(0, defendedAt + cfg.graceMs() - now); }
}
