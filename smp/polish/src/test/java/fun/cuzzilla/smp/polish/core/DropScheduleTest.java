package fun.cuzzilla.smp.polish.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DropScheduleTest {
    static final ZoneId Z = ZoneId.of("+04:00");
    final DropSchedule s = new DropSchedule(Z, LocalTime.of(18, 0), LocalTime.of(23, 0), 3, Duration.ofHours(36));

    @Test void slotsFallInTheWindowAndKeepTheGap() {
        Random r = new Random(1);
        Instant t = Instant.parse("2026-12-10T10:00:00Z");
        int n = 0;
        Instant end = t.plus(Duration.ofDays(70));
        while (t.isBefore(end)) {
            Instant next = s.next(t, r);
            assertTrue(Duration.between(t, next).compareTo(Duration.ofHours(36)) >= 0, t + " -> " + next);
            assertTrue(s.inWindow(next), next.atZone(Z).toString());
            t = next;
            n++;
        }
        assertTrue(n >= 20 && n <= 40, "about 3 a week over 10 weeks: " + n);
    }

    @Test void stepsDependOnPlayersAndTheWindow() {
        Instant slot = Instant.parse("2026-12-10T15:30:00Z");                 // 19:30 local
        assertEquals(DropSchedule.Step.WAIT, s.step(slot.minusSeconds(1), slot, 5, 2));
        assertEquals(DropSchedule.Step.LAND, s.step(slot, slot, 2, 2));
        assertEquals(DropSchedule.Step.RETRY_LATER, s.step(slot.plusSeconds(600), slot, 1, 2));
        // after the window: never lands, people or not; the slot waits for the next evening
        assertEquals(DropSchedule.Step.WAIT, s.step(Instant.parse("2026-12-10T19:30:00Z"), slot, 1, 2)); // 23:30
        assertEquals(DropSchedule.Step.WAIT, s.step(Instant.parse("2026-12-10T19:30:00Z"), slot, 3, 2));
        assertEquals(DropSchedule.Step.WAIT, s.step(Instant.parse("2026-12-11T10:00:00Z"), slot, 5, 2), "next day 14:00: not in the window");
        assertEquals(DropSchedule.Step.LAND, s.step(Instant.parse("2026-12-11T15:00:00Z"), slot, 2, 2), "next evening 19:00: the missed slot lands");
        assertEquals(DropSchedule.Step.RETRY_LATER, s.step(Instant.parse("2026-12-11T15:00:00Z"), slot, 1, 2));
    }

    @Test void windowParsingAndBadWindows() {
        LocalTime[] w = DropSchedule.window(" 18:00 - 23:00 ");
        assertEquals(LocalTime.of(18, 0), w[0]);
        assertEquals(LocalTime.of(23, 0), w[1]);
        assertThrows(IllegalArgumentException.class, () -> DropSchedule.window("18:00"));
        assertThrows(IllegalArgumentException.class, () -> new DropSchedule(Z, LocalTime.of(23, 0), LocalTime.of(18, 0), 3, Duration.ZERO));
    }

    @Test void podLocksThenClaimsOnceThenGoesQuiet() {
        DropPod p = DropPod.landing("world", 1, 64, 2, 1000, 600_000, 1_800_000);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertTrue(p.locked(1000));
        assertEquals("10:00", DropPod.clock(p.remainingMs(1000)));
        assertEquals("0:01", DropPod.clock(1));
        assertFalse(p.claim(a, "a", 2000), "locked: no claim");
        assertFalse(p.gone(2000, true));
        assertTrue(p.claim(a, "a", 601_000));
        assertFalse(p.claim(b, "b", 601_001), "only the first");
        assertEquals("a", p.claimedName);
        assertFalse(p.gone(700_000, false));
        assertTrue(p.gone(700_000, true), "emptied after the claim");
        DropPod q = DropPod.landing("world", 1, 64, 2, 0, 10, 20);
        assertTrue(q.gone(30, false), "despawn time");
        assertEquals("world:1:64:2", q.key());
        DropPod e = new DropPod("w", 0, 0, 0, 5, 6, 7);
        assertEquals(6, e.unlockAt);
        assertEquals(7, e.despawnAt);
    }
}
