package fun.cuzzilla.smp.polish.core;

/**
 * Block-hit crash sounds for a car's watchers, rate-limited (supervisor 2026-12-22): at most one per {@link #WINDOW_MS}
 * per car, the hardest hit of the window; nothing below {@link #MIN} (m/s closing speed).
 */
public final class CarFx {
    /** The lowest hit a watcher hears: the core's impact threshold (the client's tiers: under 4 low, 8 medium, 13 hard). */
    public static final double MIN = 1.5;
    public static final long WINDOW_MS = 250;

    private long sentMs = Long.MIN_VALUE / 2;
    private double pending;
    private long carMs = Long.MIN_VALUE / 2;

    /**
     * Called every tick with that tick's hit (0 = none). @return the strength to send now, or 0.
     */
    public static double offer(CarFx f, double hit, long nowMs) {
        if (hit >= MIN && nowMs - f.carMs >= WINDOW_MS) {    // (inside a car-car window: that sound covers it)
            f.pending = Math.max(f.pending, hit);
        }
        if (f.pending > 0 && nowMs - f.sentMs >= WINDOW_MS) {
            double out = f.pending;
            f.pending = 0;
            f.sentMs = nowMs;
            return out;
        }
        return 0;
    }

    /**
     * The server sent FX_CRASH for a hit between two cars. The core also records that hit in the car's own impact
     * (CarPair, read by the next substep), so it would come back through {@link #offer} as a block hit and be heard twice:
     * the car-car sound counts as this window's one, and what this car had pending goes with it.
     */
    public static void carHit(CarFx f, long nowMs) {
        f.sentMs = nowMs;
        f.carMs = nowMs;
        f.pending = 0;
    }
}
