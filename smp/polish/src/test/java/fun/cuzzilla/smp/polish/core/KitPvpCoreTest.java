package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KitPvpCoreTest {
    static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);

    Streaks s() {
        return new Streaks(List.of(3, 5, 10, 15), 5, 5, 15_000);
    }

    @Test void killsDeathsStreaksAndBest() {
        Streaks s = s();
        for (int i = 0; i < 3; i++) s.death(B, A, 1000 + i * Streaks.REPEAT_MS);
        assertEquals(3, s.get(A).kills);
        assertEquals(3, s.get(A).streak);
        assertEquals(3, s.get(B).deaths);
        s.death(A, B, 1000 + 3 * Streaks.REPEAT_MS);
        assertEquals(0, s.get(A).streak);
        assertEquals(3, s.get(A).best, "best survives the streak ending");
        assertEquals(1, s.get(A).deaths);
        assertEquals(1, s.get(B).kills);
    }

    @Test void farmingTheSameVictimPaysOnce() {
        Streaks s = s();
        for (int i = 0; i < 10; i++) s.death(B, A, 1000 + i * 10_000);          // an alt, killed again and again
        assertEquals(1, s.get(A).kills, "only the first kill of that pair counts");
        assertEquals(1, s.get(A).streak);
        assertEquals(10, s.get(B).deaths, "the victim's deaths still count");
        s.death(C, A, 50_000);                                                 // someone else: counts
        assertEquals(2, s.get(A).streak);
        s.death(B, A, 1000 + Streaks.REPEAT_MS);                               // the same pair, later: counts again
        assertEquals(3, s.get(A).kills);
    }

    @Test void announcesAtTheListThenEveryFive() {
        Streaks s = s();
        assertFalse(s.announces(1));
        assertTrue(s.announces(3));
        assertTrue(s.announces(5));
        assertFalse(s.announces(12));
        assertTrue(s.announces(15));
        assertFalse(s.announces(17));
        assertTrue(s.announces(20));
        assertTrue(s.announces(25));
        assertFalse(new Streaks(List.of(), 5, 0, 0).announces(3));
        assertTrue(new Streaks(List.of(), 5, 0, 0).announces(5));
    }

    @Test void bountyGoesUpAtFiveGrowsAndIsClaimedOnce() {
        Streaks s = s();
        Streaks.Outcome o = null;
        for (int i = 0; i < 5; i++) o = s.death(B, A, i * Streaks.REPEAT_MS);
        assertTrue(o.bountyUp(), "5th kill puts the bounty up");
        assertTrue(o.announce());
        assertEquals(5, s.bounty(A));
        o = s.death(B, A, 5 * Streaks.REPEAT_MS);
        assertFalse(o.bountyUp(), "already wanted: not announced again");
        assertEquals(6, s.bounty(A));
        o = s.death(A, C, 6 * Streaks.REPEAT_MS);
        assertEquals(6, o.bountyClaimed());
        assertEquals(6, o.victimStreakLost());
        assertEquals(1, s.get(C).bounties);
        assertEquals(0, s.bounty(A));
        assertFalse(s.wanted(A));
        assertEquals(0, s.death(B, C, 0).bountyClaimed(), "B was never wanted");
        assertEquals(0, new Streaks(List.of(), 5, 0, 0).bounty(A), "bountyStart 0 = bounties off");
    }

    @Test void creditGoesToTheLastHitterInsideTheWindow() {
        Streaks s = s();
        s.hit(B, A, 1000);
        assertTrue(s.tagged(B, 10_000));
        assertEquals(A, s.death(B, null, 10_000).killer(), "fell after a hit: A gets the kill");
        s.hit(B, A, 1000);
        assertNull(s.death(B, null, 20_000).killer(), "window passed: nobody");
        assertFalse(s.tagged(B, 20_000));
        s.hit(B, B, 1000);
        assertNull(s.lastAttacker(B, 1000), "self-hits don't tag");
        s.hit(B, null, 1000);
        assertNull(s.lastAttacker(B, 1000));
        s.hit(B, A, 1000);
        assertEquals(C, s.death(B, C, 1000).killer(), "the killing blow beats the tag");
        assertNull(s.lastAttacker(B, 1000), "death clears the tag");
        s.hit(B, A, 1000);
        assertEquals(A, s.death(B, B, 1000).killer(), "killed yourself (own arrow): the tag decides");
    }

    @Test void deathWithoutKillerStillCountsAndEndsTheStreak() {
        Streaks s = s();
        for (int i = 0; i < 6; i++) s.death(B, A, i * Streaks.REPEAT_MS);
        Streaks.Outcome o = s.death(A, null, 6 * Streaks.REPEAT_MS);
        assertNull(o.killer());
        assertEquals(6, o.victimStreakLost());
        assertEquals(6, o.bountyClaimed(), "the bounty is lost (the plugin says it went unclaimed)");
        assertEquals(0, s.get(A).streak);
        assertEquals(1, s.get(A).deaths);
    }

    @Test void kitUsageAndRatio() {
        Streaks s = s();
        s.seen(A, "alex");
        s.usedKit(A, "archer");
        s.usedKit(A, "tank");
        s.usedKit(A, "archer");
        assertEquals("archer", s.get(A).favouriteKit());
        assertEquals("", s.get(B).favouriteKit());
        assertEquals("alex", s.all().get(A).name);
        Streaks.Record r = new Streaks.Record();
        r.kills = 4;
        assertEquals(4.0, Streaks.ratio(r));
        r.deaths = 2;
        assertEquals(2.0, Streaks.ratio(r));
    }

    @Test void kitLinesParse() {
        assertEquals(new KitSpec.Item("iron_sword", 1, Map.of("sharpness", 1, "unbreaking", 3)),
                KitSpec.item("iron_sword sharpness:1 unbreaking:3"));
        assertEquals(new KitSpec.Item("arrow", 16, Map.of()), KitSpec.item(" ARROW 16 "));
        assertEquals(new KitSpec.Item("bow", 1, Map.of("infinity", 1)), KitSpec.item("minecraft:bow infinity:1"));
        assertEquals(new KitSpec.Effect("speed", 0, 0), KitSpec.effect("speed 0"));
        assertEquals(new KitSpec.Effect("strength", 1, 15), KitSpec.effect("Strength 1 15"));
        assertEquals(2, KitSpec.items(List.of("a", "b 2")).size());
        assertEquals(1, KitSpec.effects(List.of("speed 0")).size());
        for (String bad : List.of("", "arrow 65", "arrow 0", "bow infinity", "bow infinity:x", "bow sharpness:11"))
            assertThrows(IllegalArgumentException.class, () -> KitSpec.item(bad), bad);
        for (String bad : List.of("speed", "speed x", "speed 5", "speed 0 x", "speed 0 1 2"))
            assertThrows(IllegalArgumentException.class, () -> KitSpec.effect(bad), bad);
    }

    @Test void safeZoneIsACylinder() {
        assertTrue(KitSpec.inZone(0, 0, 0, 0, 10));
        assertTrue(KitSpec.inZone(6, 8, 0, 0, 10));
        assertFalse(KitSpec.inZone(8, 8, 0, 0, 10));
        // box from two corner blocks, any order, both blocks fully inside
        assertTrue(KitSpec.inBox(-5.0, 3.0, -5, 3, 4, -6));
        assertTrue(KitSpec.inBox(4.99, -6.0, -5, 3, 4, -6));
        assertTrue(KitSpec.inBox(4.5, 3.99, 4, -6, -5, 3));
        assertFalse(KitSpec.inBox(5.0, 0, -5, 3, 4, -6), "past the far edge of the corner block");
        assertFalse(KitSpec.inBox(-5.01, 0, -5, 3, 4, -6));
        assertFalse(KitSpec.inBox(0, 4.0, -5, 3, 4, -6));
        assertTrue(KitSpec.inZone(-943.5, -99.5, -943, -99, 1));
    }
}
