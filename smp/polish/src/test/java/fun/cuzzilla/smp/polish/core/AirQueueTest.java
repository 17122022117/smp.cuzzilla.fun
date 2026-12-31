package fun.cuzzilla.smp.polish.core;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AirQueueTest {
    private static final long S = 1000;
    private final UUID a = new UUID(0, 1), b = new UUID(0, 2);
    private final AirQueue<String> q = new AirQueue<>(new AirQueue.Rules(8 * S, 6, 600 * S, 120 * S, 60 * S));
    private final Set<UUID> busy = new HashSet<>();

    /** "second player line" for everything shown from second {@code from} to {@code to}. */
    private List<String> run(int from, int to, UUID... here) {
        List<String> out = new ArrayList<>();
        for (int s = from; s <= to; s++)
            for (var o : q.tick(s * S, List.of(here), busy::contains)) out.add(s + " " + o.to().getLeastSignificantBits() + " " + o.line());
        return out;
    }

    @Test void oneLineEveryEightSeconds() {
        q.news("x", "one", null, 0);
        q.news("x", "two", null, 0);
        assertEquals(List.of("0 1 one", "0 2 one", "8 1 two", "8 2 two"), run(0, 20, a, b));
    }

    @Test void theSameKindMerges() {
        q.news("first", "f", null, 0);
        q.news("record", "r1", n -> n + " records", 0);
        q.news("other", "o", n -> n + " others", 0);
        q.news("record", "r2", n -> n + " records", 0);
        assertEquals(List.of("0 1 f", "8 1 2 records", "16 1 o"), run(0, 30, a));
    }

    @Test void atMostSixInTenMinutesAndTheRestIsForTheRecap() {
        for (int i = 0; i < 8; i++) q.news("k", "n" + i, null, 0);
        assertEquals(6, run(0, 700, a).size());
        assertEquals(List.of("n6", "n7"), q.takeLeft());
        assertEquals(List.of(), q.takeLeft());
        q.news("k", "later", null, 701 * S);
        assertEquals(List.of("701 1 later"), run(701, 710, a));
    }

    @Test void aFightIsLeftAloneAndHearsItAfter() {
        busy.add(a);
        q.news("k", "one", null, 0);
        q.news("k", "two", null, 0);
        assertEquals(List.of("0 2 one", "8 2 two"), run(0, 30, a, b));
        busy.clear();
        assertEquals(List.of("31 1 one", "39 1 two"), run(31, 60, a, b), "one after the other, in order");
    }

    @Test void whoIsBusyForLongHearsItAfterTwoMinutes() {
        busy.add(a);
        q.news("k", "one", null, 0);
        assertEquals(List.of("120 1 one"), run(0, 200, a));
    }

    @Test void whoLeavesIsForgotten() {
        busy.add(a);
        q.news("k", "one", null, 0);
        run(0, 5, a, b);
        run(6, 7, b);
        busy.clear();
        assertEquals(List.of(), run(8, 200, a, b));
    }

    @Test void oneTitleAMinuteAndNoneInAFight() {
        assertFalse(q.title(a, true, 0));
        assertTrue(q.title(a, false, 0), "the refused one didn't count");
        assertFalse(q.title(a, false, 60 * S - 1));
        assertTrue(q.title(b, false, 1));
        assertTrue(q.title(a, false, 60 * S));
    }
}
