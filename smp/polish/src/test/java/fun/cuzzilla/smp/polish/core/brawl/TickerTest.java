package fun.cuzzilla.smp.polish.core.brawl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class TickerTest {
    private static void ticks(Ticker<String> t, int n) { for (int i = 0; i < n; i++) t.tick(); }

    @Test void aLineStandsForItsTimeAndGoes() {
        Ticker<String> t = new Ticker<>(80, 30, 4);
        assertNull(t.now());
        t.add("a");
        ticks(t, 1);
        assertEquals("a", t.now());
        assertEquals(1, t.part());
        ticks(t, 79);
        assertEquals("a", t.now());
        ticks(t, 1);
        assertNull(t.now());
    }

    @Test void theNextOneHurriesItButLeavesTimeToRead() {
        Ticker<String> t = new Ticker<>(80, 30, 4);
        t.add("a");
        t.add("b");
        ticks(t, 30);
        assertEquals("a", t.now());
        ticks(t, 1);
        assertEquals("b", t.now());
    }

    @Test void ofTooManyTheOldestGo() {
        Ticker<String> t = new Ticker<>(80, 30, 2);
        for (String s : new String[] {"a", "b", "c"}) t.add(s);
        ticks(t, 1);
        assertEquals("b", t.now());
        t.clear();
        assertNull(t.now());
        ticks(t, 1);
        assertNull(t.now());
    }
}
