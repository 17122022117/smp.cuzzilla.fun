package fun.cuzzilla.smp.polish.core;

/**
 * Lag watchdog + dynamic view distance (owner, batch 2). Fed one tick-time sample (average ms per tick) every few
 * seconds; decides when to warn the owner and when to step the view distance down or back up.
 * <ul>
 *   <li>ALERT: over {@code alertMs} for {@code alertSeconds} in a row, then at most once per {@code alertCooldownSeconds}</li>
 *   <li>LOWER: over {@code lowerMs} for {@code lowerSeconds} in a row, one step at a time, not below {@code minView}</li>
 *   <li>RAISE: under {@code raiseMs} for {@code raiseSeconds} in a row, one step at a time, back up to the base view</li>
 * </ul>
 * Pure and single-threaded (main thread).
 */
public final class LagPolicy {
    public record Limits(double alertMs, int alertSeconds, int alertCooldownSeconds,
                         double lowerMs, int lowerSeconds, double raiseMs, int raiseSeconds, int minView, int baseView) {}

    public record Decision(boolean alert, int view) {}

    private final Limits l;
    private long hotSince = -1, lowerSince = -1, coolSince = -1, lastAlert = Long.MIN_VALUE / 2;
    private int view;

    public LagPolicy(Limits limits) {
        this.l = limits;
        this.view = limits.baseView();
    }

    public int view() {
        return view;
    }

    /** One sample at time nowMs. Returns whether to alert now and the view distance to use from now on. */
    public Decision sample(double mspt, long nowMs) {
        boolean alert = false;
        if (mspt > l.alertMs()) {
            if (hotSince < 0) hotSince = nowMs;
            if (nowMs - hotSince >= l.alertSeconds() * 1000L && nowMs - lastAlert >= l.alertCooldownSeconds() * 1000L) {
                alert = true;
                lastAlert = nowMs;
            }
        } else hotSince = -1;

        if (mspt > l.lowerMs()) {
            coolSince = -1;
            if (lowerSince < 0) lowerSince = nowMs;
            if (nowMs - lowerSince >= l.lowerSeconds() * 1000L && view > l.minView()) {
                view--;
                lowerSince = nowMs;      // the next step needs another full window
            }
        } else {
            lowerSince = -1;
            if (mspt < l.raiseMs()) {
                if (coolSince < 0) coolSince = nowMs;
                if (nowMs - coolSince >= l.raiseSeconds() * 1000L && view < l.baseView()) {
                    view++;
                    coolSince = nowMs;
                }
            } else coolSince = -1;
        }
        return new Decision(alert, view);
    }
}
