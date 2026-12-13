package fun.cuzzilla.smp.polish.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Random;

/**
 * Signal Drops timing (owner 2026-12-10): about {@code perWeek} drops a week, each at a random time inside the evening
 * window (owner's zone), never closer than {@code minGap} to the previous one. A due drop only lands while enough
 * players are online, inside a window; a missed evening carries over to the next one. Pure + seeded.
 */
public final class DropSchedule {
    private final ZoneId zone;
    private final LocalTime from, to;
    private final int perWeek;
    private final Duration minGap;

    public DropSchedule(ZoneId zone, LocalTime from, LocalTime to, int perWeek, Duration minGap) {
        if (!to.isAfter(from)) throw new IllegalArgumentException("window must end after it starts: " + from + "-" + to);
        this.zone = zone;
        this.from = from;
        this.to = to;
        this.perWeek = Math.max(1, perWeek);
        this.minGap = minGap;
    }

    /** "18:00-23:00" -> {from, to}. */
    public static LocalTime[] window(String s) {
        String[] p = s.trim().split("\\s*-\\s*");
        if (p.length != 2) throw new IllegalArgumentException("window like 18:00-23:00: " + s);
        return new LocalTime[]{LocalTime.parse(p[0]), LocalTime.parse(p[1])};
    }

    /** The next slot after {@code after}: about 7/perWeek days later (60-140 %), at least minGap, inside the window. */
    public Instant next(Instant after, Random rnd) {
        double meanDays = 7.0 / perWeek;
        long gapMs = Math.max(minGap.toMillis(), (long) (meanDays * (0.6 + 0.8 * rnd.nextDouble()) * 86_400_000L));
        Instant earliest = after.plusMillis(Math.max(minGap.toMillis(), 0));
        ZonedDateTime day = after.plusMillis(gapMs).atZone(zone);
        long windowSec = Duration.between(from, to).getSeconds();
        for (int i = 0; i < 14; i++) {
            ZonedDateTime slot = day.toLocalDate().plusDays(i).atTime(from).atZone(zone)
                    .plusSeconds((long) (rnd.nextDouble() * windowSec));
            if (!slot.toInstant().isBefore(earliest)) return slot.toInstant();
        }
        return earliest;                                            // unreachable in practice
    }

    /** Inside today's evening window (owner's zone). */
    public boolean inWindow(Instant now) {
        LocalTime t = now.atZone(zone).toLocalTime();
        return !t.isBefore(from) && t.isBefore(to);
    }

    public enum Step { WAIT, LAND, RETRY_LATER }

    /**
     * What to do now about a slot: land (due, inside an evening window, enough players), retry in a bit (due, window
     * open, too few), or wait. A missed evening keeps the slot: it lands on the next evening that has the players
     * (owner 2026-12-13), never outside the window. The gap to the previous landing only grows, so minGap still holds.
     */
    public Step step(Instant now, Instant slot, int online, int minPlayers) {
        if (now.isBefore(slot) || !inWindow(now)) return Step.WAIT;
        return online >= minPlayers ? Step.LAND : Step.RETRY_LATER;
    }
}
