package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class HandlerLogTest {
    private final List<LogRecord> lines = new ArrayList<>();
    private final HandlerLog log;

    HandlerLogTest() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        l.addHandler(new Handler() {
            @Override public void publish(LogRecord r) { lines.add(r); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        log = new HandlerLog(l);
    }

    private static RuntimeException bug() { return new IllegalArgumentException("one"); }

    private static RuntimeException otherBug() { return new IllegalArgumentException("two"); }

    @Test void saysWhoAndWhatWithTheStackTrace() {
        RuntimeException e = bug();
        log.failed("smp:car 1", "Steve", e, 0);
        assertEquals(1, lines.size());
        assertEquals(Level.WARNING, lines.getFirst().getLevel());
        assertTrue(lines.getFirst().getMessage().contains("smp:car 1"), lines.getFirst().getMessage());
        assertTrue(lines.getFirst().getMessage().contains("Steve"), lines.getFirst().getMessage());
        assertSame(e, lines.getFirst().getThrown());
    }

    @Test void aFloodIsOneEntryAMinuteAndTheNextSaysHowManyWereLeftOut() {
        for (int i = 0; i < 1200; i++) log.failed("smp:car 1", i % 2 == 0 ? "Steve" : "Alex", bug(), i * 50L);   // a minute, 20 a second
        assertEquals(1, lines.size());
        log.failed("smp:car 1", "Alex", bug(), 60_000);
        assertEquals(2, lines.size());
        assertTrue(lines.get(1).getMessage().contains("1199 more"), lines.get(1).getMessage());
        log.failed("smp:car 1", "Alex", bug(), 200_000);
        assertEquals(3, lines.size());
        assertTrue(!lines.get(2).getMessage().contains("more"), lines.get(2).getMessage());
    }

    @Test void anotherMessageAnotherExceptionOrAnotherPlaceIsAnotherKind() {
        log.failed("smp:car 1", "Steve", bug(), 0);
        log.failed("smp:car 6", "Steve", bug(), 1);
        log.failed("smp:car 1", "Steve", new IllegalStateException(), 2);
        log.failed("smp:car 1", "Steve", otherBug(), 3);
        assertEquals(4, lines.size());
        log.failed("smp:car 1", "Steve", otherBug(), 4);
        assertEquals(4, lines.size());
    }

    @Test void anExceptionWithoutAStackTraceIsLoggedToo() {
        RuntimeException bare = new RuntimeException("x", null, false, false) { };
        log.failed("smp:qol 3", "Steve", bare, 0);
        log.failed("smp:qol 3", "Steve", bare, 1);
        assertEquals(1, lines.size());
    }
}
