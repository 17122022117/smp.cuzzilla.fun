package fun.cuzzilla.smp.polish.core;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;

/**
 * The one source of "now" for timed features (graves, AFK, cooldowns, hints). Real time plus an offset that only the
 * test hooks can move forward ({@code smppolish test clock}, SMP_POLISH_TEST=1 only), so e2e tests can jump 10 minutes.
 */
public final class Clock {
    private final InstantSource base;
    private volatile long offsetMs;

    public Clock(InstantSource base) {
        this.base = base;
    }

    public static Clock system() {
        return new Clock(InstantSource.system());
    }

    public Instant now() {
        return base.instant().plusMillis(offsetMs);
    }

    public long millis() {
        return now().toEpochMilli();
    }

    /** Forward only: time never runs backwards for the features (a negative jump could revive expired graves). */
    public void advance(Duration d) {
        if (d.isNegative()) throw new IllegalArgumentException("the clock only moves forward");
        offsetMs = Math.addExact(offsetMs, d.toMillis());
    }

    public long offsetMillis() {
        return offsetMs;
    }
}
