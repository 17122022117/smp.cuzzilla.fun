package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.TvPlay.Added;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Queue, votes, lengths and the shared moment of one TV. */
class TvPlayTest {
    static final UUID A = new UUID(1, 1), B = new UUID(2, 2), C = new UUID(3, 3);
    final TvPlay p = new TvPlay();

    static TvLink.Source video(int n) { return new TvLink.Source(TvLink.Kind.YOUTUBE, String.format("video%06d", n), 0); }
    Added add(int n, UUID by) { return p.add(video(n), "title " + n, "channel", by, "x", 3, 2, 1000); }

    @Test void theFirstPlaysAndTheOthersWait() {
        assertEquals(Added.NOW, add(1, A));
        assertEquals(Added.QUEUED, add(2, A));
        assertEquals(Added.TWICE, add(2, B));
        assertEquals(Added.QUEUED, add(3, A));
        assertEquals(Added.YOURS_FULL, add(4, A));
        assertEquals(Added.QUEUED, add(4, B));
        assertEquals(Added.FULL, add(5, C));
        assertEquals(3000, p.clock().position(4000));
        p.next(5000);
        assertEquals("title 2", p.current().title());
        assertEquals(0, p.clock().position(5000));
        assertTrue(p.remove(p.queue().get(0).n()));
        p.next(6000);
        p.next(7000);
        assertNull(p.current());
        assertFalse(p.clock().playing());
        assertEquals(Added.NOW, add(6, A));
    }

    @Test void twoThirdsOfThoseWatchingSkip() {
        assertEquals(1, TvPlay.needed(0, 0.66));
        assertEquals(1, TvPlay.needed(1, 0.66));
        assertEquals(2, TvPlay.needed(2, 0.66));
        assertEquals(2, TvPlay.needed(3, 0.66));
        assertEquals(3, TvPlay.needed(4, 0.66));
        add(1, A);
        add(2, A);
        assertFalse(p.vote(A, u -> true, 3, 0.66, 2000));
        assertFalse(p.vote(A, u -> true, 3, 0.66, 2000), "one vote each");
        assertFalse(p.vote(B, u -> !u.equals(A), 3, 0.66, 2000), "a vote leaves with its player");
        assertTrue(p.vote(C, u -> true, 3, 0.66, 2000));
        assertEquals("title 2", p.current().title());
        assertEquals(0, p.votes());
    }

    @Test void theMiddleReportIsTheLength() {
        add(1, A);
        int n = p.current().n();
        p.length(A, n, 60_000);
        p.length(B, n, 60_100);
        p.length(C, n, 11 * 3600_000L);
        assertEquals(60_100, p.lengthMs());
        p.length(C, n + 1, 5000);
        p.length(C, n, -5);
        p.length(C, n, Long.MAX_VALUE);
        assertEquals(60_100, p.lengthMs());
        assertFalse(p.tick(1000 + 60_100));
        assertTrue(p.tick(1000 + 60_100 + TvPlay.TAIL_MS));
        assertNull(p.current());
    }

    @Test void aBrokenVideoGoesWhenItIsBrokenForMostOfThem() {
        add(1, A);
        add(2, A);
        int n = p.current().n();
        assertFalse(p.broken(A, n, u -> true, 3, 2000));
        assertFalse(p.broken(A, n, u -> true, 3, 2000));
        assertTrue(p.broken(B, n, u -> true, 3, 2000));
        assertFalse(p.broken(C, n, u -> true, 1, 2000), "about the one before");
        assertEquals("title 2", p.current().title());
    }

    @Test void nobodyThereHoldsTheVideoAndAPauseStaysAPause() {
        add(1, A);
        assertTrue(p.nobody(11_000));
        assertTrue(p.somebody(500_000));
        assertEquals(10_000, p.clock().position(500_000));
        assertTrue(p.pause(501_000));
        assertFalse(p.nobody(502_000));
        assertFalse(p.somebody(503_000));
        assertFalse(p.clock().playing());
    }

    @Test void aSeekStaysInTheVideo() {
        add(1, A);
        p.length(A, p.current().n(), 60_000);
        p.seek(90_000, 2000);
        assertEquals(59_000, p.clock().position(2000));
        p.seek(-4, 2000);
        assertEquals(0, p.clock().position(2000));
    }

    @Test void afterARestartItIsWhereItWouldBe() {
        add(1, A);
        add(2, B);
        p.length(A, p.current().n(), 60_000);
        TvPlay q = TvPlay.restore(p.current(), p.clock(), p.queue(), true, false, p.lengthMs());
        assertEquals(30_000, q.clock().position(31_000));
        assertEquals(60_000, q.lengthMs());
        assertTrue(q.locked());
        assertTrue(q.tick(1_000_000));
        assertEquals("title 2", q.current().title());
        assertEquals(Added.QUEUED, q.add(video(9), "", "", A, "", 3, 2, 0));
        assertEquals(3, q.queue().get(0).n());
        assertNull(TvPlay.restore(null, p.clock(), List.of(), false, true, 5).current());
    }
}
