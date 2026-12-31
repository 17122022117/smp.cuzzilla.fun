package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import fun.cuzzilla.smp.polish.core.CounterBook.Span;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class CounterBookTest {
    @Test void aDayAndAWeekStartAfreshAndTheTotalStays() {
        CounterBook b = new CounterBook("a");
        b.add("car.m", 100, 10, 1);
        b.add("car.m", 50, 10, 1);
        assertEquals(150, b.get("car.m", Span.DAY, 10, 1));
        assertEquals(0, b.get("car.m", Span.DAY, 11, 1), "nobody touched the book at 21:00");
        assertEquals(150, b.get("car.m", Span.WEEK, 11, 1));
        b.add("other", 1, 11, 1);
        assertEquals(0, b.get("car.m", Span.DAY, 11, 1), "a count of another key doesn't bring yesterday back");
        b.add("car.m", 7, 12, 2);
        assertEquals(List.of(157L, 7L, 7L), List.of(b.get("car.m", Span.TOTAL, 12, 2), b.get("car.m", Span.DAY, 12, 2), b.get("car.m", Span.WEEK, 12, 2)));
    }

    @Test void aClockSetBackLosesNothing() {
        CounterBook b = new CounterBook("a");
        b.add("x", 5, 10, 2);
        b.add("x", 1, 9, 1);
        assertEquals(6, b.get("x", Span.DAY, 10, 2));
    }

    @Test void aBestIsAMaximumPerSpan() {
        CounterBook b = new CounterBook("a");
        assertTrue(b.best("trap", 131, 1, 1));
        assertFalse(b.best("trap", 131, 1, 1), "a tie is no new best");
        assertFalse(b.best("trap", 90, 2, 1));
        assertEquals(131, b.get("trap", Span.TOTAL, 2, 1));
        assertEquals(90, b.get("trap", Span.DAY, 2, 1));
        assertEquals(131, b.get("trap", Span.WEEK, 2, 1));
    }

    @Test void nothingNegativeAndNoOverflow() {
        CounterBook b = new CounterBook("a");
        b.add("x", -5, 1, 1);
        b.add("x", 0, 1, 1);
        assertEquals(List.of(), b.lines());
        b.add("x", Long.MAX_VALUE, 1, 1);
        b.add("x", 5, 1, 1);
        assertEquals(Long.MAX_VALUE, b.get("x", Span.TOTAL, 1, 1));
    }

    @Test void textRoundTripAndACopyIsItsOwn() {
        CounterBook b = new CounterBook("a");
        b.add("mob", 1, 3, 1);
        b.add("mob.cow", 2, 3, 1);
        CounterBook c = b.copy();
        b.add("mob", 1, 3, 1);
        assertEquals(1, c.get("mob", Span.TOTAL, 3, 1));
        CounterBook r = CounterBook.read("a", b.day(), b.week(), b.lines());
        assertEquals(b.lines(), r.lines());
        assertEquals(2, r.get("mob", Span.DAY, 3, 1));
        assertEquals(0, r.get("mob", Span.DAY, 4, 1));
    }

    @Test void whatIsntOursIsRefused() {
        for (String bad : List.of("x", "x 1 2", "x 1 2 y", "x -1 0 0", " 1 1 1"))
            assertThrows(IllegalArgumentException.class, () -> CounterBook.read("a", 1, 1, List.of(bad)), bad);
        assertThrows(IllegalArgumentException.class, () -> CounterBook.read("a", 1, 1, List.of("x 1 1 1", "x 2 2 2")));
        assertThrows(IllegalArgumentException.class, () -> new CounterBook("a").add("two words", 1, 1, 1));
    }

    @Test void aBookStaysSmall() {
        CounterBook b = new CounterBook("a");
        for (int i = 0; i < 2 * CounterBook.MOST; i++) b.add("pvp.by." + new java.util.UUID(0, i), 1_000_000, 1, 1);
        assertEquals(CounterBook.MOST, b.lines().size());
        b.add("pvp.by." + new java.util.UUID(0, 0), 1, 1, 1);
        assertEquals(1_000_001, b.get("pvp.by." + new java.util.UUID(0, 0), Span.TOTAL, 1, 1), "known keys go on");
    }

    // ---------------------------------------------------------------- days and weeks

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private final Days days = new Days(LocalTime.of(21, 0), BERLIN);

    private static Instant at(String local) { return ZonedDateTime.of(java.time.LocalDateTime.parse(local), BERLIN).toInstant(); }

    @Test void aDayEndsAtTheRecap() {
        long d = days.day(at("2026-05-06T20:59:59"));
        assertEquals(d + 1, days.day(at("2026-05-06T21:00:00")));
        assertEquals(d + 1, days.day(at("2026-05-07T20:59:59")));
    }

    @Test void aWeekEndsWithSundaysRecap() {
        long w = days.week(at("2026-05-10T20:59:59"));                 // a Sunday
        assertEquals(w, days.week(at("2026-05-03T21:00:00")));
        assertEquals(w + 1, days.week(at("2026-05-10T21:00:00")));
        assertEquals(at("2026-05-10T21:00:00"), days.weekEnd(w));
        for (String t : List.of("2026-05-10T20:59:59", "2026-05-10T21:00:00", "2026-03-29T12:00:00", "1969-12-01T12:00:00")) {
            Instant i = at(t);
            assertFalse(i.isBefore(days.weekStart(days.week(i))), t);
            assertTrue(i.isBefore(days.weekEnd(days.week(i))), t);
        }
    }

    @Test void theClockChangeMovesNoDay() {
        assertEquals(days.day(at("2026-03-28T21:00:00")) + 1, days.day(at("2026-03-29T21:00:00")), "a day of 23 hours");
        assertEquals(days.day(at("2026-10-24T21:00:00")) + 1, days.day(at("2026-10-25T21:00:00")), "one of 25");
        assertEquals(days.day(at("2026-10-24T21:00:00")), days.day(at("2026-10-25T20:59:00")));
    }
}
