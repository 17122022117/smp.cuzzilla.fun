package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GuardCoreTest {
    private static LagPolicy policy() {
        // alert >40 for 30 s (cooldown 900 s); lower >45 for 20 s; raise <30 for 120 s; view 10 → min 6
        return new LagPolicy(new LagPolicy.Limits(40, 30, 900, 45, 20, 30, 120, 6, 10));
    }

    @Test void healthyServerDoesNothing() {
        var p = policy();
        for (long t = 0; t < 3_600_000; t += 5000) {
            var d = p.sample(12, t);
            assertFalse(d.alert());
            assertEquals(10, d.view());
        }
    }

    @Test void sustainedLagAlertsOnceThenCoolsDown() {
        var p = policy();
        int alerts = 0;
        for (long t = 0; t <= 600_000; t += 5000) if (p.sample(50, t).alert()) alerts++;
        assertEquals(1, alerts, "one alert per cooldown");
        int later = 0;
        for (long t = 905_000; t <= 1_000_000; t += 5000) if (p.sample(50, t).alert()) later++;
        assertEquals(1, later, "alerts again after the cooldown");
    }

    @Test void shortSpikesNeverAlertOrLower() {
        var p = policy();
        for (long t = 0; t < 600_000; t += 5000) {
            double ms = (t / 5000) % 4 == 0 ? 200 : 15;   // 1 in 4 samples spikes
            var d = p.sample(ms, t);
            assertFalse(d.alert());
            assertEquals(10, d.view());
        }
    }

    @Test void viewStepsDownToTheMinimumAndBackUp() {
        var p = policy();
        long t = 0;
        for (; t <= 300_000; t += 5000) p.sample(60, t);
        assertEquals(6, p.view(), "never below the minimum");
        // between raise and lower thresholds: hold
        for (long u = t; u < t + 600_000; u += 5000) assertEquals(6, p.sample(35, u).view());
        t += 600_000;
        int prev = p.view();
        long firstRaise = -1;
        for (long u = t; u <= t + 1_200_000; u += 5000) {
            int v = p.sample(10, u).view();
            if (v > prev && firstRaise < 0) firstRaise = u - t;
            assertTrue(v - prev <= 1, "one step at a time");
            prev = v;
        }
        assertEquals(10, p.view(), "back to the base view");
        assertTrue(firstRaise >= 120_000, "only after a quiet window: " + firstRaise);
    }

    @Test void oneStepPerWindow() {
        var p = policy();
        p.sample(60, 0);
        assertEquals(10, p.sample(60, 15_000).view());
        assertEquals(9, p.sample(60, 20_000).view());
        assertEquals(9, p.sample(60, 35_000).view());
        assertEquals(8, p.sample(60, 40_000).view());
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
