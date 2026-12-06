package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

import static org.junit.jupiter.api.Assertions.*;

class CoreTest {
    static final long MIN = 20 * 60;

    @Test void playtimeFormat() {
        assertEquals("0m", Fmt.playtime(0));
        assertEquals("0m", Fmt.playtime(-5));
        assertEquals("37m", Fmt.playtime(37 * MIN));
        assertEquals("4h12m", Fmt.playtime((4 * 60 + 12) * MIN));
        assertEquals("1h05m", Fmt.playtime(65 * MIN));
        assertEquals("52h00m", Fmt.playtime(52 * 60 * MIN));
        assertEquals(2, Fmt.hours(150 * MIN));
    }

    @Test void joinNames() {
        assertEquals("", Fmt.join(List.of()));
        assertEquals("a", Fmt.join(List.of("a")));
        assertEquals("a and b", Fmt.join(List.of("a", "b")));
        assertEquals("a, b and c", Fmt.join(List.of("a", "b", "c")));
    }

    @Test void flairAcceptsNormalTextAndNormalises() {
        FlairRules r = new FlairRules(16, List.of());
        assertEquals("the menace", r.validate("  the   menace ").value());
        assertTrue(r.validate("café crème").ok());
        assertTrue(r.validate("عمك").ok(), "non-latin scripts are fine");
        assertTrue(r.validate("x".repeat(16)).ok());
    }

    @Test void flairRejectsFormattingLengthAndJunk() {
        FlairRules r = new FlairRules(16, List.of());
        for (String bad : new String[]{"", "   ", "x".repeat(17), "§cred", "&4red", "<red>hi", "a\\nb", "!!!", "hi\u0000"})
            assertFalse(r.validate(bad).ok(), bad);
        assertFalse(r.validate(null).ok());
        assertEquals("a b", r.validate("a\nb").value(), "control whitespace collapses to one space");
    }

    @Test void flairBlocksStaffImpersonationButNotLookalikeWords() {
        FlairRules r = new FlairRules(16, List.of());
        assertFalse(r.validate("Admin").ok());
        assertFalse(r.validate("server owner").ok());
        assertFalse(r.validate("the op").ok());
        assertTrue(r.validate("modern menace").ok(), "reserved words only match whole words");
        assertTrue(r.validate("operation x").ok());
    }

    @Test void flairReservedWordsSeeThroughLeetLookalikesAndZalgo() {
        FlairRules r = new FlairRules(16, List.of());
        for (String bad : new String[]{"4dmin", "0wner", "m0d", "\u0430dmin", "s\u0336e\u0336r\u0336v\u0336e\u0336r\u0336",
                "a\u0301\u0302\u0303b"})
            assertFalse(r.validate(bad).ok(), bad);
        assertTrue(r.validate("caf\u00e9 cr\u00e8me").ok(), "ordinary accents are fine");
        assertTrue(r.validate("modern 4ever").ok());
    }

    @Test void flairBlocklistSeesThroughLeetAndSpacing() {
        FlairRules r = new FlairRules(16, List.of("badword"));
        assertFalse(r.validate("b4d w0rd").ok());
        assertFalse(r.validate("B.A.D.W.O.R.D").ok());
        assertFalse(r.validate("xxbadwordxx").ok());
        assertFalse(r.validate("bad words").ok());
        assertTrue(r.validate("good word").ok());
    }

    @Test void stepsCrossed() {
        List<Long> s = List.of(5L, 10L, 25L);
        assertEquals(List.of(), Steps.crossed(0, 4, s));
        assertEquals(List.of(5L), Steps.crossed(4, 5, s));
        assertEquals(List.of(), Steps.crossed(5, 5, s), "no repeat at the same value");
        assertEquals(List.of(5L, 10L), Steps.crossed(3, 12, s));
        assertEquals(List.of(), Steps.crossed(12, 3, s));
    }

    @Test void seasonDays() {
        Instant start = Instant.parse("2027-01-10T20:00:00Z");
        Season s = new Season(start, 14);
        assertEquals("PRE-SEASON", s.label(start.minusSeconds(1)));
        assertEquals("DAY 1 / 14", s.label(start));
        assertEquals("DAY 1 / 14", s.label(start.plusSeconds(86399)));
        assertEquals("DAY 2 / 14", s.label(start.plusSeconds(86400)));
        assertEquals("DAY 14 / 14", s.label(start.plusSeconds(14 * 86400 - 1)));
        assertEquals("SEASON OVER", s.label(start.plusSeconds(14 * 86400)));
        assertEquals("PRE-SEASON", new Season(null, 14).label(Instant.now()));
        assertEquals(0, new Season(null, 14).day(Instant.now()));
    }

    @Test void dailyTopHandlesTiesNewPlayersAndNoActivity() {
        assertTrue(Daily.top(Map.of("a", 3L), Map.of("a", 3L)).isEmpty());
        var l = Daily.top(Map.of("a", 1L, "b", 0L), Map.of("a", 4L, "b", 2L, "c", 3L)).orElseThrow();
        assertEquals(3, l.delta());
        assertEquals(java.util.Set.of("a", "c"), java.util.Set.copyOf(l.keys()));
        assertEquals(List.of("b"), Daily.top(Map.of("b", 0L), Map.of("b", 1L)).orElseThrow().keys());
    }

    @Test void dailyNextAt() {
        LocalTime nine = LocalTime.of(21, 0);
        ZoneOffset dubai = ZoneOffset.ofHours(4);
        assertEquals(Instant.parse("2027-01-10T17:00:00Z"), Daily.nextAt(Instant.parse("2027-01-10T12:00:00Z"), nine, dubai));
        assertEquals(Instant.parse("2027-01-11T17:00:00Z"), Daily.nextAt(Instant.parse("2027-01-10T17:00:00Z"), nine, dubai), "strictly after");
        assertEquals(Instant.parse("2027-01-11T17:00:00Z"), Daily.nextAt(Instant.parse("2027-01-10T19:00:00Z"), nine, dubai));
    }

    @Test void linesMostSpecificWins() {
        Lines l = new Lines(Map.of(
                "deaths", List.of("generic"),
                "deaths-10", List.of("ten"),
                "deaths@bob", List.of("bob any"),
                "deaths-10@bob", List.of("bob ten"),
                "empty", List.of()), RandomGenerator.of("L64X128MixRandom"));
        assertEquals("bob ten", l.pick("deaths", 10L, "Bob").orElseThrow());
        assertEquals("bob any", l.pick("deaths", 5L, "bob").orElseThrow());
        assertEquals("ten", l.pick("deaths", 10L, "alice").orElseThrow());
        assertEquals("generic", l.pick("deaths", 25L, "alice").orElseThrow());
        assertEquals("generic", l.pick("deaths", null, null).orElseThrow());
        assertTrue(l.pick("empty", null, null).isEmpty());
        assertTrue(l.pick("nope", 1L, "x").isEmpty());
    }
}
