package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WarpCoreTest {
    @Test void alphabetHasNoLookAlikes() {
        for (char bad : "0o1li".toCharArray()) assertEquals(-1, WarpCodes.ALPHABET.indexOf(bad), String.valueOf(bad));
        assertEquals(31, WarpCodes.ALPHABET.length());
        assertEquals(WarpCodes.ALPHABET.length(), WarpCodes.ALPHABET.chars().distinct().count());
    }

    @Test void generatesValidUniqueCodes() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            String c = WarpCodes.generate(seen::contains);
            assertEquals(c, WarpCodes.normalise(c).orElseThrow());
            assertTrue(seen.add(c));
        }
        assertTrue(WarpCodes.generate(s -> false).matches("[" + WarpCodes.ALPHABET + "]{6}"));
    }

    @Test void givesUpWhenEverythingIsTaken() {
        assertThrows(IllegalStateException.class, () -> WarpCodes.generate(s -> true, new Random(1)));
    }

    @Test void prettyAndForgivingInput() {
        assertEquals("k7q-2mx", WarpCodes.pretty("k7q2mx"));
        assertEquals("k7q2mx", WarpCodes.normalise("K7Q-2MX").orElseThrow());
        assertEquals("k7q2mx", WarpCodes.normalise(" k7q 2mx ").orElseThrow());
        for (String bad : new String[]{null, "", "k7q2m", "k7q2mxx", "k0q2mx", "k1q2mx", "set", "k7q-2m!"})
            assertTrue(WarpCodes.normalise(bad).isEmpty(), String.valueOf(bad));
    }

    @Test void cooldown() {
        var t = new Throttle<String>();
        assertEquals(0, t.cooldownLeft("a", 1000, 300_000));
        assertNull(t.lastSuccess("a"));
        t.success("a", 1000);
        assertEquals(300_000, t.cooldownLeft("a", 1000, 300_000));
        assertEquals(1, t.cooldownLeft("a", 300_999, 300_000));
        assertEquals(0, t.cooldownLeft("a", 301_000, 300_000));
        assertEquals(1000L, t.lastSuccess("a"));
    }

    @Test void wrongCodeLimit() {
        var t = new Throttle<String>();
        for (int i = 0; i < 5; i++) assertTrue(t.fail("a", i * 1000L, 5, 600_000));
        assertEquals(595_000, t.blockedFor("a", 5_000, 5, 600_000), "the oldest failure (t=0) frees a try at t=600s");
        assertFalse(t.fail("a", 5_000, 5, 600_000), "the 6th failure in the window is blocked");
        assertEquals(0, t.blockedFor("b", 0, 5, 600_000));
        // after the window everything ages out
        assertEquals(0, t.blockedFor("a", 700_000, 5, 600_000));
        assertTrue(t.fail("a", 700_000, 5, 600_000));
    }

    @Test void labelsRefusePlaceholderSyntax() {
        assertTrue(WarpCodes.label("${CFG_FORWARDING_SECRET}").isEmpty());
        assertTrue(WarpCodes.label("a$b").isEmpty());
        assertTrue(WarpCodes.label("{x}").isEmpty());
        assertEquals("base", WarpCodes.label("  ba\u0007se ").orElseThrow());
        assertEquals(WarpCodes.LABEL_MAX, WarpCodes.label("x".repeat(50)).orElseThrow().length());
        assertEquals("", WarpCodes.label("").orElseThrow());
    }
}
