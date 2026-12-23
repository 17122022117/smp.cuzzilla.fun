package fun.cuzzilla.smp.polish.core;

/**
 * Lag watchdog (owner, batch 2). Fed one tick-time sample (average ms per tick) every few seconds; decides when to
 * warn the owner: over {@code alertMs} for {@code alertSeconds} in a row, then at most once per
 * {@code alertCooldownSeconds}. (The view distance it used to step down is ViewCap's job now: per player, 12-23.)
 * Pure and single-threaded (main thread).
 */
public final class LagPolicy {
    public record Limits(double alertMs, int alertSeconds, int alertCooldownSeconds) {}

    private final Limits l;
    private long hotSince = -1, lastAlert = Long.MIN_VALUE / 2;

    public LagPolicy(Limits limits) {
        this.l = limits;
    }

    /** One sample at time nowMs. Returns whether to alert now. */
    public boolean sample(double mspt, long nowMs) {
        if (mspt > l.alertMs()) {
            if (hotSince < 0) hotSince = nowMs;
            if (nowMs - hotSince >= l.alertSeconds() * 1000L && nowMs - lastAlert >= l.alertCooldownSeconds() * 1000L) {
                lastAlert = nowMs;
                return true;
            }
        } else hotSince = -1;
        return false;
    }
}
