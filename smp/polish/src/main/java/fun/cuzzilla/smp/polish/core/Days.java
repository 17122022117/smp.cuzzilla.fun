package fun.cuzzilla.smp.polish.core;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Which day and week of ours a moment belongs to: a day ends at the evening recap (config {@code daily.at}), a week with
 * Sunday's (the weekly paper). Plain running numbers, so a book only has to remember one of each. Pure.
 */
public record Days(LocalTime at, ZoneId zone) {
    /** Goes up by one at each recap time, by the local clock (also over a change to summer time). */
    public long day(Instant now) {
        ZonedDateTime z = now.atZone(zone);
        long d = z.toLocalDate().toEpochDay();
        return z.toLocalTime().isBefore(at) ? d - 1 : d;
    }

    /** Goes up by one at Sunday's recap. (Epoch day 3 was a Sunday.) */
    public long week(Instant now) {
        return Math.floorDiv(day(now) - 3, 7);
    }

    /** The moment this week began; it ends when the next one begins. */
    public Instant weekStart(long week) {
        return java.time.LocalDate.ofEpochDay(week * 7 + 3).atTime(at).atZone(zone).toInstant();
    }

    public Instant weekEnd(long week) { return weekStart(week + 1); }
}
