package fun.cuzzilla.smp.polish.core;

import java.time.Duration;
import java.time.Instant;

/** Real-day season counter: day 1 starts at {@code start}; null start = not announced yet. */
public record Season(Instant start, int lengthDays) {

    /** 0 before the start (or when unknown), then 1, 2, ... (may exceed lengthDays after the end). */
    public int day(Instant now) {
        if (start == null || now.isBefore(start)) return 0;
        return (int) (Duration.between(start, now).toDays() + 1);
    }

    public String label(Instant now) {
        int d = day(now);
        if (d == 0) return "PRE-SEASON";
        if (d > lengthDays) return "SEASON OVER";
        return "DAY " + d + " / " + lengthDays;
    }
}
