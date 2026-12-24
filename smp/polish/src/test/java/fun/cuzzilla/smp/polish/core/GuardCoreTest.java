package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GuardCoreTest {
    private static LagPolicy policy() {
        // alert >40 for 30 s (cooldown 900 s); the view distance is ViewCap's (ViewCapTest)
        return new LagPolicy(new LagPolicy.Limits(40, 30, 900));
    }

    @Test void healthyServerDoesNothing() {
        var p = policy();
        for (long t = 0; t < 3_600_000; t += 5000) assertFalse(p.sample(12, t));
    }

    @Test void sustainedLagAlertsOnceThenCoolsDown() {
        var p = policy();
        int alerts = 0;
        for (long t = 0; t <= 600_000; t += 5000) if (p.sample(50, t)) alerts++;
        assertEquals(1, alerts, "one alert per cooldown");
        int later = 0;
        for (long t = 905_000; t <= 1_000_000; t += 5000) if (p.sample(50, t)) later++;
        assertEquals(1, later, "alerts again after the cooldown");
    }

    @Test void shortSpikesNeverAlert() {
        var p = policy();
        for (long t = 0; t < 600_000; t += 5000) {
            double ms = (t / 5000) % 4 == 0 ? 200 : 15;   // 1 in 4 samples spikes
            assertFalse(p.sample(ms, t));
        }
    }

    @Test void signsAndBooks() {
        assertTrue(TextLimits.signOk(List.of("hello", "", "x".repeat(90), "a"), 90));
        assertFalse(TextLimits.signOk(List.of("x".repeat(91)), 90));
        assertFalse(TextLimits.signOk(Collections.nCopies(5, "a"), 90));
        assertTrue(TextLimits.signOk(java.util.Arrays.asList("a", null), 90));
        assertTrue(TextLimits.bookOk(Collections.nCopies(50, "x".repeat(500)), 50, 1024, 25600));
        assertFalse(TextLimits.bookOk(Collections.nCopies(51, "x"), 50, 1024, 25600));
        assertFalse(TextLimits.bookOk(List.of("x".repeat(1025)), 50, 1024, 25600));
        assertFalse(TextLimits.bookOk(Collections.nCopies(30, "x".repeat(1000)), 50, 1024, 25600));
        assertTrue(TextLimits.bookOk(java.util.Arrays.asList("a", null), 50, 1024, 25600));
    }

    @Test void meterRemembersTheLastWindow() {
        var m = new RedstoneMeter<String>(new RedstoneMeter.Limits(100, 1000, 3, 30, 600, 600));
        m.add("c", 40);
        m.second(1);
        assertEquals(40, m.lastScore("c"));
        assertEquals(0, m.lastScore("other"));
    }
}
