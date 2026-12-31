package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.Duel.Phase;
import fun.cuzzilla.smp.polish.core.Duel.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DuelTest {
    static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3);
    static final Duel.Rules RULES = new Duel.Rules(3, 3000, 120_000, 3000);
    long now = 1000;
    Duel d = new Duel(A, B, RULES, now);

    /** Ticks until something else than a count comes. */
    Step next() {
        for (int i = 0; i < 4000; i++) {
            now += 50;
            Step s = d.tick(now, 20, 20);
            if (s != Step.NONE && s != Step.COUNT && s != Step.HURRY) return s;
        }
        throw new AssertionError("nothing happened");
    }

    void round(UUID... down) {
        assertEquals(Step.GO, next());
        for (UUID u : down) assertTrue(d.down(u));
        assertEquals(Step.ROUND_OVER, next());
    }

    @Test void twoRoundsWinIt() {
        round(B);
        assertEquals(A, d.lastWinner());
        assertEquals(Step.NEXT_ROUND, next());
        round(A);
        assertEquals(Step.NEXT_ROUND, next());
        assertEquals(3, d.round());
        round(B);
        assertEquals(Step.FINISHED, next());
        assertEquals(A, d.winner());
        assertEquals(2, d.wins(A));
        assertEquals(1, d.wins(B));
        assertTrue(d.counts());
    }

    @Test void itCountsDownFromThree() {
        List<Integer> counts = new ArrayList<>();
        for (Step s = Step.NONE; s != Step.GO; ) {
            s = d.tick(now, 20, 20);
            if (s == Step.COUNT) counts.add(d.count());
            now += 50;
        }
        assertEquals(List.of(3, 2, 1), counts);
    }

    @Test void bothInOneTickIsNobodysPointAndPlayedAgain() {
        round(A, B);
        assertNull(d.lastWinner());
        assertEquals(Step.NEXT_ROUND, next());
        assertEquals(0, d.wins(A) + d.wins(B));
        round(B);
        next();
        round(B);
        assertEquals(Step.FINISHED, next());
        assertEquals(A, d.winner());
    }

    @Test void drawsDoNotGoOnForEver() {
        for (int i = 0; i < 4; i++) {
            round(A, B);
            assertEquals(Step.NEXT_ROUND, next());
        }
        round(A, B);
        assertEquals(Step.FINISHED, next());
        assertNull(d.winner());
        assertFalse(d.counts());
    }

    @Test void nothingCountsOutsideARound() {
        assertFalse(d.down(A), "still counting down");
        round(B);
        assertFalse(d.down(A), "an arrow that was still in the air");
        assertEquals(1, d.wins(A));
        assertFalse(d.down(C), "not one of the two");
    }

    @Test void leavingLosesButNotBeforeItBegan() {
        d.leave(A);
        assertEquals(Phase.OVER, d.phase());
        assertNull(d.winner());
        assertFalse(d.counts());
        d = new Duel(A, B, RULES, now);
        next();
        d.leave(C);
        assertEquals(Phase.FIGHT, d.phase());
        d.leave(A);
        assertEquals(B, d.winner());
        assertTrue(d.forfeited());
        assertFalse(d.counts(), "two friends taking turns leaving get nothing for it");
        d.leave(B);
        assertEquals(B, d.winner(), "the other one leaving too changes nothing");
        assertEquals(Step.NONE, d.tick(now + 99_999, 0, 0));
    }

    @Test void leavingARealFightCounts() {
        next();
        d.hurt(A, 6);
        d.hurt(B, 20);
        d.hurt(A, 4);
        d.leave(A);
        assertTrue(d.counts(), "half their health gone, then the page closed: that is losing");
        d = new Duel(A, B, RULES, now);
        d.hurt(A, 20);                                    // before the round: nothing
        next();
        d.hurt(A, 9.5);
        d.hurt(B, 20);
        d.leave(A);
        assertFalse(d.counts());
        d = new Duel(A, B, RULES, now);
        round(B);
        d.leave(A);
        assertEquals(B, d.winner());
        assertTrue(d.counts(), "a round was over: leaving while ahead still gives it away");
    }

    @Test void aDecidedDuelStaysDecided() {
        round(B);
        next();
        round(B);
        d.leave(A);
        assertEquals(A, d.winner(), "2:0, and the winner's page closed before the title came");
        assertFalse(d.forfeited());
    }

    @Test void timeUpGoesToWhoeverHasMoreHealth() {
        next();
        now += 111_000;
        assertEquals(Step.HURRY, d.tick(now, 8, 12));
        assertEquals(Step.NONE, d.tick(now + 50, 8, 12));
        now += 10_000;
        assertEquals(Step.ROUND_OVER, d.tick(now, 8, 12));
        assertEquals(B, d.lastWinner());
        assertEquals(Step.NEXT_ROUND, next());
        next();
        now += 121_000;
        assertEquals(Step.ROUND_OVER, d.tick(now, 12, 12.2));
        assertNull(d.lastWinner(), "as good as the same: a draw");
    }

    @Test void nobodyCanDuelThemselves() {
        assertThrows(IllegalArgumentException.class, () -> new Duel(A, A, RULES, 0));
    }

    @Test void heartsForTheWatchers() {
        assertEquals("10", Duel.hearts(20));
        assertEquals("7.5", Duel.hearts(14.2));
        assertEquals("0.5", Duel.hearts(0.1));
        assertEquals("0", Duel.hearts(0));
    }

    // ------------------------------------------------------------------ the pit
    static Set<List<Integer>> reach(int x, int y, int z) {
        Set<List<Integer>> seen = new HashSet<>();
        ArrayDeque<int[]> open = new ArrayDeque<>();
        open.add(new int[]{x, y, z});
        int[][] steps = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!open.isEmpty()) {
            int[] p = open.poll();
            if (DuelPit.solid(DuelPit.at(p[0], p[1], p[2])) || !seen.add(List.of(p[0], p[1], p[2]))) continue;
            assertTrue(Math.abs(p[0]) < 40 && Math.abs(p[2]) < 40 && p[1] > -10 && p[1] < 60, "it leaks out of the hall");
            for (int[] s : steps) open.add(new int[]{p[0] + s[0], p[1] + s[1], p[2] + s[2]});
        }
        return seen;
    }

    @Test void nobodyGetsOutOfTheirPartOfTheHall() {
        Set<List<Integer>> pit = reach(7, 1, 0), rim = reach(12, DuelPit.RIM_HEIGHT + 1, 0);
        assertFalse(pit.contains(List.of(12, DuelPit.RIM_HEIGHT + 1, 0)), "no way from the pit to the rim");
        assertTrue(pit.contains(List.of(-7, 1, 0)) && pit.contains(List.of(0, 24, 0)));
        assertTrue(rim.contains(List.of(-12, DuelPit.RIM_HEIGHT + 1, 0)), "all the way round");
        for (var p : pit) assertTrue(DuelPit.inPit(p.get(0), p.get(1), p.get(2)), "" + p);
        for (var p : rim) assertTrue(DuelPit.inHall(p.get(0), p.get(1), p.get(2)) && !DuelPit.inPit(p.get(0), p.get(1), p.get(2)), "" + p);
    }

    @Test void itIsSmallEnoughToBuildInOneGo() {
        int blocks = 0;
        for (int x = -20; x <= 20; x++) for (int z = -20; z <= 20; z++) for (int y = -2; y <= 30; y++)
            if (DuelPit.at(x, y, z) != DuelPit.Block.AIR) blocks++;
        assertTrue(blocks > 2000 && blocks < 6000, "" + blocks);
    }
}
