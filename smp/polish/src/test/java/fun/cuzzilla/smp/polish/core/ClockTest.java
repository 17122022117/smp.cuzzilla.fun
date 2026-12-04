package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;

import static org.junit.jupiter.api.Assertions.*;

class ClockTest {
    @Test void followsTheBaseAndMovesForwardOnly() {
        Instant t0 = Instant.parse("2027-02-08T00:00:00Z");
        Clock c = new Clock(InstantSource.fixed(t0));
        assertEquals(t0, c.now());
        assertEquals(t0.toEpochMilli(), c.millis());
        c.advance(Duration.ofMinutes(10));
        assertEquals(t0.plusSeconds(600), c.now());
        assertEquals(600_000, c.offsetMillis());
        assertThrows(IllegalArgumentException.class, () -> c.advance(Duration.ofSeconds(-1)));
        assertEquals(t0.plusSeconds(600), c.now(), "a refused jump changes nothing");
        c.advance(Duration.ZERO);
        assertEquals(600_000, c.offsetMillis());
    }

    @Test void systemClockIsReal() {
        long before = System.currentTimeMillis();
        long now = Clock.system().millis();
        assertTrue(now >= before && now <= System.currentTimeMillis());
    }
}
