package fun.cuzzilla.smp.polish.core;

import static fun.cuzzilla.smp.polish.core.FairRules.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class FairRulesTest {
    private static final Doer FINE = new Doer(true, true, false);
    private static final Victim SOMEBODY = new Victim(false, false, 0, 5 * HOUR, false, false);
    private final UUID a = new UUID(0, 1), b = new UUID(0, 2), c = new UUID(0, 3);
    private final Kills k = new Kills();

    @Test void whoCounts() {
        assertEquals(Verdict.OK, doer(FINE));
        assertEquals(Verdict.WORLD, doer(new Doer(false, true, false)), "test plot, side servers, museum");
        assertEquals(Verdict.MODE, doer(new Doer(true, false, false)));
        assertEquals(Verdict.AFK, doer(new Doer(true, true, true)));
    }

    @Test void mobs() {
        assertEquals(Verdict.UNNATURAL, k.mob(a, FINE, false, 0));
        assertEquals(Verdict.AFK, k.mob(a, new Doer(true, true, true), true, 0));
        for (int i = 0; i < MOBS_AN_HOUR; i++) assertEquals(Verdict.OK, k.mob(a, FINE, true, i));
        assertEquals(Verdict.FARM, k.mob(a, FINE, true, HOUR - 1));
        assertEquals(Verdict.OK, k.mob(b, FINE, true, HOUR - 1), "somebody else has their own hour");
        assertEquals(Verdict.OK, k.mob(a, FINE, true, HOUR));
    }

    @Test void victimsThatDontCount() {
        long now = 10 * DAY;
        assertEquals(Verdict.SELF, k.player(a, a, FINE, new Victim(true, false, 0, 5 * HOUR, false, false), now, 1));
        assertEquals(Verdict.FRIENDS, k.player(a, b, FINE, new Victim(false, true, 0, 5 * HOUR, false, false), now, 1));
        assertEquals(Verdict.FRIENDS, k.player(a, b, FINE, new Victim(false, false, now - DAY + 1, 5 * HOUR, false, false), now, 1));
        assertEquals(Verdict.SAME_ADDRESS, k.player(a, b, FINE, new Victim(false, false, 0, 5 * HOUR, false, true), now, 1));
        assertEquals(Verdict.VICTIM_AFK, k.player(a, b, FINE, new Victim(false, false, 0, 5 * HOUR, true, false), now, 1));
        assertEquals(Verdict.NEW_VICTIM, k.player(a, b, FINE, new Victim(false, false, 0, 2 * HOUR - 1, false, false), now, 1));
        assertEquals(Verdict.OK, k.player(a, b, FINE, new Victim(false, false, now - DAY, 2 * HOUR, false, false), now, 1), "refusals used nothing up");
    }

    @Test void theSameVictim() {
        assertEquals(Verdict.OK, k.player(a, b, FINE, SOMEBODY, 0, 1));
        assertEquals(Verdict.AGAIN, k.player(a, b, FINE, SOMEBODY, SAME_APART - 1, 1));
        assertEquals(Verdict.OK, k.player(a, c, FINE, SOMEBODY, 1, 1));
        assertEquals(Verdict.OK, k.player(b, a, FINE, SOMEBODY, 1, 1), "the other way round is another pair");
        assertEquals(Verdict.OK, k.player(a, b, FINE, SOMEBODY, SAME_APART, 1));
        assertEquals(Verdict.OK, k.player(a, b, FINE, SOMEBODY, 2 * SAME_APART, 1));
        assertEquals(Verdict.AGAIN, k.player(a, b, FINE, SOMEBODY, 3 * SAME_APART, 1), "three a day");
        assertEquals(Verdict.OK, k.player(a, b, FINE, SOMEBODY, 3 * SAME_APART, 2));
    }
}
